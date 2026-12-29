"""热点泄漏检查脚本：用假 adb 核对计数解析和结论。不连接真实设备。"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "experiments/network-sharing/leak-check.sh"
HEAD = "    pkts      bytes target     prot opt in     out     source               destination\n"

ADB = r"""#!/bin/sh
[ "$1" = -s ] && [ "$3" = shell ] || exit 9
case "$2:$4" in
    H:*'dumpsys -t 5 tethering'*) cat "$STUB/tether" ;;
    H:*'tcpdump -ni wlan2'*) cat "$STUB/dns6" ;;
    H:*tetherctrl_counters*)
        n=$(($(cat "$STUB/n" 2>/dev/null || echo 0) + 1)); echo $n > "$STUB/n"; cat "$STUB/count$n" ;;
    C:*'ip route get'*) cat "$STUB/route" ;;
    C:*example.com*) cat "$STUB/client" ;;
    *) exit 9 ;;
esac
"""


def counters(native4=0, native6=0, tun=None, reject=None, end=True):
    def native(count, any_):
        return ("C tetherctrl_counters\nChain tetherctrl_counters (2 references)\n" + HEAD
                + f"  {count}  999 RETURN     all  --  wlan2  wlan0   {any_}            {any_}\n"
                + f"  5000  999 RETURN     all  --  wlan0  wlan2   {any_}            {any_}\n"
                + f"  7000  999 RETURN     all  --  rndis0 wlan0   {any_}            {any_}\n")
    chain = "C MINCLASH_HOTSPOT\n"
    text = "F 4\n" + native(native4, "0.0.0.0/0") + chain
    if tun is not None:
        text += ("Chain MINCLASH_HOTSPOT (1 references)\n" + HEAD
                 + f"  {tun}  999 ACCEPT     all  --  wlan2  minclash0  0.0.0.0/0            0.0.0.0/0\n"
                 + "  8000  999 ACCEPT     all  --  minclash0 wlan2  0.0.0.0/0            0.0.0.0/0\n")
    text += "F 6\n" + native(native6, "::/0") + chain
    if reject is not None:
        # 旧版 ip6tables 不输出 opt 列。
        text += ("Chain MINCLASH_HOTSPOT (1 references)\n" + HEAD
                 + f"  {reject}  999 REJECT     all      wlan2  *       ::/0                 ::/0"
                 + "                 reject-with icmp6-adm-prohibited\n")
    return text + ("END\n" if end else "")


class LeakCheck(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="leak-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        (self.tmp / "adb").write_text(ADB)
        (self.tmp / "adb").chmod(0o755)
        (self.tmp / "route").write_text("1.1.1.1 via 192.0.2.1 dev wlan0 table 1030 src 192.0.2.9 uid 2000\n    cache\n")
        (self.tmp / "tether").write_text("    wlan2 - TetheredState - lastError = 0\n")

    def run_script(self, *args, before="", after="", client="21:00:00 IPv4=通 IPv6=断 DNS=接管\n", finished=True, **env):
        for name, text in {"count1": before, "count2": after, "client": client}.items():
            (self.tmp / name).write_text(text + ("采集完成\n" if name == "client" and finished else ""))
        (self.tmp / "n").unlink(missing_ok=True)
        return subprocess.run(["sh", str(SCRIPT), *args], capture_output=True, text=True, timeout=20,
                              env={"PATH": os.environ["PATH"], "STUB": str(self.tmp), "ADB": str(self.tmp / "adb"),
                                   "HOST": "H", "CLIENT": "C", **env})

    def verdict(self, before, after, **options):
        done = self.run_script("run", "L1", "5", before=before, after=after, **options)
        self.assertEqual(done.returncode, 0, done.stderr)
        return done.stdout

    def test_captured_traffic_is_not_a_leak(self):
        text = self.verdict(counters(10, 20, 100, 1), counters(10, 20, 160, 4))
        self.assertIn("IPv4  绕过 0 包，接管 60 包，拒绝 0 包", text)
        self.assertIn("IPv6  绕过 0 包，接管 0 包，拒绝 3 包", text)
        self.assertIn("结论  本轮未见绕过", text)

    def test_either_family_can_leak(self):
        for after in (counters(11, 0, 50), counters(10, 1, 50)):
            self.assertIn("结论  有流量绕过 MinClash", self.verdict(counters(10, 0, 0), after))

    def test_reinstalled_chain_counts_from_zero(self):
        self.assertIn("接管 40 包", self.verdict(counters(0, 0, 900), counters(0, 0, 40)))
        self.assertIn("接管 7 包", self.verdict(counters(), counters(0, 0, 7)))

    def test_no_traffic_or_reset_counter_is_inconclusive(self):
        self.assertIn("无效，没有客户端流量", self.verdict(counters(5, 5, 9), counters(5, 5, 9)))
        self.assertIn("无效，系统转发计数被重置", self.verdict(counters(50, 5, 9), counters(5, 5, 99)))

    def test_fully_blocked_client_is_not_a_leak(self):
        self.assertIn("未见绕过，客户端流量均被拒绝", self.verdict(counters(reject=1), counters(reject=9)))

    def test_interrupted_client_is_inconclusive(self):
        self.assertIn("无效，客户端采集中断", self.verdict(counters(), counters(0, 0, 9), finished=False))

    def test_native_dns_is_reported(self):
        client = "21:00:00 IPv4=通 IPv6=断 DNS=无结果\n21:00:01 IPv4=断 IPv6=断 DNS=无结果\n"
        text = self.verdict(counters(0, 0, 1), counters(0, 0, 9), client=client)
        self.assertIn("DNS 未接管 1 轮", text)
        self.assertIn("DNS 可能未被接管", text)

    def test_truncated_counters_fail(self):
        done = self.run_script("run", "L1", "5", before=counters(end=False), after=counters())
        self.assertNotEqual(done.returncode, 0)

    def test_client_must_use_the_hotspot(self):
        options = {"before": counters(), "after": counters()}
        for route in ("1.1.1.1 dev minclash0 table 20882 src 198.18.0.1 uid 2000\n", "1.1.1.1 dev ccmni0 table 1\n", ""):
            (self.tmp / "route").write_text(route)
            done = self.run_script("run", "L1", "5", **options)
            self.assertNotEqual(done.returncode, 0)
            self.assertIn("不是热点", done.stderr)
        # L2 从客户端尚未联网时开始。
        (self.tmp / "route").write_text("RTNETLINK answers: Network is unreachable\n")
        self.assertEqual(self.run_script("run", "L2", "5", DOWN="wlan2", **options).returncode, 0)

    def test_ipv6_dns_counts_packets_only(self):
        packet = "21:00:00.1 IP6 fe80::1.5 > fe80::2.53: 1+ A? a.example. (20)\n"
        for output, count in (("READY\n\n", 0), ("READY\n" + packet * 2 + "\n", 2)):
            (self.tmp / "dns6").write_text(output)
            self.assertIn(f"查询：{count}\n", self.run_script("dns6", "5").stdout)
        (self.tmp / "dns6").write_text("\n")
        self.assertNotEqual(self.run_script("dns6", "5").returncode, 0)

    def test_rejects_unsafe_arguments(self):
        for args, env in ((("run", "L1", "4"), {}), (("run", "L1", "121"), {}), (("run", "", "5"), {}),
                          (("run", "L1", "5"), {"CLIENT": "H"}), (("run", "L1", "5"), {"DOWN": "wlan2;reboot"})):
            self.assertNotEqual(self.run_script(*args, before=counters(), after=counters(), **env).returncode, 0)
        (self.tmp / "tether").write_text("")
        self.assertIn("热点未打开", self.run_script("run", "L1", "5").stderr)


if __name__ == "__main__":
    unittest.main()
