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
    "namespace": ["route-namespace-check"],
    "baseline": ["boot-uplink-check", "rust-handoff-check", "runtime-status-check",
                 "resident-check", "resident-loop-check", "hotspot-forwarding-check", "hotspot-sharing-check"],
    "hotspot": ["hotspot-actions-check", "hotspot-sharing-check"],
    "routes": ["route-transaction-check", "hotspot-forwarding-check", "rust-handoff-check",
               "game-compat-check", "runtime-status-check"],
    "runtime": ["resident-check", "hotspot-actions-check", "runtime-recovery-check", "resident-loop-check"],
}

SUITES["integration"] = list(dict.fromkeys(SUITES["hotspot"] + SUITES["routes"] + SUITES["runtime"] + ["boot-uplink-check"]))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("package", type=Path)
    parser.add_argument("sha256")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--busybox", type=Path)
    parser.add_argument("--handoff-fixture", action="store_true")
    parser.add_argument("--suite", choices=SUITES, default="baseline")
    args = parser.parse_args()
    if args.handoff_fixture and args.suite != "namespace":
        parser.error("handoff fixture requires an isolated namespace")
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
            if args.handoff_fixture:
                (dest / "handoff-fixture").write_bytes((ROOT / "build/handoff-fixture").read_bytes())
            for name in ["control.sh", "runtime.sh", "hotspot.sh", "webrtc.sh", "keepalive.sh",
                         "bin/live-profile", "bin/socket-request", "rust-trial.sh"]:
                if name == "bin/socket-request" and args.suite == "namespace":
                    continue
                local = "module-trial.sh" if name == "rust-trial.sh" else Path(name).name
                (dest / local).write_bytes(files[name])
            if args.busybox:
                (dest / "busybox").write_bytes(args.busybox.read_bytes())
            for suite in selected:
                path = ROOT / "tests" / (suite + ".sh")
                (dest / path.name).write_bytes(path.read_bytes())
            subprocess.run([*adb, "push", str(dest / ".") + "/.", work + "/"], check=True, timeout=30)
        prefix = f"set -eu; cd {work}; export TMPDIR={work}; "
        if args.suite == "baseline":
            prefix += "export TEST_BASELINE=1; "
        # Keep the C helper unavailable in the namespace so the wake tests
        # cannot accidentally pass through the legacy per-pass listener.
        helpers = "live-profile" if args.suite == "namespace" else "live-profile socket-request"
        if args.handoff_fixture:
            helpers += " handoff-fixture"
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
            if suite == "route-namespace-check":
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
