"""Build the pinned Rust Mihomo (meow-rs) Android compatibility candidate."""

import argparse
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import tempfile

from build import BUILD, DOWNLOADS, build_lock, download, ndk_clang, sha256
from build_core import extract_source
from meow_patches import apply as apply_android_patches


COMMIT = "8e4e948464656380f46f3a98cb168fc35d7708db"
SOURCE_SHA256 = "bd73395612a3f1c4a8f6524c8d753c40242f8942460d5fa2ff68ffcde9ebaaf9"
RUST_BUILD = BUILD / "rust-mihomo"


def build_rust_core(target, offline=False):
    DOWNLOADS.mkdir(parents=True, exist_ok=True)
    archive_name = f"meow-{COMMIT}.tar.gz"
    if offline and not (DOWNLOADS / archive_name).is_file():
        raise RuntimeError(f"Offline build requires {DOWNLOADS / archive_name}")
    archive = download(archive_name, f"https://codeload.github.com/meow-rs/meow-rs/tar.gz/{COMMIT}", SOURCE_SHA256)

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
        source = Path(temporary).resolve()
        extract_source(archive, source, f"meow-rs-{COMMIT}/")
        apply_android_patches(source)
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
    args = parser.parse_args()
    with build_lock(RUST_BUILD):
        build_rust_core(args.target, args.offline)
