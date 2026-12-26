import argparse
from contextlib import contextmanager
from dataclasses import dataclass
from io import BytesIO
from pathlib import Path
import hashlib
import os
import re
import shutil
import struct
import subprocess
import tempfile
import urllib.request
import zipfile
from build_core import build_mihomo


ROOT = Path(__file__).resolve().parent
BUILD = ROOT / "build"
DOWNLOADS = BUILD / "downloads"
DIST = ROOT / "dist"
SNAKEYAML = "2.5"
YAML_JAR = f"snakeyaml-{SNAKEYAML}.jar"
RELEASE_CERT_SHA256 = "8c7b06c0539fc7cab859a13f82836465de2359d2a4dd45ccac5804c35e5f5ef1"


@dataclass(frozen=True)
class ModuleArchive:
    data: bytes
    digest: str
    properties: str

    def add_to(self, apk):
        apk.writestr("assets/minclash-module.zip", self.data, zipfile.ZIP_STORED)
        apk.writestr("assets/minclash-module.sha256", self.digest + "\n")
        apk.writestr("assets/minclash-module.properties", self.properties)


def read_module_archive(path, expected_sha256=None):
    # Keep the verified bytes so packaging cannot read a different archive later.
    data = path.read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    if expected_sha256 is not None and digest != expected_sha256.lower():
        raise RuntimeError(f"SHA-256 mismatch for {path}: expected {expected_sha256.lower()}, got {digest}")

    try:
        with zipfile.ZipFile(BytesIO(data)) as archive:
            if "split-production" in archive.namelist():
                from split_package import verify_outer
                verified = verify_outer(data, digest, True)
                return production_archive(data, verified["payload/runtime.zip"])
            if "split-only-test" in archive.namelist() or "payload/runtime.zip" in archive.namelist():
                raise RuntimeError("Split test packages require --split-test.")
            if "rust-only-test" in archive.namelist():
                raise RuntimeError(f"Rust-only test modules cannot be embedded in an APK: {path}")
            rust_only = "rust-standalone" in archive.namelist()
            if archive.namelist().count("module.prop") != 1:
                raise RuntimeError(f"Expected exactly one module.prop in {path}.")
            properties_text = archive.read("module.prop").decode("utf-8")
    except (zipfile.BadZipFile, UnicodeDecodeError) as error:
        raise RuntimeError(f"Invalid module ZIP or module.prop: {path}") from error

    metadata_keys = ("version", "versionCode", "revision")
    properties = {}
    for line in properties_text.splitlines():
        key, _, value = line.partition("=")
        if key in ("id", *metadata_keys):
            if key in properties:
                raise RuntimeError(f"Duplicate {key} in {path} module.prop.")
            properties[key] = value
    if properties.get("id") != "minclash":
        raise RuntimeError(f"Expected a MinClash module ZIP: {path}")
    version = properties.get("version", "")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._+\-]*", version):
        raise RuntimeError(f"Invalid module version in {path}.")
    if version in ("0.0.1", "0.0.2"):
        properties.setdefault("revision", "1")
    for key in ("versionCode", "revision"):
        value = properties.get(key, "")
        if not re.fullmatch(r"[0-9]{1,10}", value) or not 0 < int(value) <= 2_147_483_647:
            raise RuntimeError(f"Invalid module {key} in {path}.")
    metadata = "".join(f"{key}={properties[key]}\n" for key in metadata_keys)
    if rust_only:
        metadata += "rustOnly=true\n"
    return ModuleArchive(data, digest, metadata)


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def download(name, url, expected):
    path = DOWNLOADS / name
    if not path.exists():
        print(f"Downloading {name}", flush=True)
        partial = path.with_suffix(path.suffix + ".partial")
        with urllib.request.urlopen(url, timeout=90) as source, partial.open("wb") as target:
            shutil.copyfileobj(source, target)
        if sha256(partial) != expected:
            partial.unlink()
            raise RuntimeError(f"SHA-256 mismatch for {name}")
        partial.replace(path)
    elif sha256(path) != expected:
        raise RuntimeError(f"SHA-256 mismatch for {path}. Replace the cached file with the official download.")
    return path


def execute(*args):
    subprocess.run([str(arg) for arg in args], cwd=ROOT, check=True)


def jdk_tool(name):
    if home := os.environ.get("JAVA_HOME"):
        return Path(home) / "bin" / (name + (".exe" if os.name == "nt" else ""))
    if executable := shutil.which(name):
        return executable
    raise RuntimeError("Set JAVA_HOME to a JDK 17 or newer.")


def reset_compilation_directory(name):
    directory = (BUILD / name).resolve()
    if (name not in ("classes", "generated") or directory.parent != BUILD.resolve()
            or not directory.is_relative_to(ROOT.resolve())):
        raise RuntimeError("Compilation output must stay directly inside the build directory.")
    if directory.exists():
        shutil.rmtree(directory)
    directory.mkdir()
    return directory


def store_verified_apk(apk, aapt2, output=None, package_name="io.minclash.app"):
    output = output or DIST
    badging = subprocess.check_output([str(aapt2), "dump", "badging", str(apk)], encoding="utf-8")
    package = re.search(rf"^package: name='{re.escape(package_name)}' versionCode='[0-9]+' "
                        r"versionName='([0-9]+\.[0-9]+\.[0-9]+)'(?: |$)", badging, re.MULTILINE)
    if not package:
        raise RuntimeError("Cannot determine the MinClash version from the signed APK.")
    versioned = output / f"MinClash-{package[1]}.apk"
    current = output / "MinClash.apk"
    with tempfile.TemporaryDirectory(dir=output) as temporary:
        stage = Path(temporary)
        shutil.copyfile(apk, stage / versioned.name)
        shutil.copyfile(stage / versioned.name, stage / current.name)
        previous = stage / "previous.apk"
        if versioned.exists():
            shutil.copyfile(versioned, previous)
        (stage / versioned.name).replace(versioned)
        try:
            (stage / current.name).replace(current)
        except OSError:
            if previous.exists():
                previous.replace(versioned)
            else:
                versioned.unlink()
            raise
    print(f"Versioned APK: {versioned}")


@contextmanager
def build_lock(directory=None):
    directory = BUILD if directory is None else directory
    directory.mkdir(parents=True, exist_ok=True)
    with (directory / "minclash-build.lock").open("a+b") as lock:
        try:
            if os.name == "nt":
                import msvcrt
                lock.seek(0)
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as error:
            raise RuntimeError("Cannot acquire the build lock. Check for another MinClash build.") from error
        yield


def build_apk(yaml_jar, apache_license, module_archive, keystore, release, output=None, lab=False):
    sdk_path = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk_path and os.name == "nt":
        sdk_path = Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk"
    if not sdk_path:
        raise RuntimeError("Set ANDROID_HOME to your Android SDK.")
    sdk = Path(sdk_path)
    android_jar = sdk / "platforms" / "android-36" / "android.jar"
    tools = sdk / "build-tools" / "36.0.0"
    if not android_jar.is_file() or not tools.is_dir():
        raise RuntimeError("Install Android SDK Platform 36 and Build Tools 36.0.0.")

    def sdk_tool(name):
        return tools / (name + (".exe" if os.name == "nt" else ""))

    java = jdk_tool("java")
    classes = reset_compilation_directory("classes")
    generated = reset_compilation_directory("generated")
    resources = BUILD / "res.zip"
    execute(sdk_tool("aapt2"), "compile", "--dir", ROOT / "app/res", "-o", resources)
    base = BUILD / "unsigned.apk"
    package_name = "io.minclash.lab" if lab else "io.minclash.app"
    if lab and release:
        raise ValueError("Lab builds cannot be released")
    manifest = ROOT / "app/AndroidManifest.xml"
    rename = []
    if lab:
        # Keep Java class names (including alias targets) independent of the install ID.
        xml = manifest.read_text(encoding="utf-8").replace('android:targetActivity=".', 'android:targetActivity="io.minclash.app.')
        xml = xml.replace('android:label="MinClash"', 'android:label="MinClash Lab"')
        manifest = generated / "AndroidManifest.xml"
        manifest.write_text(xml, encoding="utf-8")
        rename = ["--rename-manifest-package", package_name]
    execute(sdk_tool("aapt2"), "link", "-I", android_jar, *rename, "--manifest",
            manifest, "--java", generated, "-o", base, resources)
    sources = sorted((ROOT / "app/src").rglob("*.java")) + sorted(generated.rglob("R.java"))
    execute(jdk_tool("javac"), "-encoding", "UTF-8", "--release", "17", "-classpath",
            os.pathsep.join(map(str, (android_jar, yaml_jar))), "-d", classes, *sources)

    # Keep only the Java 8 classes from SnakeYAML's multi-release JAR.
    dex_input = BUILD / "dex-input.jar"
    with zipfile.ZipFile(dex_input, "w", zipfile.ZIP_DEFLATED) as target:
        for compiled in sorted(classes.rglob("*.class")):
            target.write(compiled, compiled.relative_to(classes).as_posix())
        with zipfile.ZipFile(yaml_jar) as dependency:
            for name in dependency.namelist():
                if name.startswith("org/yaml/snakeyaml/") and name.endswith(".class"):
                    target.writestr(name, dependency.read(name))

    dex = BUILD / "dex.zip"
    execute(java, "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--min-api", "28",
            "--lib", android_jar, "--output", dex, dex_input)
    with zipfile.ZipFile(dex) as compiled, zipfile.ZipFile(base, "a") as target:
        for name in compiled.namelist():
            target.writestr(name, compiled.read(name))
        target.write(apache_license, "assets/licenses/snakeyaml-LICENSE.txt", zipfile.ZIP_DEFLATED)
        target.write(ROOT / "module/root-env.sh", "assets/root-env.sh", zipfile.ZIP_DEFLATED)
        module_archive.add_to(target)

    aligned = BUILD / "aligned.apk"
    execute(sdk_tool("zipalign"), "-f", "4", base, aligned)
    if not keystore.exists():
        execute(jdk_tool("keytool"), "-genkeypair", "-noprompt", "-keystore", keystore,
                "-storepass", "android", "-keypass", "android", "-alias", "minclashdebug", "-keyalg", "RSA",
                "-keysize", "2048", "-validity", "10000", "-dname", "CN=MinClash Local Debug")
    signer = tools / "lib/apksigner.jar"
    apk = BUILD / "signed.apk"
    key_alias = os.environ.get("MINCLASH_KEY_ALIAS", "minclashdebug")
    key_pass = os.environ.get("MINCLASH_KEYSTORE_PASS", "android")
    execute(java, "-jar", signer, "sign", "--ks", keystore, "--ks-pass", f"pass:{key_pass}",
            "--ks-key-alias", key_alias, "--v2-signing-enabled", "true",
            "--v4-signing-enabled", "false", "--out", apk, aligned)
    verified = subprocess.check_output(
        [str(java), "-jar", str(signer), "verify", "--verbose", "--print-certs", str(apk)], text=True)
    print(verified, end="")
    if release and f"Signer #1 certificate SHA-256 digest: {RELEASE_CERT_SHA256}" not in verified.splitlines():
        raise RuntimeError("The signing certificate differs from the published MinClash APK.")
    store_verified_apk(apk, sdk_tool("aapt2"), output, package_name)


def ndk_clang():
    ndk_path = os.environ.get("ANDROID_NDK_HOME")
    if not ndk_path:
        sdk_path = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        if not sdk_path and os.name == "nt":
            sdk_path = Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk"
        if not sdk_path:
            raise RuntimeError("Set ANDROID_NDK_HOME to your Android NDK.")
        ndk_path = Path(sdk_path) / "ndk" / "27.0.12077973"
    prebuilt = Path(ndk_path) / "toolchains" / "llvm" / "prebuilt"
    clang_name = "clang.exe" if os.name == "nt" else "clang"
    clang = next(prebuilt.glob(f"*/bin/{clang_name}"), None)
    if clang is None:
        raise RuntimeError("Install Android NDK 27.0.12077973 or set ANDROID_NDK_HOME.")
    return clang


def build_socket_request():
    clang = ndk_clang()
    binary = BUILD / "socket-request"
    execute(clang, "--target=aarch64-linux-android28", "-O2", "-Wall", "-Wextra",
            "-Wl,-z,max-page-size=16384", "-s", ROOT / "module-src/socket-request.c", "-o", binary)
    return binary


def build_live_profile():
    rustc = os.environ.get("MINCLASH_RUSTC") or shutil.which("rustc")
    if not rustc:
        raise RuntimeError("Install Rust 1.85 or newer and the aarch64-linux-android target, or set MINCLASH_RUSTC.")
    version_out = subprocess.check_output([rustc, "--version"], text=True).split()
    if len(version_out) < 2 or not re.match(r"[0-9]+\.[0-9]+", version_out[1]):
        raise RuntimeError(f"Unexpected rustc version output: {' '.join(version_out)}")
    major, minor = (int(part) for part in version_out[1].split(".")[:2])
    if (major, minor) < (1, 85):
        raise RuntimeError(f"Install Rust 1.85 or newer, received {version_out[1]}.")
    binary = BUILD / "live-profile"
    execute(rustc, "--edition=2024", "--crate-name", "minclash_live_profile", "--target=aarch64-linux-android",
            "-C", f"linker={ndk_clang()}", "-C", "link-arg=--target=aarch64-linux-android28",
            "-C", "link-arg=-Wl,-z,max-page-size=16384", "-C", "opt-level=s", "-C", "lto=thin",
            "-C", "panic=abort", "-C", "strip=symbols", "--remap-path-prefix", f"{ROOT}=.",
            ROOT / "module-src/live-profile.rs", "-o", binary)
    return binary


def build_protection():
    target = "aarch64-linux-android"
    cargo = os.environ.get("MINCLASH_CARGO", "cargo")
    manifest = ROOT / "module-src/protection/Cargo.toml"
    target_dir = BUILD / "rust-protection-target"
    env = dict(os.environ,
               CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=str(ndk_clang()),
               CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS=(
                   "-C link-arg=--target=aarch64-linux-android28 -C link-arg=-Wl,-z,max-page-size=16384"))
    subprocess.run([cargo, "build", "--locked", "--release", "--target", target,
                    "--target-dir", str(target_dir), "--manifest-path", str(manifest)], env=env, check=True)
    binary = target_dir / target / "release/minclash-protection"
    check_arm64_elf(binary)
    return binary


def check_arm64_elf(path):
    with path.open("rb") as source:
        elf = source.read(64)
    if len(elf) < 64 or elf[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", elf, 18)[0] != 183:
        raise RuntimeError(f"Expected a little-endian ARM64 ELF for the Root module: {path}")


def build_module(core, license_path, rust_trial=None, *, rust_default=None, standalone=False):
    rust_only = core is None
    if standalone and not rust_only:
        raise ValueError("Standalone builds must omit Go")
    if rust_only and (rust_default is None or license_path is not None):
        raise ValueError("A Rust-only module requires a default Rust core and no Go license")
    if not rust_only:
        check_arm64_elf(core)
    if rust_trial is not None and rust_default is not None:
        raise ValueError("Choose either the Rust trial or the Rust default")
    rust = rust_default if rust_trial is None else rust_trial
    if rust is not None:
        check_arm64_elf(rust / "meow")
        check_arm64_elf(rust / "libc++_shared.so")
        if not (rust / "LICENSE-meow.txt").is_file():
            raise RuntimeError(f"Rust core is missing its meow license: {rust}")

    def entry(path, permissions=0o644):
        info = zipfile.ZipInfo(path)
        info.create_system = 3
        info.external_attr = (0o100000 | permissions) << 16
        info.compress_type = zipfile.ZIP_DEFLATED
        return info

    def add(target, source, path, permissions=0o644):
        with source.open("rb") as file, target.open(entry(path, permissions), "w") as output:
            shutil.copyfileobj(file, output)

    version = next(line.removeprefix("version=") for line in
                   (ROOT / "module/module.prop").read_text(encoding="utf-8").splitlines()
                   if line.startswith("version="))
    socket_request = build_socket_request()
    live_profile = build_live_profile()
    protection = build_protection() if rust is not None else None
    suffix = "-rust-trial" if rust_trial is not None else ""
    if rust_only:
        suffix = "-rust" if standalone else "-rust-only"
    module_archive = BUILD / f"MinClash-Root-arm64-v{version}{suffix}.zip"
    with zipfile.ZipFile(module_archive, "w") as target:
        for source in sorted((ROOT / "module").iterdir()):
            if rust_only and source.name == "MIHOMO-SOURCE.txt":
                continue
            if source.suffix == ".sh" and b"\r" in source.read_bytes():
                raise RuntimeError(f"Use LF line endings in {source}")
            if standalone and source.name == "module.prop":
                metadata = source.read_text(encoding="utf-8").splitlines()
                metadata = ["description=Rust meow-rs ARM64 with application protection and strict DNS. No Go fallback."
                            if line.startswith("description=") else line for line in metadata]
                target.writestr(entry(source.name), ("\n".join(metadata) + "\n").encode())
                continue
            add(target, source, source.name, 0o755 if source.suffix == ".sh" else 0o644)
        if rust_only:
            target.writestr(entry("rust-standalone" if standalone else "rust-only-test"), b"")
        else:
            add(target, core, "bin/mihomo", 0o755)
        add(target, socket_request, "bin/socket-request", 0o755)
        add(target, live_profile, "bin/live-profile", 0o755)
        if not rust_only:
            add(target, license_path, "LICENSE-mihomo.txt")
        if rust is not None:
            target.writestr(entry("rust-trial.sh", 0o755), rust_launcher())
            add(target, protection, "bin/protection", 0o755)
            add(target, rust / "meow", "bin/meow", 0o755)
            add(target, rust / "libc++_shared.so", "bin/libc++_shared.so")
            add(target, rust / "LICENSE-meow.txt", "LICENSE-meow.txt")
        if rust_default is not None:
            target.writestr(entry("rust-default"), b"")
    return module_archive


def production_archive(outer, inner):
    from split_package import digest, FORMAL, COMPONENT
    props = dict(line.split("=", 1) for line in COMPONENT.decode().splitlines())
    metadata = (FORMAL.decode() + "rustOnly=true\nruntimeSha256=" + digest(inner)
                + f"\nruntimeVersion={props['version']}\nruntimeRevision={props['revision']}\n")
    return ModuleArchive(outer, digest(outer), metadata)


def rust_launcher():
    # The split bootstrap verifies a fixed runtime file set. Ship the helper
    # in the authenticated launcher so bootstrap API 1 can update in place.
    import base64
    dex = session_dex([ROOT / "module-src/ResolverNetwork.java"])
    script = (ROOT / "experiments/rust-core/module-trial.sh").read_bytes()
    assert script.count(b"@RESOLVER_DEX@") == 1
    return script.replace(b"@RESOLVER_DEX@", base64.b64encode(dex))


def session_dex(sources=None):
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
               or Path(os.environ.get("LOCALAPPDATA", ".")) / "Android/Sdk")
    android = sdk / "platforms/android-36/android.jar"
    with tempfile.TemporaryDirectory(dir=BUILD) as tmp:
        classes = Path(tmp)
        execute(jdk_tool("javac"), "-encoding", "UTF-8", "--release", "17", "-classpath", android,
                "-d", classes, *(sources or [ROOT / "experiments/lightweight/SessionCheck.java",
                ROOT / "app/src/io/minclash/app/ControlResponse.java"]))
        execute(jdk_tool("java"), "-cp", sdk / "build-tools/36.0.0/lib/d8.jar",
                "com.android.tools.r8.D8", "--min-api", "28", "--lib", android, "--output", classes,
                *sorted(classes.rglob("*.class")))
        return (classes / "classes.dex").read_bytes()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--release", action="store_true", help="Require the published APK signing certificate.")
    parser.add_argument("--module-zip", type=Path, help="Build only the APK using an existing MinClash module ZIP.")
    parser.add_argument("--module-sha256", help="Expected SHA-256 of the ZIP supplied with --module-zip.")
    rust_tests = parser.add_mutually_exclusive_group()
    rust_tests.add_argument("--split-test", type=Path, help="Build isolated split fixtures from published Rust 1.3.2.")
    rust_tests.add_argument("--rust-trial-module", type=Path, help="Build a local dual-core Root module using the ARM64 build_rust_core.py output directory.")
    rust_tests.add_argument("--rust-only-module", type=Path, help="Build a Rust-only module for isolated tests using the ARM64 build_rust_core.py output directory.")
    rust_tests.add_argument("--rust-only-apk", type=Path, help="Build an APK with an installable Rust-only module from ARM64 build_rust_core.py output.")
    options = parser.parse_args()
    if options.split_test:
        if options.release or options.module_zip or options.module_sha256:
            parser.error("--split-test cannot be combined with release or existing APK inputs.")
        from split_package import build_split, digest, MODULE, RUNTIME
        with build_lock():
            outer, inner = build_split(options.split_test.read_bytes(), session_dex())
            output = BUILD / "split-test"
            output.mkdir(exist_ok=True)
            (output / "minclash-module.zip").write_bytes(outer)
            (output / "runtime.zip").write_bytes(inner)
            runtime = dict(line.split("=", 1) for line in RUNTIME.decode("ascii").splitlines())
            metadata = (MODULE.decode("ascii") + "rustOnly=true\nruntimeSha256=" + digest(inner)
                        + f"\nruntimeVersion={runtime['version']}\nruntimeRevision={runtime['revision']}\n")
            archive = ModuleArchive(outer, digest(outer), metadata)
            build_apk(DOWNLOADS / YAML_JAR, DOWNLOADS / "apache-2.0-LICENSE", archive,
                      output / "debug.keystore", False, output, lab=True)
            with zipfile.ZipFile(output / "MinClash.apk") as apk:
                if apk.read("assets/minclash-module.zip") != outer:
                    raise RuntimeError("Embedded split archive differs from export.")
            print("Split test only:", output, digest(outer), digest(inner))
        return
    if options.rust_only_apk and options.module_zip:
        parser.error("--rust-only-apk cannot be combined with --module-zip.")
    if (options.module_zip is None) != (options.module_sha256 is None):
        parser.error("--module-zip and --module-sha256 must be supplied together.")
    if options.module_sha256 is not None and not re.fullmatch(r"[0-9a-fA-F]{64}", options.module_sha256):
        parser.error("--module-sha256 must contain 64 hexadecimal digits.")
    if (options.rust_trial_module is not None or options.rust_only_module is not None) and (
            options.release or options.module_zip is not None):
        parser.error("Rust test module builds cannot be combined with APK build options.")
    with build_lock():
        if options.rust_only_module is not None:
            path = build_module(None, None, rust_default=options.rust_only_module)
            print(f"Rust-only test module: {path}\nSHA-256: {sha256(path)}")
        elif options.rust_trial_module is not None:
            core, license_path, _ = build_mihomo(download, ndk_clang())
            path = build_module(core, license_path, options.rust_trial_module)
            print(f"Rust trial module: {path}\nSHA-256: {sha256(path)}")
        else:
            assemble(options)


def build_default_rust():
    from build_rust_core import RUST_BUILD, build_rust_core

    with build_lock(RUST_BUILD):
        return build_rust_core("aarch64-linux-android").parent


def assemble(options):
    keystore = Path(os.environ.get("MINCLASH_KEYSTORE", BUILD / "debug.keystore")).resolve()
    if options.release and not keystore.is_file():
        raise RuntimeError("Restore the MinClash signing keystore or set MINCLASH_KEYSTORE before building a release.")
    module_archive = None
    if options.module_zip is not None:
        module_archive = read_module_archive(options.module_zip, options.module_sha256)
    DOWNLOADS.mkdir(parents=True, exist_ok=True)
    output = DIST / "rust-only" if options.rust_only_apk else DIST
    output.mkdir(parents=True, exist_ok=True)
    yaml_jar = download(YAML_JAR, f"https://repo.maven.apache.org/maven2/org/yaml/snakeyaml/{SNAKEYAML}/{YAML_JAR}",
                        "e6682acf1ace77508ef13649cbf4f8d09d2cf5457bdb61d25ffb6ac0233d78dd")
    apache_license = download("apache-2.0-LICENSE", "https://www.apache.org/licenses/LICENSE-2.0.txt",
                              "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30")
    module_path = None
    core_source = None
    if options.rust_only_apk:
        module_path = build_module(None, None, rust_default=options.rust_only_apk, standalone=True)
        module_archive = read_module_archive(module_path)
    elif module_archive is None:
        from split_package import build_production
        runtime = build_module(None, None, rust_default=build_default_rust(), standalone=True)
        outer, inner = build_production(runtime.read_bytes(), session_dex())
        module_archive = production_archive(outer, inner)
        module_path = runtime.with_name(runtime.stem + "-split.zip")
        module_path.write_bytes(outer)
        (output / (runtime.stem + "-runtime.zip")).write_bytes(inner)
    build_apk(yaml_jar, apache_license, module_archive, keystore, options.release, output)
    if module_path is not None:
        (output / module_path.name).write_bytes(module_archive.data)
        if core_source is not None:
            shutil.copyfile(core_source, output / core_source.name)
    apk = output / "MinClash.apk"
    print(f"APK (module included): {apk}\nSHA-256: {sha256(apk)}")


if __name__ == "__main__":
    main()
