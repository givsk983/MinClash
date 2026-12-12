"""Run isolated TUN trials on a rooted 64-bit Android device via ADB."""
import argparse
import hashlib
from pathlib import Path
import re
import shlex
import subprocess


ARM64_MUSL_SHA256 = "ba3efd4f257b5b0af47874f3e28d43016c0a65523522b0353ffed192b0736c5c"


def run(args):
    if hashlib.sha256(args.core.read_bytes()).hexdigest() != args.core_sha256.lower():
        raise ValueError("core SHA-256 mismatch")
    inputs = {
        "core": args.core,
        "tun_fd": args.examples / "tun_fd",
        "tun_probe": args.examples / "tun_probe",
        "tun-lab.sh": Path(__file__).with_name("tun-lab.sh"),
    }
    for local in inputs.values():
        if not local.is_file():
            raise FileNotFoundError(local)

    adb = ["adb", "-s", args.serial]

    def shell(command, **kwargs):
        return subprocess.run(
            adb + ["shell", "-T", command], timeout=120, **kwargs,
        )

    shell_is_root = shell("id -u", check=True, capture_output=True, text=True).stdout.strip() == "0"

    def root(command, **kwargs):
        return shell(command if shell_is_root else "su -c " + shlex.quote(command), **kwargs)

    def temporary(invoke):
        name = invoke("umask 077; mktemp -d /data/local/tmp/minclash-tun.XXXXXXXX",
                      check=True, capture_output=True, text=True).stdout.strip()
        if not re.fullmatch(r"/data/local/tmp/minclash-tun\.[a-zA-Z0-9]{8}", name):
            raise RuntimeError(f"unexpected temporary directory: {name!r}")
        return name

    directory = temporary(root)
    try:
        staging = temporary(shell)
        try:
            for name, local in inputs.items():
                subprocess.run(adb + ["push", "-Z", local, f"{staging}/{name}"],
                               check=True, timeout=120, stdout=subprocess.DEVNULL)
                copied = root(f"cd {directory} && cp {staging}/{name} {name} && "
                              f"chmod 700 {name} && sha256sum {name}",
                              check=True, capture_output=True, text=True)
                if copied.stdout.split()[0] != hashlib.sha256(local.read_bytes()).hexdigest():
                    raise ValueError(f"device checksum mismatch: {name}")
        finally:
            shell(f"rm -rf {staging}", check=True)
        failed = False
        for index, mode in enumerate(args.modes, start=1):
            run_dir = f"{index}-{mode}"
            cmd = (f"cd {directory} && mkdir {run_dir} && cd {run_dir} && "
                   "ln -s ../core core && ln -s ../tun_fd tun_fd && ln -s ../tun_probe tun_probe && "
                   f"timeout 60 unshare -n sh ../tun-lab.sh {mode}")
            print(f"--- {mode} ---", flush=True)
            if root(cmd).returncode:
                failed = True
        return int(failed)
    finally:
        root(f"rm -rf {directory}", check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--core", required=True, type=Path)
    parser.add_argument("--core-sha256", default=ARM64_MUSL_SHA256,
                        help="SHA-256 of a locally built candidate; defaults to the 0.11.0 musl release")
    parser.add_argument("--examples", required=True, type=Path)
    parser.add_argument("modes", nargs="+", choices=["kernel", "warm", "early"])
    raise SystemExit(run(parser.parse_args()))
