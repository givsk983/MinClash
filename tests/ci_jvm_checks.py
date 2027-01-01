"""Compile the App and run every JVM regression check that needs no Android device.

Mirrors build.py: aapt2 generates R.java from app/res, javac builds app/src for Java 17,
then each tests/*.java check is compiled and run on the host JVM against those classes.
Checks that need a device, the experiments/ sources or prebuilt split artifacts are skipped.
"""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import argparse
import os
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import build  # noqa: E402

JSON_JAR = "json-20240303.jar"
JSON_URL = f"https://repo.maven.apache.org/maven2/org/json/json/20240303/{JSON_JAR}"
JSON_SHA256 = "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed"

# Need the experiments/ sources, or prebuilt build/split-test artifacts.
SKIP = {"HotspotDnsNamespace", "ResolverNetworkCheck", "SessionCheckTest", "SplitPayloadCheck"}
# Checks that write their rendered output into the directory given as the first argument.
OUTPUT_DIR = {"AppRoutingCheck", "DnsSettingsCheck", "PersonalRulesCheck", "RustCompatibilityCheck",
              "SubscriptionMixCheck", "SplitClientScripts"}
# Checks that create their own working files in the directory given as the first argument.
SCRATCH_DIR = {"RoutingMutationsCheck"}


def android_sdk():
    sdk_path = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk_path:
        raise SystemExit("Set ANDROID_HOME to an Android SDK with Platform 36 and Build Tools 36.0.0.")
    sdk = Path(sdk_path)
    android_jar = sdk / "platforms/android-36/android.jar"
    aapt2 = sdk / "build-tools/36.0.0" / ("aapt2.exe" if os.name == "nt" else "aapt2")
    if not android_jar.is_file() or not aapt2.is_file():
        raise SystemExit("Install Android SDK Platform 36 and Build Tools 36.0.0.")
    return android_jar, aapt2


def run(*args, **kwargs):
    return subprocess.run([str(arg) for arg in args], cwd=ROOT, **kwargs)


def compile_app(work, android_jar, aapt2, yaml_jar):
    generated, classes = work / "generated", work / "app"
    for path in (generated, classes):
        shutil.rmtree(path, ignore_errors=True)
        path.mkdir(parents=True)
    resources = work / "res.zip"
    run(aapt2, "compile", "--dir", ROOT / "app/res", "-o", resources, check=True)
    run(aapt2, "link", "-I", android_jar, "--manifest", ROOT / "app/AndroidManifest.xml",
        "--java", generated, "-o", work / "unsigned.apk", resources, check=True)
    sources = sorted((ROOT / "app/src").rglob("*.java")) + sorted(generated.rglob("R.java"))
    run(build.jdk_tool("javac"), "-nowarn", "-encoding", "UTF-8", "--release", "17", "-classpath",
        os.pathsep.join(map(str, (android_jar, yaml_jar))), "-d", classes, *sources, check=True)
    return classes


def check(name, work, app, android_jar, yaml_jar, json_jar, outputs):
    classes = work / "tests" / name
    shutil.rmtree(classes, ignore_errors=True)
    classes.mkdir(parents=True)
    compile_path = os.pathsep.join(map(str, (app, android_jar, yaml_jar, json_jar)))
    compiled = run(build.jdk_tool("javac"), "-nowarn", "-encoding", "UTF-8", "--release", "17",
                   "-classpath", compile_path, "-d", classes, ROOT / "tests" / (name + ".java"),
                   capture_output=True, text=True)
    if compiled.returncode:
        return name, False, "compile failed\n" + compiled.stdout + compiled.stderr
    # org.json from Maven must precede android.jar, whose org.json classes are stubs.
    run_path = os.pathsep.join(map(str, (classes, json_jar, app, android_jar, yaml_jar)))
    args = []
    if name in OUTPUT_DIR:
        target = outputs / name
        target.mkdir(parents=True, exist_ok=True)
        args.append(target)
    with tempfile.TemporaryDirectory() as scratch:
        if name in SCRATCH_DIR:
            args.append(scratch)
        try:
            result = run(build.jdk_tool("java"), f"-Djava.io.tmpdir={scratch}", "-cp", run_path,
                         "io.minclash.app." + name, *args, capture_output=True, text=True, timeout=300)
        except subprocess.TimeoutExpired:
            return name, False, "timed out after 300 s"
    return name, result.returncode == 0, (result.stdout + result.stderr).strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("names", nargs="*", help="Run only these checks (default: all host checks)")
    parser.add_argument("--work", type=Path, default=build.BUILD / "ci-jvm")
    parser.add_argument("--outputs", type=Path, help="Keep rendered check outputs here")
    args = parser.parse_args()

    android_jar, aapt2 = android_sdk()
    build.DOWNLOADS.mkdir(parents=True, exist_ok=True)
    yaml_jar = build.download(build.YAML_JAR, build.YAML_URL, build.YAML_SHA256)
    json_jar = build.download(JSON_JAR, JSON_URL, JSON_SHA256)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    outputs = (args.outputs or work / "outputs").resolve()
    shutil.rmtree(outputs, ignore_errors=True)
    outputs.mkdir(parents=True)

    print("::group::Compile App sources", flush=True)
    app = compile_app(work, android_jar, aapt2, yaml_jar)
    print("::endgroup::", flush=True)

    available = sorted(path.stem for path in (ROOT / "tests").glob("*.java"))
    if args.names:
        unknown = sorted(set(args.names) - set(available))
        if unknown:
            raise SystemExit("Unknown checks: " + ", ".join(unknown))
        names = args.names
    else:
        names = [name for name in available if name not in SKIP and not name.startswith("Android")]
    skipped = sorted(set(available) - set(names))

    with ThreadPoolExecutor(max_workers=min(8, os.cpu_count() or 2)) as pool:
        results = list(pool.map(lambda name: check(name, work, app, android_jar, yaml_jar, json_jar, outputs),
                                names))
    failed = []
    for name, passed, output in results:
        last = output.splitlines()[-1][:160] if output else ""
        print(f"{'ok  ' if passed else 'FAIL'} {name}: {last}", flush=True)
        if not passed:
            failed.append(name)
            print(f"::group::{name} output", flush=True)
            print(output[-6000:], flush=True)
            print("::endgroup::", flush=True)
    print(f"{len(results) - len(failed)}/{len(results)} JVM checks passed")
    if not args.names:
        print("Not run on the host (device, experiments/ or split artifacts): " + ", ".join(skipped))
    if failed:
        print("::error::JVM checks failed: " + ", ".join(failed))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
