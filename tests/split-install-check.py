"""Offline release-package regression. Run with python tests/split-install-check.py NEW-SPLIT.zip."""
import io
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import split_package as pkg

shell = os.environ.get("BASH_EXE", "bash")
new = Path(sys.argv[1])
helper = b'#!/usr/bin/env bash\ncat "$1/protection.json"\n'
control = b'''case "$1" in
    validate) read -r size; [ "$(wc -c)" -eq "$size" ] ;;
    protection-policy|protection-get) cat "$TEST_DATA/protection.json" ;;
    import) read -r size; cat > "$TEST_DATA/config.yaml" ;;
    status) echo state=stopped; echo protection=1 ;;
    *) exit 1 ;;
esac
'''


def fixture(path, stage, legacy=None):
    with ZipFile(path) as z:
        outer = {name: z.read(name) for name in z.namelist()}
    assert outer.pop("bootstrap/files.sha256") == pkg.manifest(outer)
    with ZipFile(io.BytesIO(outer["payload/runtime.zip"])) as z:
        inner = {name: z.read(name) for name in z.namelist()}
    assert outer["bootstrap/b.sha256"] == pkg.manifest(inner)
    inner.update({"control.sh": control, "bin/protection": helper,
                  "bin/live-profile": b"#!/usr/bin/env bash\necho 1\n"})
    if legacy:
        with ZipFile(legacy) as z:
            recovery = {name: z.read(name) for name in pkg.LEGACY}
        assert outer["bootstrap/recovery.sha256"] == pkg.manifest(recovery)
        for name in ("bin/live-profile", "bin/protection"):
            recovery[name] = inner[name]
        for name, content in recovery.items():
            f = stage.parent / "active" / name
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_bytes(content)
        outer["bootstrap/recovery.sha256"] = pkg.manifest(recovery)
        recovery["legacy-control.sh"] = recovery["control.sh"]
        recovery["control.sh"] = outer["bootstrap/legacy-control.sh"]
        outer["bootstrap/a.sha256"] = pkg.manifest(recovery)
    outer["bootstrap/protection"] = helper
    outer["bootstrap/b.sha256"] = pkg.manifest(inner)
    outer["payload/runtime.zip"] = pkg.pack(inner)
    outer["bootstrap/runtime.sha256"] = pkg.manifest({"payload/runtime.zip": outer["payload/runtime.zip"]})
    outer["bootstrap/paths.sh"] = b"""live=1
data=$TEST_DATA
rt=$data/runtime
active=$data/active
pending=$data/pending
old=$active
flock() { [ ! -e "$data/busy" ]; }
sync() { :; }
"""
    for name in ("bootstrap/deploy.sh", "control.sh"):
        script = outer[name].replace(b"/system/bin/sh", b"bash").replace(b"/data/adb/minclash", b"$TEST_DATA")
        script = script.replace(b"/proc/sys/kernel/random/uuid", b'"$data/uuid"')
        if os.name == "nt":  # MSYS derives permission bits from file contents.
            script = script.replace(b'[ "$(stat -c %a "$name")" = "$mode" ]', b':')
        outer[name] = script
    outer["bootstrap/files.sha256"] = pkg.manifest(outer)
    for name, content in outer.items():
        f = stage / name
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_bytes(content)
        f.chmod(pkg.mode(name))
    return pkg.digest(outer["payload/runtime.zip"])


def run(work, script, *args, error=None, packet=None):
    result = subprocess.run([shell, "-c", 'export TEST_DATA=$PWD; flock() { :; }; export -f flock; bash "$@"', "test", script, *args],
                            cwd=work, capture_output=True, input=packet.encode() if packet else None)
    if error is None:
        assert result.returncode == 0, (script, args, result.stdout, result.stderr)
    else:
        assert result.returncode != 0 and error.encode() in result.stderr, (args, result.stderr)
    return result.stdout.decode().strip()


def first_policy(work, key):
    # Optional second argument is the exact App script exported by SplitClientScripts.
    if len(sys.argv) < 3:
        return
    active = work / "active"
    script = Path(sys.argv[2]).read_bytes()
    script = script.replace(b"/data/adb/modules/minclash", b"$TEST_DATA/active")
    script = script.replace(b"/data/adb/minclash", b"$TEST_DATA").replace(b"/system/bin/sh", b"bash")
    manifest = pkg.digest((active / "bootstrap/files.sha256").read_bytes())
    script = script.replace(b"b" * 64, key.encode()).replace(b"c" * 64, manifest.encode())
    (work / "policy.sh").write_bytes(script)
    assert run(work, "policy.sh") == (work / "protection.json").read_text()
    (work / "policy.sh").write_bytes(script.replace(key.encode(), b"d" * 64))
    run(work, "policy.sh", error="")
    (work / "policy.sh").write_bytes(script)
    binary = active / "bootstrap/protection"
    binary.write_bytes(helper + b"# modified")
    run(work, "policy.sh", error="")
    binary.write_bytes(helper)
    run(work, "active/control.sh", "import", packet="11\nmode: rule\n")
    assert (work / "config.yaml").read_bytes() == b"mode: rule\n"
    print("PASS App policy, stale identity, altered helper and first import", flush=True)


def legacy_migration(path):
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
        work = Path(tmp)
        stage = work / "pending"
        key = fixture(new, stage, path)
        (work / "protection.json").write_bytes(b'{"policy":{"strictDns":true}}')
        (work / "uuid").write_bytes(os.urandom(32))
        recovery = pkg.digest((stage / "bootstrap/a.sha256").read_bytes())
        run(work, "pending/bootstrap/deploy.sh", "prepare")
        (work / "active").rename(work / "old")
        stage.rename(work / "active")
        run(work, "active/bootstrap/deploy.sh", "takeover")
        state = (work / "runtime/state").read_text()
        assert "candidate=" + key in state and "good=" + recovery in state
        print("PASS legacy migration", flush=True)


def scenario(old, stable):
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
        work = Path(tmp)
        stage, active = work / "pending", work / "active"
        rt = work / "runtime"
        state = rt / "state"
        policy = work / "protection.json"
        policy.write_bytes(b'{"policy":{"strictDns":true}}')
        key = fixture(old, stage)
        if old == new:
            active.mkdir()
            shutil.copy(stage / "module.prop", active)
        (work / "uuid").write_bytes(os.urandom(32))
        run(work, "pending/bootstrap/deploy.sh", "prepare")
        if active.exists():
            active.rename(work / "placeholder")
        stage.rename(active)
        run(work, "active/bootstrap/deploy.sh", "takeover")
        assert "candidate=" + key in state.read_text()
        if not stable:
            if old != new:
                run(work, "active/control.sh", "protection-get", error="")
            first_policy(work, key)
        if stable:
            state.write_bytes(state.read_bytes().replace(b"phase=prepared", b"phase=confirmed")
                              .replace(b"selected=-", b"selected=" + key.encode())
                              .replace(b"good=-", b"good=" + key.encode())
                              .replace(b"candidate=" + key.encode(), b"candidate=-"))
        saved = state.read_bytes()
        latest = (rt / "latest-install").read_bytes()
        (work / "config.yaml").write_bytes(b"mode: rule\n")
        incoming = fixture(new, stage)
        (work / "uuid").write_bytes(os.urandom(32))
        if not stable:
            shutil.copy(stage / "module.prop", active)
        if old == new:
            (work / "busy").touch()
            run(work, "pending/bootstrap/deploy.sh", "prepare", error="Update lock")
            (work / "busy").unlink()
            state.write_bytes(saved.replace(b"phase=prepared", b"phase=switching"))
            run(work, "pending/bootstrap/deploy.sh", "prepare", error="trial in progress")
            state.write_bytes(saved)
            runtime = rt / "versions" / key / "control.sh"
            runtime.write_bytes(b"modified")
            run(work, "pending/bootstrap/deploy.sh", "prepare", error="verification failed")
            runtime.write_bytes(control)
        run(work, "pending/bootstrap/deploy.sh", "prepare")
        assert state.read_bytes() == saved and (rt / "latest-install").read_bytes() == latest
        active.rename(work / "original")
        stage.rename(active)
        run(work, "active/bootstrap/deploy.sh", "takeover")
        assert (rt / "latest-install").read_bytes() == (active / "install-id").read_bytes()
        assert "candidate=" + incoming in state.read_text()
        assert "good=" + (key if stable else "-") + "\n" in state.read_text()
        assert (work / "config.yaml").read_bytes() == b"mode: rule\n"
        if not stable:
            for cmd in ("protection-policy", "protection-get"):
                assert run(work, "active/control.sh", cmd) == policy.read_text()
        assert policy.read_bytes() == b'{"policy":{"strictDns":true}}'
        print("PASS", old.name, "confirmed" if stable else "first-use", flush=True)


legacy = next((ROOT / "dist/release-4.5.9").glob("*-rust.zip"), None)
if legacy:
    legacy_migration(legacy)
scenario(new, False)
for release in ("4.6.2", "4.6.0", "4.6.1"):
    path = next((ROOT / "dist" / ("release-" + release)).glob("*split.zip"), None)
    if path:
        scenario(path, True)
        if release == "4.6.2":
            scenario(path, False)
