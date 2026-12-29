"""共享阻断原型：用内存中的假防火墙核对规则位置、修复、失败和撤除。不改动本机防火墙。"""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "experiments/network-sharing/guard.sh"
FWD, IN, OWNER = "MINCLASH_GUARD_FWD", "MINCLASH_GUARD_IN", "MINCLASH_HOTSPOT"
SYSTEM = {"INPUT": ["-j fw_INPUT"], "FORWARD": ["-j oem_fwd", "-j tetherctrl_FORWARD"]}

FAKE = r"""
import json, os, sys
from pathlib import Path
root = Path(os.environ["STUB"]); name = Path(sys.argv[0]).name; args = sys.argv[1:]
if name == "ip":
    print("default via 192.0.2.1 dev wlan0" if args[-1] == "wlan0" and args[0] == "-4" else "", end="")
    sys.exit()
path = root / ("6.json" if name.startswith("ip6") else "4.json"); chains = json.loads(path.read_text())
def apply(a):
    op, chain, rest = a[0], a[1], a[2:]
    if op == "-N": chains[chain] = []
    elif op == "-A": chains[chain].append(" ".join(rest))
    elif op == "-I": chains[chain].insert(int(rest[0]) - 1, " ".join(rest[1:]))
    elif op == "-D": chains[chain].remove(" ".join(rest))
    elif op == "-F": chains[chain] = []
    elif op == "-X":
        assert not chains[chain] and not any(r == "-j " + chain for c in chains.values() for r in c)
        del chains[chain]
if name.endswith("-restore"):
    assert args == ["-w", "2", "--noflush"]
    lines = sys.stdin.read().splitlines()
    assert lines[0] == "*filter" and lines[-1] == "COMMIT"
    if (root / ("fail" + path.stem)).exists(): sys.exit(1)
    for line in lines[1:-1]: apply(["-N", line[1:].split()[0]] if line[0] == ":" else line.split())
else:
    assert args[:4] == ["-w", "2", "-t", "filter"]; a = args[4:]
    if a[0] == "-S":
        if len(a) > 1 and a[1] not in chains: sys.exit(1)
        shown = a[1:] or list(chains)
        for c in shown: print(("-P %s ACCEPT" if c in ("INPUT", "FORWARD") else "-N %s") % c)
        for c in shown:
            for r in chains[c]: print("-A", c, r)
        sys.exit()
    apply(a)
path.write_text(json.dumps(chains))
"""


class Guard(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="guard-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        for name in ("ip", "iptables", "ip6tables", "iptables-restore", "ip6tables-restore"):
            (self.tmp / name).write_text(f"#!{sys.executable} -I\n{FAKE}")
            (self.tmp / name).chmod(0o755)
        for family in "46":
            self.write(family, SYSTEM)

    def write(self, family, chains):
        (self.tmp / f"{family}.json").write_text(json.dumps(chains))

    def read(self, family="4"):
        return json.loads((self.tmp / f"{family}.json").read_text())

    def guard(self, *args, ok=True):
        done = subprocess.run(["sh", str(SCRIPT), *args], capture_output=True, text=True, timeout=30,
                              env={"PATH": f"{self.tmp}:{os.environ['PATH']}", "STUB": str(self.tmp)})
        self.assertEqual(done.returncode == 0, ok, done.stdout + done.stderr)
        return done.stdout + done.stderr

    def test_only_shared_tun_is_forwarded(self):
        self.guard("on", "wlan2")
        for family in "46":
            chains = self.read(family)
            self.assertEqual(chains["FORWARD"][0], f"-j {FWD}")
            self.assertEqual(chains["INPUT"][0], f"-j {IN}")
            self.assertEqual(chains[FWD][0], "-i wlan2 -o minclash0 -j RETURN")
            self.assertTrue(chains[FWD][1].startswith("-i wlan2 -j REJECT"))
            self.assertEqual([r.split()[3] for r in chains[IN]], ["udp", "tcp"])
        self.guard("off")
        self.assertEqual([self.read("4"), self.read("6")], [SYSTEM, SYSTEM])
        self.guard("off")

    def test_stays_behind_takeover_and_survives_its_removal(self):
        chains = self.read()
        chains["FORWARD"].insert(0, f"-j {OWNER}")
        chains[OWNER] = []
        self.write("4", chains)
        self.guard("on", "wlan2")
        self.assertEqual(self.read()["FORWARD"][:2], [f"-j {OWNER}", f"-j {FWD}"])
        chains = self.read()
        chains["FORWARD"].remove(f"-j {OWNER}")
        self.write("4", chains)
        self.guard("check", "wlan2")
        chains["FORWARD"].insert(0, f"-j {OWNER}")
        self.write("4", chains)
        self.guard("check", "wlan2")

    def test_repairs_misplaced_or_changed_rules(self):
        self.guard("on", "wlan2")
        good = self.read()
        for change in (lambda c: c["FORWARD"].insert(0, "-j ACCEPT"), lambda c: c["INPUT"].remove(f"-j {IN}"),
                       lambda c: c[FWD].pop(), lambda c: c["FORWARD"].append(f"-j {FWD}")):
            chains = json.loads(json.dumps(good))
            change(chains)
            self.write("4", chains)
            self.guard("check", "wlan2", ok=False)
            self.guard("on", "wlan2")
            self.guard("check", "wlan2")
            self.assertEqual(self.read()["FORWARD"].count(f"-j {FWD}"), 1)

    def test_interface_set_is_replaced(self):
        self.guard("on", "wlan2")
        self.guard("on", "wlan2", "rndis0")
        self.guard("check", "wlan2", ok=False)
        self.guard("check", "wlan2", "rndis0")

    def test_one_family_failure_keeps_the_other_and_is_reported(self):
        (self.tmp / "fail6").touch()
        self.assertIn("保护未就绪： IPv6", self.guard("on", "wlan2", ok=False))
        self.assertIn(FWD, self.read("4"))
        self.assertEqual(self.read("6"), SYSTEM)

    def test_refuses_upstream_and_unsafe_names(self):
        for args in ((), ("wlan0",), ("minclash0",), ("lo",), ("wlan2;id",), ("wlan2", "wlan0")):
            self.guard("on", *args, ok=False)
        self.assertEqual(self.read(), SYSTEM)


if __name__ == "__main__":
    unittest.main()
