"""Build the pinned ClashRS Android candidate from its verified source archive."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile


ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / "build" / "rust-core-prototype"
ARCHIVE_SHA256 = "ee8c605930599610f2f26a2a050726a7286d609eeba176e811c779d4d7cd7928"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", type=Path, required=True)
    parser.add_argument("--ndk", type=Path, required=True)
    parser.add_argument("--target", choices=["aarch64-linux-android", "x86_64-linux-android"],
                        default="aarch64-linux-android")
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    if hashlib.sha256(args.archive.read_bytes()).hexdigest() != ARCHIVE_SHA256:
        raise ValueError("expected the ClashRS v0.11.0 source archive from GitHub codeload")

    windows = os.name == "nt"
    exe = ".exe" if windows else ""
    cc_suffix = ".cmd" if windows else ""
    ndk = args.ndk.resolve(strict=True)
    linkers = list((ndk / "toolchains/llvm/prebuilt").glob(f"*/bin/{args.target}28-clang{cc_suffix}"))
    if len(linkers) != 1:
        raise RuntimeError("expected one Android NDK host toolchain")
    linker = linkers[0]
    llvm = linker.parent
    env = os.environ.copy()
    tool_var = args.target.replace("-", "_")
    cargo_target = f"CARGO_TARGET_{tool_var.upper()}"
    env.update({
        "ANDROID_NDK_HOME": str(ndk),
        f"{cargo_target}_LINKER": str(linker),
        f"{cargo_target}_RUSTFLAGS": "--cfg tokio_unstable -C link-arg=-Wl,-z,max-page-size=16384",
        f"CC_{tool_var}": str(linker),
        f"CXX_{tool_var}": str(llvm / f"{args.target}28-clang++{cc_suffix}"),
        f"AR_{tool_var}": str(llvm / f"llvm-ar{exe}"),
        "CARGO_TARGET_DIR": str(ROOT / "build/rt-target"),
        "CARGO_INCREMENTAL": "0",
        "CARGO_PROFILE_DEV_DEBUG": "0",
        "CLASH_GIT_REF": "refs/tags/v0.11.0",
    })
    env["PATH"] = str(llvm) + os.pathsep + env["PATH"]
    BUILD.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BUILD) as temporary:
        with tarfile.open(args.archive) as source:
            source.extractall(temporary, members=(m for m in source if m.isfile()), filter="data")
        cwd = Path(temporary) / "clash-rs-0.11.0"
        version = subprocess.check_output(["rustc", "--version"], cwd=cwd, env=env, text=True)
        if version.split()[1] != "1.99.1":
            raise RuntimeError(f"upstream pins rustc 1.99.1, found {version.strip()}")
        command = ["cargo", "build", "--locked", "-p", "clash-rs", "--no-default-features",
                   "--features", "tun,tproxy,ring", "--target", args.target]
        if args.offline:
            command.append("--offline")
        subprocess.run(command, cwd=cwd, env=env, check=True)
        built = Path(env["CARGO_TARGET_DIR"]) / args.target / "debug/clash-rs"
        # Publish the output only after strip succeeds.
        staged = Path(temporary) / "clashrs-stripped"
        subprocess.run([llvm / f"llvm-strip{exe}", "-o", staged, built], check=True)
        output = BUILD / f"clashrs-{args.target}"
        os.replace(staged, output)
    print(f"{hashlib.sha256(output.read_bytes()).hexdigest()}  {output}")


if __name__ == "__main__":
    main()
