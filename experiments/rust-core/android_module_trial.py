"""Exercise a local Rust-capable module in isolated Android namespaces."""

import argparse
import hashlib
from pathlib import Path
import re
import shlex
import stat
import subprocess
import zipfile


def run(options):
    root = Path(__file__).resolve().parents[2]
    files = {
        "module.zip": options.module,
        "tun_probe": options.probe,
        "rust_root_tun_dns": options.dns_probe,
        "app-default.yaml": options.profile,
        "check.sh": root / "tests/rust-root-tun-check.sh",
        "protection-check.sh": root / "tests/rust-root-tun-protection.sh",
    }
    if options.udp_bench:
        if options.modes != ["warm-no-go"] or options.skroot or options.soak_seconds:
            raise ValueError("UDP benchmark requires a single isolated warm-no-go trial")
        files["udp_bench"] = options.udp_bench
    if options.skroot:
        if options.modes != ["no-go"]:
            raise ValueError("SKRoot standalone testing requires no-go")
        files["install.sh"] = root / "app/res/raw/skroot_install.sh"
        files["standalone.sh"] = root / "tests/skroot-standalone.sh"
    checksums = {name: hashlib.sha256(path.read_bytes()).hexdigest() for name, path in files.items()}
    # A Rust --test harness also exits successfully with zero matching tests.
    # Require the Android CLI probes before touching the device.
    for path, marker in ((options.dns_probe, b"System name witness ready"),
                         (options.probe, b"webrtc" if any(m.startswith("warm") for m in options.modes) else b"baseline")):
        binary = path.read_bytes()
        if not binary.startswith(b"\x7fELF") or marker not in binary:
            raise ValueError(f"{path} is missing the required Android probe command or witness: {marker!r}")
    with zipfile.ZipFile(options.module) as archive:
        names = archive.namelist()
        expected = {path.name for path in (root / "module").iterdir()}
        expected.update(("bin/meow", "bin/libc++_shared.so", "bin/socket-request", "bin/live-profile", "bin/protection",
                         "rust-trial.sh", "LICENSE-meow.txt"))
        if options.skroot:
            expected.remove("MIHOMO-SOURCE.txt")
            expected.update(("rust-default", "rust-standalone"))
        elif "rust-only-test" in names or "rust-standalone" in names:
            if any(mode not in {"no-go", "protection-no-go", "early-no-go", "warm-no-go"} for mode in options.modes):
                raise ValueError("The Rust-only test module requires a mode without Go")
            expected.remove("MIHOMO-SOURCE.txt")
            expected.update(("rust-default", "rust-standalone" if "rust-standalone" in names else "rust-only-test"))
        else:
            expected.update(("bin/mihomo", "LICENSE-mihomo.txt"))
        if "rust-default" in names:
            expected.add("rust-default")
        if (set(names) != expected or len(names) != len(expected)
                or any(not stat.S_ISREG(entry.external_attr >> 16) for entry in archive.infolist())):
            raise ValueError("Expected a local MinClash module ZIP with the Rust core")
        if archive.read("control.sh").splitlines().count(b"DATA=/data/adb/minclash") != 1:
            raise ValueError("The local module's data directory cannot be isolated")

    adb = ["adb", "-s", options.serial]

    def invoke(*args, capture=False):
        return subprocess.run([*adb, *args], check=True, capture_output=capture, encoding="utf-8", errors="replace",
                              timeout=120 + options.soak_seconds).stdout

    def shell(command, capture=False):
        return invoke("shell", "-T", command, capture=capture)

    shell_is_root = shell("id -u", capture=True).strip() == "0"

    def privileged(command, capture=False):
        return shell(command if shell_is_root else "su -c " + shlex.quote(command), capture=capture)

    def temporary(invoke_shell):
        path = invoke_shell("umask 077; mktemp -d /data/local/tmp/minclash-trial.XXXXXXXX", capture=True).strip()
        if not re.fullmatch(r"/data/local/tmp/minclash-trial\.[a-zA-Z0-9]{8}", path):
            raise ValueError(f"Unexpected temporary directory: {path!r}")
        return path

    policy_stamp = 'if [ -f /data/adb/minclash/protection.json ]; then sha256sum /data/adb/minclash/protection.json; fi'
    device_policy = privileged(policy_stamp, capture=True)
    directory = temporary(privileged)
    try:
        staging = temporary(shell)
        try:
            for name, path in files.items():
                invoke("push", "-Z", str(path), f"{staging}/{name}")
                digest = privileged(f"cd {directory} && cp {staging}/{name} {name} && chmod 700 {name} && sha256sum {name}",
                                    capture=True).split()[0]
                if digest != checksums[name]:
                    raise ValueError(f"Device checksum mismatch: {name}")
        finally:
            shell(f"rm -rf {staging}")

        privileged(f"cd {directory} && mkdir module && unzip -q module.zip -d module && "
                   "chmod 755 module/control.sh module/rust-trial.sh module/bin/* && "
                   "cp module/control.sh control-original.sh && "
                   "ln -s module/bin/meow meow && ln -s module/bin/libc++_shared.so libc++_shared.so")
        for index, mode in enumerate(options.modes, start=1):
            trial = f"{directory}/{index}-{mode}"
            print(f"--- {mode} ---", flush=True)
            # The Go firewall helper has a fixed data directory. Hide the
            # real directory before invoking any module command, including start.
            isolated = (
                'set -eu; [ "$(readlink /proc/self/ns/mnt)" != "$1" ]; '
                'mount -o rprivate none /; '
                f'mount -o bind {trial}/data /data/adb/minclash; '
                f'cmp {trial}/data/.trial-isolation /data/adb/minclash/.trial-isolation; '
                'module/rust-trial.sh -t -d . -f ../app-default.yaml; '
                f'MINCLASH_TRIAL_CONTROL={trial}/module/control.sh MINCLASH_TRIAL_DATA={trial}/data '
                f'MINCLASH_UDP_BENCH={int(bool(options.udp_bench))} '
                f'MINCLASH_SOAK={options.soak_seconds} exec sh ../check.sh {mode}'
            )
            if options.skroot:
                isolated = (
                    'set -eu; [ "$(readlink /proc/self/ns/mnt)" != "$1" ]; '
                    'mount -o rprivate none /; mkdir adb; mount -o bind "$PWD/adb" /data/adb; '
                    'mkdir /data/adb/minclash; mount -o bind "$PWD/data" /data/adb/minclash; '
                    f'exec sh ../standalone.sh {checksums["module.zip"]}'
                )
            privileged(f"mkdir {trial} && cd {trial} && "
                       "ln -s ../module module && ln -s ../meow meow && ln -s ../libc++_shared.so libc++_shared.so && "
                       "ln -s ../tun_probe tun_probe && ln -s ../rust_root_tun_dns rust_root_tun_dns && "
                       f"sed 's|^DATA=/data/adb/minclash$|DATA={trial}/data|' ../control-original.sh > ../module/control.sh && "
                       f"mkdir data && printf '%s\n' {trial} > data/.trial-isolation && "
                       f"timeout {105 + options.soak_seconds} unshare -m -n sh -c {shlex.quote(isolated)} trial \"$(readlink /proc/self/ns/mnt)\"")
    finally:
        privileged(f"rm -rf {directory}")
        if privileged(policy_stamp, capture=True) != device_policy:
            raise RuntimeError("The device's protection policy changed during the isolated test")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--skroot", action="store_true", help="Exercise the App installer with Android system tools only")
    parser.add_argument("--module", required=True, type=Path)
    parser.add_argument("--probe", required=True, type=Path)
    parser.add_argument("--udp-bench", type=Path, help="Run isolated UDP benchmark instead of recovery checks")
    parser.add_argument("--dns-probe", required=True, type=Path)
    parser.add_argument("--profile", required=True, type=Path, help="App-rendered smoke profile for configuration validation")
    parser.add_argument("modes", nargs="+", choices=["warm", "early", "protection", "no-go", "protection-no-go", "early-no-go", "warm-no-go"])
    parser.add_argument("--soak-seconds", type=int, default=0, help="Hold each warm/early module session after recovery")
    args = parser.parse_args()
    if not 0 <= args.soak_seconds <= 86400 or (args.soak_seconds and
            any(m not in {"early", "warm", "early-no-go", "warm-no-go"} for m in args.modes)):
        parser.error("Soak requires warm/early modes and 0–86400 seconds")
    run(args)
