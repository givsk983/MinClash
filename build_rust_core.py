"""Build the pinned Rust (meow-rs) Android core from the MinClash fork.

The Android port lives as commits on a branch of the fork. To change the core,
commit to that branch, push it, and update COMMIT and SOURCE_SHA256 here.
"""

import argparse
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import tarfile
import tempfile

from build import BUILD, DOWNLOADS, ROOT, build_lock, download, ndk_clang, sha256


# Branch minclash/v0.34.2: upstream v0.34.2 (UPSTREAM_COMMIT) plus the Android port.
REPOSITORY = "givsk983/meow-rs"
COMMIT = "30529ff4689a498d173f0fb6284368c3b7c0d636"
SOURCE_SHA256 = "0c8d730084a9fcfe28cc552ada6616db14f136838440af90648d7a3d52ba3a97"
UPSTREAM_COMMIT = "387a890e4ebf69fec304ca4bda21c833f37a811b"
UPSTREAM_SHA256 = "e26d2d4762b59e28e78b5763a55bbba474253e0e2aa0c94dc28f119cc15148ca"
RUST_BUILD = BUILD / "rust-mihomo"
SOURCE = BUILD / "meow-source"
# The fork carries a copy of the Root module's protection policy parser.
SHARED = {"crates/meow-common/src/protection_policy.rs": "module-src/protection/src/policy.rs"}


def extract_source(archive, destination, prefix):
    with tarfile.open(archive) as source:
        for member in source:
            if member.name.rstrip("/") == prefix.rstrip("/"):
                continue
            if not member.name.startswith(prefix) or not (member.isfile() or member.isdir()):
                raise RuntimeError(f"Unexpected source archive entry: {member.name}")
            target = (destination / member.name[len(prefix):]).resolve()
            if not target.is_relative_to(destination):
                raise RuntimeError("Source archive path escapes build directory.")
            if member.isdir():
                target.mkdir(parents=True, exist_ok=True)
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                with source.extractfile(member) as stream, target.open("wb") as output:
                    shutil.copyfileobj(stream, output)


def source_archive(offline=False):
    name = f"meow-{COMMIT}.tar.gz"
    if offline and not (DOWNLOADS / name).is_file():
        raise RuntimeError(f"Offline build requires {DOWNLOADS / name}")
    DOWNLOADS.mkdir(parents=True, exist_ok=True)
    return download(name, f"https://codeload.github.com/{REPOSITORY}/tar.gz/{COMMIT}", SOURCE_SHA256)


def check_shared_sources(source):
    for fork_path, module_path in SHARED.items():
        if (source / fork_path).read_text(encoding="utf-8") != (ROOT / module_path).read_text(encoding="utf-8"):
            raise RuntimeError(f"{module_path} differs from {fork_path} in {REPOSITORY}@{COMMIT[:12]}. "
                               "Commit the same change to the fork and update COMMIT and SOURCE_SHA256.")


def prepare_source(destination, offline=False):
    """Extract the verified fork source into an empty directory."""
    extract_source(source_archive(offline), destination, f"meow-rs-{COMMIT}/")
    check_shared_sources(destination)
    return destination


def upstream_source(destination):
    """Extract unmodified upstream meow-rs at UPSTREAM_COMMIT, for labs that compare against it."""
    DOWNLOADS.mkdir(parents=True, exist_ok=True)
    archive = download(f"meow-{UPSTREAM_COMMIT}.tar.gz",
                       f"https://codeload.github.com/meow-rs/meow-rs/tar.gz/{UPSTREAM_COMMIT}", UPSTREAM_SHA256)
    extract_source(archive, destination, f"meow-rs-{UPSTREAM_COMMIT}/")
    return destination


def source_tree(offline=False):
    """Return build/meow-source at COMMIT, for labs and host tests that read fork files."""
    stamp = SOURCE / ".minclash-commit"
    if not (stamp.is_file() and stamp.read_text(encoding="ascii") == COMMIT):
        if SOURCE.exists():
            shutil.rmtree(SOURCE)
        SOURCE.mkdir(parents=True)
        prepare_source(SOURCE.resolve(), offline)
        stamp.write_text(COMMIT, encoding="ascii")
    check_shared_sources(SOURCE)
    return SOURCE


def build_rust_core(target, offline=False):
    clang = ndk_clang().resolve(strict=True)
    llvm = clang.parent
    ndk = llvm.parents[4]
    executable = ".exe" if os.name == "nt" else ""
    launcher = ".cmd" if os.name == "nt" else ""
    target_env = target.replace("-", "_")
    linker = llvm / f"{target}28-clang{launcher}"
    output_dir = RUST_BUILD
    output_dir.mkdir(exist_ok=True)
    target_dir = output_dir / "cargo-target"
    env = dict(os.environ, ANDROID_NDK_HOME=ndk.as_posix(), CARGO_TARGET_DIR=str(target_dir))
    resource_dir = subprocess.check_output([clang, "-print-resource-dir"], text=True).strip()
    bindgen_args = shlex.join([f"--sysroot={llvm.parent / 'sysroot'}", "-resource-dir", resource_dir])
    bindgen_var = f"BINDGEN_EXTRA_CLANG_ARGS_{target}"
    user_bindgen_args = env.get(bindgen_var) or env.get(f"BINDGEN_EXTRA_CLANG_ARGS_{target_env}")
    user_bindgen_args = user_bindgen_args or env.get("BINDGEN_EXTRA_CLANG_ARGS", "")
    env.update({
        f"CARGO_TARGET_{target_env.upper()}_LINKER": str(linker),
        f"CARGO_TARGET_{target_env.upper()}_RUSTFLAGS": "-C link-arg=-Wl,-z,max-page-size=16384",
        f"CC_{target_env}": clang.as_posix(),
        f"CXX_{target_env}": (llvm / f"clang++{executable}").as_posix(),
        f"CFLAGS_{target_env}": f"--target={target}28",
        f"CXXFLAGS_{target_env}": f"--target={target}28",
        f"AR_{target_env}": str(llvm / f"llvm-ar{executable}"),
        bindgen_var: f"{bindgen_args} {user_bindgen_args}".strip(),
    })
    cargo = os.environ.get("MINCLASH_CARGO", "cargo")
    with tempfile.TemporaryDirectory(dir=output_dir) as temporary:
        source = prepare_source(Path(temporary).resolve(), offline)
        command = [cargo, "build", "--locked", "--release", "--target", target, "-p", "meow-app", "--bin", "meow"]
        if offline:
            command.append("--offline")
        subprocess.run(command, cwd=source, env=env, check=True)
        package = output_dir / target
        staged = source / "meow.elf"
        shutil.copyfile(target_dir / target / "release/meow", staged)
        staged.chmod(0o755)
        subprocess.run([llvm / f"llvm-readelf{executable}", "--file-header", "--program-headers", staged], check=True)
        package.mkdir(exist_ok=True)
        # Rust's Android BoringSSL dependency links against the NDK C++ runtime.
        shutil.copyfile(llvm.parent / "sysroot/usr/lib" / target / "libc++_shared.so", package / "libc++_shared.so")
        shutil.copyfile(source / "LICENSE", package / "LICENSE-meow.txt")
        output = package / "meow"
        staged.replace(output)
    print(f"{sha256(output)}  {output}")
    return output


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", choices=("aarch64-linux-android", "x86_64-linux-android"),
                        default="aarch64-linux-android", help="Android Rust target (default: aarch64-linux-android)")
    parser.add_argument("--offline", action="store_true", help="Use only cached source and Cargo dependencies")
    parser.add_argument("--source-only", action="store_true",
                        help="Only extract the verified fork source to build/meow-source for host tests")
    args = parser.parse_args()
    if args.source_only:
        print(source_tree(args.offline))
        raise SystemExit
    with build_lock(RUST_BUILD):
        build_rust_core(args.target, args.offline)
