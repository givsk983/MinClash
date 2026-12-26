"""Exercise the exported split test package inside a disposable Root ADB namespace."""
import argparse
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
from tempfile import TemporaryDirectory
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import split_package as pkg


def run(serial, protection, skroot, interrupt, migration, client, recovery):
    build = ROOT / "build/split-test"
    old = (ROOT / "dist/release-4.5.5/MinClash-Root-arm64-v1.2.9-rust.zip").read_bytes()
    if pkg.digest(old) != "fb5e1024a144bd2087612fb514b4cb5d8158b40421d7d11a38ab89e0eb840b75":
        raise ValueError("Unexpected recovery ZIP")
    legacy = (ROOT / "dist/release-4.5.9/MinClash-Root-arm64-v1.3.2-rust.zip").read_bytes()
    outer = (build / "minclash-module.zip").read_bytes()
    files = pkg.verify_outer(outer, pkg.digest(outer))
    dex = files["bootstrap/session.dex"]
    if not dex.startswith(b"dex\n") or pkg.build_split(legacy, dex)[0] != outer:
        raise ValueError("Rebuild the split test APK and ZIP from current sources")
    payload = files["payload/runtime.zip"]
    bundle = {"legacy.zip": old, "split.zip": outer,
              "tun_probe": (build / "tun_probe").read_bytes(),
              "dns": (ROOT / "build/recovery40/rust_root_tun_dns").read_bytes(),
              "trial.yaml": (build / "trial.yaml").read_bytes(),
              "test.sh": Path(__file__).with_suffix(".sh").read_bytes().replace(b"\r\n", b"\n")}
    # Keep the same revision and vary a harmless comment to test identity-based updates.
    labels = ("switching", "fault", "verifying") if interrupt else ("second", "third", "fault")
    for label in labels:
        runtime = pkg.verify_runtime(payload, pkg.digest(payload))
        del runtime["runtime.sha256"]
        runtime["control.sh"] += b"\n# " + label.encode() + b"\n"
        if interrupt and label != "fault":
            op = "start" if label == "switching" else "status"
            # Pause only a disposable candidate. The released module has no fault hooks.
            gate = f"""if [ "$1" = {op} ] && [ ! -e /data/adb/wake ]; then
    touch /data/adb/waiting
    i=0
    while [ ! -e /data/adb/wake ]; do
        i=$((i+1)); [ "$i" -lt 200 ] || exit 1; sleep 0.05
    done
    exit 1
fi
"""
            runtime["control.sh"] = gate.encode() + runtime["control.sh"]
        if label == "fault":
            runtime["control.sh"] = b'if [ "$1" = start ]; then exit 1; fi\n' + runtime["control.sh"]
        runtime["runtime.sha256"] = pkg.manifest(runtime)
        bundle[label + ".zip"] = pkg.pack(runtime)
        bundle[label + ".sha256"] = pkg.manifest(runtime)

    if recovery:
        bundle["recovery"] = b"test"
    if client:
        with TemporaryDirectory() as temp:
            subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp",
                            str(ROOT / "build/classes"), "-d", temp,
                            str(ROOT / "tests/SplitClientScripts.java")], check=True)
            subprocess.run(["java", "-cp", os.pathsep.join((temp, str(ROOT / "build/classes"))), "io.minclash.app.SplitClientScripts", temp], check=True)
            for name in ("resolve.sh", "live.sh", "fallback.sh", "CHECK_STAGE.sh", "MANAGER_STATUS.sh"):
                bundle[name] = (Path(temp) / name).read_bytes()
        bundle["client.sh"] = (ROOT / "tests/split-client-check.sh").read_bytes().replace(b"\r\n", b"\n")
    if migration:
        bundle["legacy.zip"] = legacy
        bundle["migration"] = b"1.3.2"
    if skroot:
        bundle["module.zip"] = payload
        for name, source in (("install.sh", "app/res/raw/skroot_install.sh"),
                             ("check.sh", "tests/rust-root-tun-check.sh"),
                             ("standalone.sh", "tests/skroot-standalone.sh")):
            bundle[name] = (ROOT / source).read_bytes().replace(b"\r\n", b"\n")
    if protection:
        bundle["protection-check.sh"] = (ROOT / "tests/rust-root-tun-protection.sh").read_bytes().replace(b"\r\n", b"\n")

    def adb(*args, capture=False):
        return subprocess.run(["adb", "-s", serial, *args], check=True, timeout=300,
                              text=True, stdout=subprocess.PIPE if capture else None).stdout

    def shell(cmd, capture=False):
        return adb("shell", "-T", cmd, capture=capture)

    if shell("id -u", True).strip() != "0":
        raise RuntimeError("A Root ADB lab is required")
    stamp = "cd /data/adb && for f in modules/minclash/module.prop minclash/protection.json minclash/config.yaml /proc/sys/kernel/random/boot_id; do if [ -f $f ]; then sha256sum $f; fi; done"
    before = shell(stamp, True)
    work = shell("umask 077; mktemp -d /data/local/tmp/minclash-live.XXXXXXXX", True).strip()
    if not re.fullmatch(r"/data/local/tmp/minclash-live\.[A-Za-z0-9]{8}", work):
        raise RuntimeError("Invalid temporary path")
    try:
        with TemporaryDirectory() as temp:
            archive = Path(temp) / "lab.zip"
            with zipfile.ZipFile(archive, "w") as z:
                for name, content in bundle.items():
                    z.writestr(name, content)
            checksum = pkg.digest(archive.read_bytes())
            adb("push", "-Z", str(archive), work + "/lab.zip")
        shell(f'cd {work} && echo "{checksum}  lab.zip" | sha256sum -c - && unzip -q lab.zip && '
              'timeout 275 unshare -m -n sh test.sh "$(readlink /proc/self/ns/mnt)" "$(readlink /proc/self/ns/net)"')
    finally:
        shell(f"rm -rf -- {shlex.quote(work)}")
        if before != shell(stamp, True):
            raise RuntimeError("Host module, boot, policy or profile changed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--protection", action="store_true")
    modes.add_argument("--skroot", action="store_true")
    modes.add_argument("--interrupt", action="store_true")
    modes.add_argument("--migration", action="store_true")
    modes.add_argument("--client", action="store_true")
    modes.add_argument("--recovery", action="store_true")
    args = parser.parse_args()
    run(args.serial, args.protection, args.skroot, args.interrupt, args.migration, args.client, args.recovery)
