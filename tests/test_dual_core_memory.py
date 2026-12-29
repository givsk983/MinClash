"""双内核内存脚本：用桩程序和假 /proc 核对流程、隔离检查与清理。不启动真实内核。

DUAL_TEST_SHELL 可指定 mksh 等 shell，默认 sh。
"""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "experiments/network-sharing/dual-core-memory.sh"

# unshare 桩为自身 PID 建立假 /proc 记录，随后 exec，PID 不变。
UNSHARE = r"""#!/bin/sh
[ "$1" = -n ] || exit 9
shift
p=$DUAL_PROC/$$
mkdir -p "$p/ns"
echo "$$ (meow) S 1 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 777$$ 0" > "$p/stat"
ln -s "net:[${STUB_NS:-2}]" "$p/ns/net"
printf 'Pss: 8192 kB\nPss_Anon: 6144 kB\nPss_File: 2048 kB\nSwapPss: 0 kB\n' > "$p/smaps_rollup"
printf 'VmHWM: 10240 kB\n' > "$p/status"
echo $$ >> "$STUB/pids"
exec "$@"
"""
MEOW = r"""#!/bin/sh
env | grep ^MINCLASH_ | sort > "$STUB/env"
echo "$*" >> "$STUB/args"
cp "$4" "$STUB/profile-$(wc -l < "$STUB/args" | tr -d ' ')"
[ ! -e "$STUB/crash" ] || { echo boom; exit 3; }
[ ! -e "$STUB/stubborn" ] || trap '' TERM
exec python3 -c 'import signal,socket,sys,os
if os.path.exists(os.environ["STUB"] + "/stubborn"): signal.signal(signal.SIGTERM, signal.SIG_IGN)
s = socket.socket(socket.AF_UNIX); os.chdir(sys.argv[1]); s.bind("control.sock"); signal.pause()' "$2"
"""
IP = r"""#!/bin/sh
case "$*" in
    '-o link show up') [ ! -e "$STUB/dirty-ns" ] || echo '1: wlan0: <UP>' ;;
    '-o link show dev minclash0') echo '40: minclash0: <UP>' ;;
    '-4 rule show'|'-6 rule show')
        echo '8801: from all iif lo lookup 20882'
        [ ! -e "$STUB/changing" ] || { echo x >> "$STUB/n"; echo "8802: $(wc -l < "$STUB/n")"; } ;;
    *) exit 9 ;;
esac
"""


class DualCore(unittest.TestCase):
    def setUp(self):
        # Unix 套接字路径有长度上限，使用短目录。
        self.tmp = Path(tempfile.mkdtemp(prefix="dc", dir="/tmp")).resolve()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.shell = shutil.which(os.environ.get("DUAL_TEST_SHELL", "sh"))
        proc, data, binary = self.tmp / "proc", self.tmp / "data", self.tmp / "bin"
        for path in (proc / "1/ns", proc / "sys/kernel/random", data, binary, self.tmp / "t"): path.mkdir(parents=True)
        for path, text in {self.tmp / "unshare": UNSHARE, self.tmp / "ip": IP, binary / "meow": MEOW,
                           binary / "socket-request": "#!/bin/sh\ncat >/dev/null\necho 'HTTP/1.0 200 OK'\n"}.items():
            path.write_text(text)
            path.chmod(0o755)
        (proc / "1/ns/net").symlink_to("net:[1]")
        (proc / "sys/kernel/random/boot_id").write_text("boot\n")
        (proc / "meminfo").write_text("MemAvailable: 4000000 kB\n")
        self.live = subprocess.Popen(["sleep", "60"])
        self.addCleanup(self.live.wait)
        self.addCleanup(self.live.kill)
        entry = proc / str(self.live.pid)
        (entry / "ns").mkdir(parents=True)
        (entry / "ns/net").symlink_to("net:[1]")
        (entry / "exe").symlink_to(binary / "meow")
        (entry / "stat").write_text(f"{self.live.pid} (meow) S" + " 0" * 18 + " 555 0\n")
        (entry / "smaps_rollup").write_text("Pss: 18432 kB\nPss_Anon: 6144 kB\nPss_File: 12288 kB\nSwapPss: 10240 kB\n")
        (data / "core.pid").write_text(f"{self.live.pid} 555 boot\n")
        (data / "daemon.pid").write_text("9 9 boot rust\n")
        # 排除开发机自身的构建变量，只核对脚本传给内核的内容。
        host = {k: v for k, v in os.environ.items() if not k.startswith("MINCLASH_")}
        self.env = {**host, "STUB": str(self.tmp), "DUAL_PROC": str(proc), "DUAL_DATA": str(data),
                    "DUAL_TMP": str(self.tmp / "t"), "DUAL_IP": str(self.tmp / "ip"), "DUAL_SETTLE": "0",
                    "DUAL_UNSHARE": str(self.tmp / "unshare"), "DUAL_SHELL": self.shell,
                    "MINCLASH_PROTECTION_FILE": "/live", "MINCLASH_DNS_DIR": "/live", "MINCLASH_DNS_HELPER": "/live"}

    def run_script(self, **env):
        return subprocess.run([self.shell, str(SCRIPT), "run"], env={**self.env, **env},
                              capture_output=True, text=True, timeout=50)

    def assert_clean(self):
        self.assertEqual(list((self.tmp / "t").iterdir()), [])
        self.assertIsNone(self.live.poll())
        pids = self.tmp / "pids"
        for pid in pids.read_text().split() if pids.exists() else []:
            with self.assertRaises(ProcessLookupError): os.kill(int(pid), 0)

    def test_compares_both_profiles_and_cleans_up(self):
        done = self.run_script()
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertIn("现有内核，单独运行          PSS 18.0（匿名 6.0，文件 12.0）+ 已换出 10.0 = 28.0 MiB", done.stdout)
        self.assertEqual(done.stdout.count("两个内核合计比单独运行增加 8.0 MiB"), 2)
        self.assertEqual(done.stdout.count("峰值 10.0 MiB"), 2, done.stdout + done.stderr)
        self.assertIn("测试前后一致", done.stdout)
        self.assert_clean()
        # 不继承现有实例的保护和私人解析设置。
        self.assertEqual((self.tmp / "env").read_text().split(), ["MINCLASH_GAME_COMPAT=0", "MINCLASH_MODULE_TRIAL=1"])
        self.assertEqual(len((self.tmp / "pids").read_text().split()), 2)
        small, large = ((self.tmp / f"profile-{i}").read_text() for i in (1, 2))
        self.assertEqual(len(re.findall(r"^  - (?:DOMAIN|IP)", large, re.M)), 4300)
        self.assertEqual(len(re.findall(r"^  - (?:DOMAIN|IP)", small, re.M)), 20)
        self.assertTrue(150_000 < len(large) < 250_000, len(large))
        for octets in re.findall(r"IP-CIDR,([\d.]+)/", large):
            self.assertTrue(all(int(n) < 256 for n in octets.split(".")))

    def test_failed_core_is_reported(self):
        (self.tmp / "crash").touch()
        done = self.run_script()
        self.assertNotEqual(done.returncode, 0)
        self.assertIn("boom", done.stderr)
        self.assert_clean()

    def test_refuses_without_isolation(self):
        for name, env in {"same": {"STUB_NS": "1"}, "dirty": {}}.items():
            with self.subTest(name):
                if name == "dirty": (self.tmp / "dirty-ns").touch()
                self.assertNotEqual(self.run_script(**env).returncode, 0)
                self.assertFalse((self.tmp / "args").exists())
                self.assert_clean()

    def test_stubborn_core_is_killed(self):
        (self.tmp / "stubborn").touch()
        self.assertEqual(self.run_script().returncode, 0)
        self.assert_clean()

    def test_interrupt_cleans_up(self):
        child = subprocess.Popen([self.shell, str(SCRIPT), "run"], env={**self.env, "DUAL_SETTLE": "3"},
                                 stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        deadline = time.time() + 15
        while not (self.tmp / "args").exists() and time.time() < deadline: time.sleep(0.05)
        child.terminate()
        child.communicate(timeout=20)
        self.assertNotEqual(child.returncode, 0)
        self.assert_clean()

    def test_rejects_stopped_or_changed_instance(self):
        record = self.tmp / "data/core.pid"
        good = record.read_text()
        for bad in (good.replace("555", "556"), good.replace("boot", "old"), "x y boot\n", ""):
            record.write_text(bad)
            self.assertNotEqual(self.run_script().returncode, 0)
            self.assertFalse((self.tmp / "pids").exists())
        record.write_text(good)
        (self.tmp / "changing").touch()
        self.assertIn("有变化", self.run_script().stderr)
        self.assert_clean()


if __name__ == "__main__":
    unittest.main()
