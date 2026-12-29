"""网络共享探针：桩命令走完整采集流程，另用固定事件核对汇总。不接触真实网络。

PROBE_TEST_SHELL 可指定 mksh 等 shell，默认 sh。
"""
import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest

HERE = Path(__file__).resolve().parents[1] / "experiments/network-sharing"
SPEC = importlib.util.spec_from_file_location("share_probe_report", HERE / "report.py")
report = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(report)

IP = r"""#!/bin/sh
echo "$*" >> "$STUB/ip-calls"
case "$*" in
    '-4 rule show')
        printf '0:\tfrom all lookup local\n8801:\tfrom all iif lo lookup 20882\n'
        printf '15000:\tfrom all fwmark 0x0/0x10000 iif eth9 uidrange 10123-10123 lookup wlan0\n' ;;
    '-4 route show table all')
        echo 'default via 203.0.113.9 dev wlan0 table wlan0 proto static'
        echo 'local 203.0.113.7 dev wlan0 table local proto kernel scope host src 203.0.113.7' ;;
    '-6 rule show'|'-6 route show table all') ;;
    '-4 monitor link route rule')
        until [ -e "$STUB/go" ]; do sleep 0.05; done
        echo '42: wlan2@if9: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500 qdisc mq state UP group default '
        echo '    link/ether 02:11:22:33:44:55 brd ff:ff:ff:ff:ff:ff'
        echo '192.168.43.0/24 dev wlan2 table local_network proto static scope link '
        echo '192.168.43.0/24 dev wlan2 proto kernel scope link src 192.168.43.1 '
        printf '21000:\tfrom all iif wlan2 lookup wlan0 \n'
        printf 'Deleted 21000:\tfrom all iif wlan2 lookup wlan0 \n'
        printf '21000:\tfrom all iif bad;name lookup rmnet_data1 \n'
        printf '21000:\tfrom all iif wlan2 lookup rmnet_data1 \n'
        [ ! -e "$STUB/die" ] || exit 1
        exec sleep 30 ;;
    '-6 monitor route rule')
        until [ -e "$STUB/go" ]; do sleep 0.05; done
        echo '2001:db8:1::/64 dev wlan2 table 97 proto static metric 1024 pref medium'
        echo 'default via fe80::1 dev wlan0 table 1021 proto ra metric 1024 pref medium'
        exec sleep 30 ;;
    *) echo "unexpected ip $*" >&2; exit 9 ;;
esac
"""
DUMPSYS = r"""#!/bin/sh
echo "$*" >> "$STUB/dumpsys-calls"
echo '    tetherableUsbRegexs: [usb\d, rndis\d]'
echo '  Tether state:'
if [ -e "$STUB/go" ]; then echo '    wlan2 - TetheredState - lastError = 0'; fi
echo '    Current upstream interface(s): [wlan0, v4-rmnet_data1]'
echo '  mIsBpfEnabled: false'
echo '  client 192.168.43.77 02:aa:bb:cc:dd:ee ssid SecretName'
"""


class Collect(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="share-probe-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.shell = shutil.which(os.environ.get("PROBE_TEST_SHELL", "sh"))
        for name, text in {"ip": IP, "dumpsys": DUMPSYS}.items():
            (self.tmp / name).write_text(text)
            (self.tmp / name).chmod(0o755)
        self.env = {"PATH": os.environ["PATH"], "STUB": str(self.tmp), "PROBE_ROOT": str(self.tmp),
                    "PROBE_IP": str(self.tmp / "ip"), "PROBE_DUMPSYS": str(self.tmp / "dumpsys"),
                    "PROBE_SHELL": self.shell, "PROBE_DATA": str(self.tmp / "none")}
        self.addCleanup(self.probe, "stop")

    def probe(self, *args):
        return subprocess.run([self.shell, str(HERE / "probe.sh"), *args], env=self.env,
                              capture_output=True, text=True, timeout=30)

    def events(self):
        return next(self.tmp.glob("minclash-share-probe/run-*/events.log")).read_text()

    def wait(self, text):
        deadline = time.time() + 10
        while text not in self.events():
            self.assertLess(time.time(), deadline, self.events())
            time.sleep(0.05)

    def test_full_run_is_redacted_and_read_only(self):
        started = self.probe("start", "20")
        self.assertEqual(started.returncode, 0, started.stderr)
        self.assertIn("已有采集正在运行", self.probe("start").stderr)
        self.assertEqual(self.probe("mark", "hotspot-on").returncode, 0)
        self.assertNotEqual(self.probe("mark", "a b").returncode, 0)
        (self.tmp / "go").touch()
        self.wait("wlan2:TetheredState")
        self.wait("lookup=rmnet_data1")
        self.wait("live6 route add dev=wlan2 table=97 kind=lan")
        stopped = self.probe("stop")
        self.assertEqual(stopped.returncode, 0, stopped.stderr)
        text = self.events()
        for secret in ("192.168", "203.0", "2001:db8", "fe80", "02:", "Secret", "uidrange", "10123", "bad;name"):
            self.assertNotIn(secret, text)
        self.assertIn("live4 link add dev=wlan2 state=UP", text)
        self.assertIn("live4 rule del pref=21000 iif=wlan2 lookup=wlan0", text)
        self.assertIn("base4 route add dev=wlan0 table=wlan0 kind=default", text)
        self.assertIn("iif=invalid", text)
        self.assertIn("upstream=wlan0,v4-rmnet_data1 bpf=false", text)
        self.assertEqual(text.count("table=97 kind=lan"), 2)
        self.assertNotIn(" fault ", text)
        self.assertIn("end reason=complete", text)
        for call in (self.tmp / "ip-calls").read_text().splitlines():
            self.assertRegex(call, r"^-[46] (rule show|route show table all|monitor (link )?route rule)$")
        self.assertEqual(set((self.tmp / "dumpsys-calls").read_text().splitlines()), {"-t 5 tethering"})
        run = next(self.tmp.glob("minclash-share-probe/run-*"))
        self.assertFalse(list(run.glob("fifo*")))
        data = report.analyze(report.parse(text))
        self.assertTrue(data["ended"])
        self.assertEqual([r["key"] for r in data["opens"]], [("4", "wlan2")])
        self.assertEqual([g[0] for g in data["gaps"]], ["wlan2"])
        self.assertIn("hotspot-on", report.render("x", report.parse(text)))

    def test_lost_monitor_is_reported(self):
        (self.tmp / "die").touch()
        self.assertEqual(self.probe("start", "20").returncode, 0)
        (self.tmp / "go").touch()
        self.wait("fault monitor")
        self.probe("stop")
        self.assertIn("采集异常 monitor", report.render("x", report.parse(self.events())))

    def test_stops_at_the_limit(self):
        self.assertEqual(self.probe("start", "10").returncode, 0)
        deadline = time.time() + 16
        while "end reason=complete" not in self.events():
            self.assertLess(time.time(), deadline)
            time.sleep(0.2)
        self.assertIn("没有正在运行的采集", self.probe("stop").stderr)

    def test_rejects_bad_duration(self):
        for value in ("0", "9", "601", "9999", "x", "-5"):
            self.assertNotEqual(self.probe("start", value).returncode, 0)
        self.assertFalse((self.tmp / "minclash-share-probe").exists())


class Report(unittest.TestCase):
    HEAD = "100.0 context format=1 clock=epoch\n100.0 clock uptime=50.0\n"

    def analyze(self, body, tail="200.0 end reason=complete\n"):
        return report.analyze(report.parse(self.HEAD + body + tail))

    def test_open_order_and_capture_delay(self):
        data = self.analyze("""101.000 live4 route add dev=wlan2 table=97 kind=lan
101.250 live4 rule add pref=21000 iif=wlan2 lookup=wlan0
101.900 live4 rule add pref=8798 iif=wlan2 lookup=20882
""")
        row, = data["opens"]
        self.assertAlmostEqual(row["forward"] - row["lan"], 0.25)
        self.assertAlmostEqual(row["capture"] - row["forward"], 0.65)
        self.assertEqual(data["gaps"], [])

    def test_uplink_loss_is_a_gap_not_an_exit(self):
        data = self.analyze("""100.1 base4 route add dev=wlan2 table=97 kind=lan
100.1 base4 rule add pref=21000 iif=wlan2 lookup=wlan0
100.2 tether after=- ifaces=wlan2:TetheredState upstream=wlan0 bpf=false
110.0 live4 rule del pref=21000 iif=wlan2 lookup=1021
112.5 live4 rule add pref=21000 iif=wlan2 lookup=rmnet_data1
""")
        self.assertIsNone(data["opens"][0]["lan"])
        self.assertEqual(data["gaps"], [("wlan2", 110.0, 112.5, "restored")])
        self.assertEqual(data["lan_losses"], [])

    def test_one_family_keeps_the_current_detection(self):
        data = self.analyze("""101.0 live4 route add dev=wlan2 table=97 kind=lan
101.1 live4 rule add pref=21000 iif=wlan2 lookup=wlan0
101.2 live6 rule add pref=21000 iif=wlan2 lookup=wlan0
102.0 live6 rule del pref=21000 iif=wlan2 lookup=wlan0
""")
        self.assertEqual(data["gaps"], [])

    def test_local_only_hotspot_is_not_an_open(self):
        data = self.analyze("""101.0 live4 route add dev=ap0 table=97 kind=lan
101.5 tether after=101.1 ifaces=ap0:LocalHotspotState upstream=none bpf=false
""")
        self.assertEqual((data["opens"], data["gaps"]), ([], []))

    def test_close_and_partial_prefix_removal(self):
        data = self.analyze("""101.0 live4 route add dev=wlan2 table=97 kind=lan
101.0 live4 route add dev=wlan2 table=97 kind=lan
101.1 live4 rule add pref=21000 iif=wlan2 lookup=wlan0
101.2 tether after=101.0 ifaces=wlan2:TetheredState upstream=wlan0 bpf=false
102.0 live4 route del dev=wlan2 table=97 kind=lan
103.0 live4 rule del pref=21000 iif=wlan2 lookup=wlan0
103.1 live4 route del dev=wlan2 table=97 kind=lan
""")
        self.assertEqual(data["gaps"], [("wlan2", 103.0, 103.1, "closed")])
        self.assertEqual(data["lan_losses"], [(103.1, "4", "wlan2")])

    def test_stale_rule_hides_the_outage_and_outlives_the_hotspot(self):
        # 取自 NX769J / Android 16 的事件顺序。
        data = self.analyze("""100.1 base4 rule add pref=21000 iif=wlan2 lookup=wlan1
100.1 base4 route add dev=wlan2 table=97 kind=lan
100.1 base6 rule add pref=21000 iif=wlan2 lookup=wlan1
100.1 base6 route add dev=wlan2 table=97 kind=lan
100.2 tether after=- ifaces=wlan2:TetheredState upstream=wlan1 bpf=false
101.0 live4 link del dev=wlan1 state=DOWN
114.0 live4 rule add pref=21000 iif=wlan2 lookup=1023
117.6 live4 rule del pref=21000 iif=wlan2 lookup=1023
118.5 live4 rule add pref=21000 iif=wlan2 lookup=1023
132.00 live6 route del dev=wlan2 table=97 kind=lan
132.01 live4 link del dev=wlan2 state=DOWN
132.02 live4 rule del pref=21000 iif=wlan2 lookup=1023
""")
        self.assertEqual(data["gaps"], [])
        self.assertEqual(data["withdrawn"], [("4", "wlan2", 117.6, 118.5)])
        self.assertEqual(data["leftover"], [("4", "wlan2", "wlan1"), ("6", "wlan2", "wlan1")])
        self.assertEqual(data["lan_losses"], [])

    def test_clock_step_truncation_and_overrun_are_flagged(self):
        text = self.HEAD + "105.0 clock uptime=52.0\n106.0 fault overrun\n"
        shown = report.render("x", report.parse(text))
        for expected in ("系统时间跳变 3000 ms", "采集中断", "系统事件有丢失"):
            self.assertIn(expected, shown)

    def test_malformed_line_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "第 2 行"):
            report.parse("1.0 end reason=complete\ngarbage\n")


if __name__ == "__main__":
    unittest.main()
