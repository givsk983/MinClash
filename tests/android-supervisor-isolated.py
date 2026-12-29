"""ADB tests. No su, installation, host-network or Android settings writes."""
import argparse
from pathlib import Path
import re
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from split_package import verify_runtime, COMPONENT

SUITES = {
    "preflight": ["traffic-check"],
    "traffic": ["traffic-check"],
    "handoff": ["traffic-check"],
    "exits": ["traffic-check"],
    "namespace": ["route-namespace-check"],
    "lifecycle": ["core-manager-check"],
    "real-core": ["real-core-check"],
    "baseline": ["boot-uplink-check", "rust-handoff-check", "runtime-status-check",
                 "resident-check", "resident-loop-check", "hotspot-forwarding-check", "hotspot-sharing-check"],
    "hotspot": ["hotspot-actions-check", "hotspot-sharing-check"],
    "routes": ["route-transaction-check", "hotspot-forwarding-check", "rust-handoff-check",
               "game-compat-check", "runtime-status-check"],
    "runtime": ["resident-check", "hotspot-actions-check", "runtime-recovery-check", "resident-loop-check"],
}

SUITES["integration"] = list(dict.fromkeys(SUITES["lifecycle"] + SUITES["hotspot"] + SUITES["routes"] + SUITES["runtime"] + ["boot-uplink-check"]))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("package", type=Path)
    parser.add_argument("sha256")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--busybox", type=Path)
    parser.add_argument("--control-load", action="store_true")
    parser.add_argument("--handoff-fixture", action="store_true")
    parser.add_argument("--dup-rule-fixture", action="store_true")
    parser.add_argument("--compare-helper", type=Path, help="Prior controller-test runtime ZIP (isolated real-core only)")
    parser.add_argument("--suite", choices=SUITES, default="baseline")
    args = parser.parse_args()
    if args.compare_helper and args.suite != "real-core":
        parser.error("benchmark requires the isolated real core")
    if args.control_load and args.suite != "traffic":
        parser.error("control load requires the isolated traffic suite")
    if args.handoff_fixture and args.suite != "namespace":
        parser.error("handoff fixture requires an isolated namespace")
    if args.dup_rule_fixture and args.suite != "namespace":
        parser.error("dup-rule fixture requires an isolated namespace")
    files = verify_runtime(args.package.read_bytes(), args.sha256, COMPONENT)
    selected = SUITES[args.suite]
    adb = ["adb", "-s", args.serial]

    def shell(line, timeout=120):
        subprocess.run([*adb, "shell", line], check=True, timeout=timeout)

    work = subprocess.check_output([*adb, "shell", "mktemp -d /data/local/tmp/minclash-supervisor.XXXXXXXX"],
                                   text=True, timeout=10).strip()
    if not re.fullmatch(r"/data/local/tmp/minclash-supervisor\.[a-zA-Z0-9]{8}", work):
        raise RuntimeError("unexpected temporary directory")
    try:
        with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
            dest = Path(tmp)
            if args.compare_helper:
                from zipfile import ZipFile
                from hashlib import sha256
                with ZipFile(args.compare_helper) as archive:
                    old = archive.read("bin/socket-request")
                if sha256(old).hexdigest() != "7539550ba6c99d6acaa2e1b8b85016acc6641dcf50d6273750b90b6d27bde60d":
                    raise ValueError("Unexpected helper baseline")
                (dest / "baseline").write_bytes(old)
                (dest / "bench").write_bytes((ROOT / "build/socket-request-bench").read_bytes())
            if args.handoff_fixture:
                (dest / "handoff-fixture").write_bytes((ROOT / "build/handoff-fixture").read_bytes())
            if args.dup_rule_fixture:
                (dest / "dup-rule-fixture").write_bytes((ROOT / "build/dup-rule-fixture").read_bytes())
            for name in ["control.sh", "runtime.sh", "hotspot.sh", "webrtc.sh", "keepalive.sh",
                         "bin/live-profile", "bin/socket-request", "rust-trial.sh"]:
                if name == "bin/socket-request" and args.suite == "namespace":
                    # Test the standalone helper explicitly, never mask a resident failure.
                    (dest / "standalone").write_bytes(files[name])
                    continue
                local = "module-trial.sh" if name == "rust-trial.sh" else Path(name).name
                (dest / local).write_bytes(files[name])
            if args.control_load:
                for probe in ["socket-request-bench", "udp-control-load"]:
                    (dest / probe).write_bytes((ROOT / "build" / probe).read_bytes())
            if args.suite in ("traffic", "exits", "handoff"):
                for probe in ["helpers-tun", "helpers-dns"]:
                    (dest / probe).write_bytes((ROOT / "build" / probe).read_bytes())
            if args.suite in ("real-core", "traffic", "exits", "preflight", "handoff"):
                (dest / "bin").mkdir()
                (dest / "socket-request").rename(dest / "bin/socket-request")
                for name in ["bin/meow", "bin/libc++_shared.so", "rust-trial.sh"]:
                    (dest / name).write_bytes(files[name])
            if args.busybox:
                (dest / "busybox").write_bytes(args.busybox.read_bytes())
            for suite in selected:
                path = ROOT / "tests" / (suite + ".sh")
                (dest / path.name).write_bytes(path.read_bytes())
            subprocess.run([*adb, "push", str(dest / ".") + "/.", work + "/"], check=True, timeout=120)
        prefix = f"set -eu; cd {work}; export TMPDIR={work}; "
        if args.suite == "handoff":
            prefix += "export CHECK_HANDOFF_ONLY=1; "
        if args.suite == "preflight":
            prefix += "export CHECK_CONFIG_ONLY=1; "
        if args.suite == "exits":
            prefix += "export CHECK_EXITS_ONLY=1; "
        if args.suite == "baseline":
            prefix += "export TEST_BASELINE=1; "
        # Keep the usual socket-request path unavailable in the namespace so the wake tests
        # cannot accidentally pass through the legacy per-pass listener.
        helpers = "live-profile standalone" if args.suite == "namespace" else "live-profile socket-request"
        if args.compare_helper:
            helpers += " bench baseline"
        if args.suite in ("traffic", "exits", "handoff"):
            helpers += " helpers-tun helpers-dns"
            if args.control_load:
                helpers += " socket-request-bench udp-control-load"
        if args.suite in ("real-core", "traffic", "exits", "preflight", "handoff"):
            helpers = helpers.replace("socket-request", "bin/socket-request", 1) + " bin/meow rust-trial.sh"
        if args.handoff_fixture:
            helpers += " handoff-fixture"
        if args.dup_rule_fixture:
            helpers += " dup-rule-fixture"
        shell(prefix + f"chmod 700 {helpers}; mkdir module experiments experiments/rust-core; "
              "cp control.sh runtime.sh hotspot.sh webrtc.sh keepalive.sh module/; "
              "cp module-trial.sh experiments/rust-core/; test \"$(./live-profile --protocol)\" = 1")
        exe = "/system/bin/sh"
        if args.busybox:
            shell(prefix + "chmod 700 busybox; ./busybox | head -n 1")
            prefix += f"export ASH_STANDALONE=1 TEST_SHELL={work}/busybox; "
            exe = "./busybox sh"
        for suite in selected:
            print("Checking", suite, flush=True)
            if suite in ("route-namespace-check", "real-core-check", "traffic-check"):
                shell(prefix + "outer=$(/system/bin/readlink /proc/self/ns/net); "
                      f'/system/bin/unshare -n {exe} {suite}.sh {work}/module/control.sh {work}/live-profile "$outer"')
                continue
            if suite.startswith("resident-"):
                params = "start"
            elif suite == "runtime-status-check":
                params = ""
            else:
                params = f"{work}/module/control.sh {work}/live-profile"
            shell(f"{prefix}{exe} {suite}.sh {params}")
    finally:
        # Only this invocation's generated, validated, ADB sandbox.
        shell(f"rm -rf {work}", timeout=15)


if __name__ == "__main__":
    main()
