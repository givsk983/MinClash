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


def fixture(path, stage, legacy=None, *, published=False, protection=helper):
    with ZipFile(path) as z:
        outer = {name: z.read(name) for name in z.namelist()}
    assert outer.pop("bootstrap/files.sha256") == pkg.manifest(outer)
    with ZipFile(io.BytesIO(outer["payload/runtime.zip"])) as z:
        inner = {name: z.read(name) for name in z.namelist()}
    assert outer["bootstrap/b.sha256"] == pkg.manifest(inner)
    if not published:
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
    outer["bootstrap/protection"] = protection
    outer["bootstrap/b.sha256"] = pkg.manifest(inner)
    if not published:
        outer["payload/runtime.zip"] = pkg.pack(inner)
    outer["bootstrap/runtime.sha256"] = pkg.manifest({"payload/runtime.zip": outer["payload/runtime.zip"]})
    paths = outer["bootstrap/paths.sh"]
    outer["bootstrap/paths.sh"] = b"""live=1
data=$TEST_DATA
rt=$data/runtime
active=$data/active
pending=$data/pending
staged_image=$data/modules_update.img
old=$active
flock() { [ ! -e "$data/busy" ]; }
sync() { :; }
"""
    if b"released_manifest()" in paths:
        outer["bootstrap/paths.sh"] += paths[paths.index(b"released_manifest()"):]
    if os.name == "nt":
        outer["bootstrap/paths.sh"] = outer["bootstrap/paths.sh"].replace(
            b'$(stat -c %u:%a "$data/.split-lab")', b'0:600')
    if published:
        # Exercise the packaged manager check with the actual validator path.
        # Stand in for the ARM64 parser only after that check succeeds.
        entry = inner["control.sh"]
        guard = entry[entry.index(b"MANAGER=$MODDIR"):entry.index(b"\n", entry.index(b"enabled()"))]
        guard = guard.replace(b"/data/adb/modules/minclash", b"$TEST_DATA/active")
        guard = guard.replace(b"/data/adb/minclash", b"$TEST_DATA")
        outer["bootstrap/paths.sh"] += b'''
bash() (
    [ "$2" = validate ] && [ -f "$1" ] || exit 1
    MODDIR=${1%/*}
''' + guard + b'''
    enabled || { echo 'Enable the MinClash module in Magisk first.' >&2; exit 1; }
    read -r size
    [ "$size" = 11 ] && [ "$(cat)" = 'mode: rule' ] || exit 1
    cat "$MODDIR/.owned" >> "$TEST_DATA/validated"
)
'''
    for name in ("bootstrap/deploy.sh", "control.sh"):
        script = outer[name].replace(b"/system/bin/sh", b"bash").replace(b"/data/adb/minclash", b"$TEST_DATA")
        if published:  # Keep the real ZIP identity and manifest, stub ARM64 probes on the host.
            script = script.replace(b"$(bin/live-profile --protocol)", b"1")
            script = script.replace(b'bin/protection "$data" policy', b'cat "$data/protection.json"')
        script = script.replace(b"/proc/sys/kernel/random/uuid", b'"$data/uuid"')
        script = script.replace(b"/proc/sys/kernel/random/boot_id", b'"$data/boot-id"')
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


def nova_first_install():
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
        work = Path(tmp)
        stage = work / "pending"
        key = fixture(new, stage, published=True)
        (work / "uuid").write_bytes(os.urandom(32))
        (work / "protection.json").write_bytes(b'{"policy":{"strictDns":true}}')
        (work / "config.yaml").write_bytes(b"mode: rule\n")
        run(work, "pending/bootstrap/deploy.sh", "prepare")
        assert not (work / "active").exists()
        assert (work / "validated").read_text() == key
        stage.rename(work / "active")
        run(work, "active/bootstrap/deploy.sh", "takeover")
        assert "candidate=" + key in (work / "runtime/state").read_text()
        assert (work / "config.yaml").read_bytes() == b"mode: rule\n"
        print("PASS Nova saved configuration without active directory or runtime state", flush=True)


def staged_mirror():
    # KernelSU copies a staged module.prop over the active one before reboot.
    # Non-prepare operations must still pass the bootstrap self-check.
    probe = b'#!/usr/bin/env bash\necho >> "$1/policy-reads"\ncat "$1/protection.json"\n'
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
        work = Path(tmp)
        stage, active = work / "pending", work / "active"
        fixture(new, stage, published=True, protection=probe)
        (work / "uuid").write_bytes(os.urandom(32))
        (work / "protection.json").write_bytes(b'{"policy":{"strictDns":true}}')
        (work / "config.yaml").write_bytes(b"mode: rule\n")
        run(work, "pending/bootstrap/deploy.sh", "prepare")
        stage.rename(active)
        run(work, "active/bootstrap/deploy.sh", "takeover")
        reads = work / "policy-reads"

        def checked():
            before = reads.read_bytes().count(b"\n") if reads.exists() else 0
            # The probe runs right after the self-check. The wrong transaction
            # then stops the offline step, so its exit status is not checked.
            subprocess.run([shell, "-c", 'export TEST_DATA=$PWD; bash "$@"', "test",
                            "active/bootstrap/deploy.sh", "cancel", "f" * 64], cwd=work, capture_output=True)
            return reads.read_bytes().count(b"\n") > before

        prop = active / "module.prop"
        original = prop.read_bytes()
        staged = original.replace(b"version=", b"version=9.") + b"staged\n"
        assert checked(), "intact active module"
        prop.write_bytes(staged)
        assert not checked(), "modified descriptor without staged module"
        stage.mkdir()
        (stage / "module.prop").write_bytes(staged)
        assert checked(), "descriptor mirrored from staged module"
        (stage / "module.prop").write_bytes(staged + b"other\n")
        assert not checked(), "descriptor differs from staged module"
        (stage / "module.prop").unlink()
        (stage / "module.prop").symlink_to(prop)
        assert not checked(), "staged descriptor is a symlink"
        (stage / "module.prop").unlink()
        (stage / "module.prop").write_bytes(staged)
        (active / "control.sh").write_bytes((active / "control.sh").read_bytes() + b"# modified\n")
        assert not checked(), "mirrored descriptor does not excuse other files"
        print("PASS staged module.prop mirror keeps active self-check", flush=True)


def image_mirror():
    # M20: KernelSU <= 1.0.5 and the KernelSU Next overlayfs build <= 1.1.1
    # stage into modules_update.img and unmount it before returning. The
    # active module then holds the mirrored descriptor and no pending copy.
    probe = b'#!/usr/bin/env bash\necho >> "$1/policy-reads"\ncat "$1/protection.json"\n'
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
        work = Path(tmp)
        stage, active, rt = work / "pending", work / "active", work / "runtime"
        fixture(new, stage, published=True, protection=probe)
        (work / "uuid").write_bytes(os.urandom(32))
        (work / "protection.json").write_bytes(b'{"policy":{"strictDns":true}}')
        (work / "config.yaml").write_bytes(b"mode: rule\n")
        run(work, "pending/bootstrap/deploy.sh", "prepare")
        stage.rename(active)
        run(work, "active/bootstrap/deploy.sh", "takeover")
        # Stage the next package with a different descriptor as an upgrade.
        fixture(new, stage, published=True, protection=probe)
        prop = stage / "module.prop"
        prop.write_bytes(prop.read_bytes().replace(b"version=", b"version=9.") + b"staged\n")
        files = {f.relative_to(stage).as_posix(): f.read_bytes() for f in stage.rglob("*")
                 if f.is_file() and f.relative_to(stage).as_posix() != "bootstrap/files.sha256"}
        (stage / "bootstrap/files.sha256").write_bytes(pkg.manifest(files))
        (work / "uuid").write_bytes(os.urandom(32))
        run(work, "pending/bootstrap/deploy.sh", "prepare")
        staged, prior, _ = (rt / "next-install").read_text().split()
        assert prior == (rt / "latest-install").read_text()
        descriptor = rt / ("descriptor-" + staged)
        assert descriptor.read_bytes() == prop.read_bytes(), "prepare records the incoming descriptor"
        staged_prop = prop.read_bytes()
        stage.rename(work / "unmounted")
        reads = work / "policy-reads"

        def checked():
            before = reads.read_bytes().count(b"\n") if reads.exists() else 0
            subprocess.run([shell, "-c", 'export TEST_DATA=$PWD; bash "$@"', "test",
                            "active/bootstrap/deploy.sh", "cancel", "f" * 64], cwd=work, capture_output=True)
            return reads.read_bytes().count(b"\n") > before

        image, update = work / "modules_update.img", active / "update"
        assert checked(), "intact active module"
        (active / "module.prop").write_bytes(staged_prop)
        update.touch()
        assert not checked(), "mirrored descriptor without an image"
        image.touch()
        assert checked(), "descriptor mirrored by an image-mode manager"
        update.unlink()
        assert not checked(), "no update marker"
        update.touch()
        descriptor.write_bytes(staged_prop + b"other\n")
        assert not checked(), "descriptor differs from the recorded copy"
        descriptor.write_bytes(staged_prop)
        stage.mkdir()
        assert not checked(), "a visible staging directory is checked directly"
        stage.rmdir()
        image.unlink()
        image.symlink_to(work / "elsewhere")
        assert not checked(), "image is a symlink"
        image.unlink()
        image.touch()
        latest = (rt / "latest-install").read_bytes()
        (rt / "latest-install").write_text(staged)
        assert not checked(), "next-install already taken over"
        (rt / "latest-install").write_bytes(latest)
        assert checked(), "restored image staging"
        when = descriptor.stat().st_mtime - 60
        os.utime(image, (when, when))
        assert not checked(), "image older than the recorded copy is stale"
        image.touch()
        assert checked(), "image committed after prepare"
        control = active / "control.sh"
        control.write_bytes(control.read_bytes() + b"# modified\n")
        assert not checked(), "mirrored descriptor does not excuse other files"
        print("PASS image-mode staging keeps active self-check (M20)", flush=True)


def unrebooted_reinstall(path):
    # M10: a first install of a published release is staged and the phone
    # has not rebooted. The manager left only that release's descriptor and
    # update marker in the active directory. A newer package must still stage.
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
        work = Path(tmp)
        stage, active, rt = work / "pending", work / "active", work / "runtime"
        fixture(new, stage, published=True)
        (work / "uuid").write_bytes(os.urandom(32))
        (work / "protection.json").write_bytes(b'{"policy":{"strictDns":true}}')
        active.mkdir()
        with ZipFile(path) as z:
            (active / "module.prop").write_bytes(z.read("module.prop"))
        (active / "update").touch()
        run(work, "pending/bootstrap/deploy.sh", "prepare")
        assert (rt / "latest-install").read_bytes() == (stage / "install-id").read_bytes()
        assert not (rt / "state").exists()
        print("PASS reinstall before reboot over", path.name, flush=True)


def start_lock_wait():
    # M17: a session start waits for short holders of update.lock and then
    # reports busy explicitly. Update operations keep failing fast.
    import time
    probe = b'#!/usr/bin/env bash\necho >> "$1/policy-reads"\ncat "$1/protection.json"\n'
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
        work = Path(tmp)
        stage, active = work / "pending", work / "active"
        fixture(new, stage, published=True, protection=probe)
        (work / "uuid").write_bytes(os.urandom(32))
        (work / "protection.json").write_bytes(b'{"policy":{"strictDns":true}}')
        (work / "config.yaml").write_bytes(b"mode: rule\n")
        run(work, "pending/bootstrap/deploy.sh", "prepare")
        stage.rename(active)
        run(work, "active/bootstrap/deploy.sh", "takeover")
        reads, busy = work / "policy-reads", work / "busy"

        def attempt(*args, release=None):
            before = reads.read_bytes().count(b"\n") if reads.exists() else 0
            busy.touch()
            proc = subprocess.Popen([shell, "-c", 'export TEST_DATA=$PWD; bash "$@"', "test",
                                     "active/bootstrap/deploy.sh", *args],
                                    cwd=work, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            began = time.monotonic()
            if release is not None:
                time.sleep(release)
                busy.unlink()
            try:
                _, err = proc.communicate(timeout=30)
            except subprocess.TimeoutExpired:  # The host cannot run a real session.
                proc.kill()
                _, err = proc.communicate()
            if busy.exists():
                busy.unlink()
            passed = reads.read_bytes().count(b"\n") > before if reads.exists() else False
            return time.monotonic() - began, proc.returncode, err, passed

        elapsed, code, err, passed = attempt("start")
        assert code != 0 and not passed and err.rstrip().endswith(b"MINCLASH_BUSY"), err
        assert b"Update lock unavailable" in err and 7 <= elapsed < 15, elapsed
        elapsed, code, err, passed = attempt("start", release=1)
        assert passed and b"MINCLASH_BUSY" not in err, err
        elapsed, code, err, passed = attempt("cancel", "f" * 64)
        assert code != 0 and not passed and b"MINCLASH_BUSY" not in err and elapsed < 3, (elapsed, err)
        print("PASS session start waits for update.lock, reports busy, update stays fast", flush=True)


def scenario(old, stable, orphan=False):
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
        work = Path(tmp)
        stage, active = work / "pending", work / "active"
        rt = work / "runtime"
        state = rt / "state"
        policy = work / "protection.json"
        policy.write_bytes(b'{"policy":{"strictDns":true}}')
        key = fixture(old, stage, published=orphan)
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
            if not orphan:
                first_policy(work, key)
        if stable:
            state.write_bytes(state.read_bytes().replace(b"phase=prepared", b"phase=confirmed")
                              .replace(b"selected=-", b"selected=" + key.encode())
                              .replace(b"good=-", b"good=" + key.encode())
                              .replace(b"candidate=" + key.encode(), b"candidate=-"))
        saved = state.read_bytes()
        latest = (rt / "latest-install").read_bytes()
        (work / "config.yaml").write_bytes(b"mode: rule\n")
        incoming = fixture(new, stage, published=orphan)
        (work / "uuid").write_bytes(os.urandom(32))
        if orphan:
            active.rename(work / "removed")
            boot = b"3c2f2095-2830-45bc-bc6a-29deed33be21"
            prior = b"6cb5920e-0fd1-4fb6-8dbd-b44f21835970"
            (work / "boot-id").write_bytes(boot + b"\n")
            if not stable:
                (work / "config.yaml").write_bytes(b"invalid\n")
                run(work, "pending/bootstrap/deploy.sh", "prepare", error="V01")
                assert not (stage / "install-id").exists() and not (rt / "next-install").exists()
                (work / "config.yaml").write_bytes(b"mode: rule\n")
            if stable:
                active.mkdir()
                shutil.copy(work / "removed/module.prop", active)
                (active / "update").touch()
                (active / "skip_mount").touch()
                (active / "module.prop").write_bytes((active / "module.prop").read_bytes() + b"modified")
                run(work, "pending/bootstrap/deploy.sh", "prepare", error="A03")
                shutil.copy(work / "removed/module.prop", active)
                for marker, code in ((active / "disable", "A02"), (active / "remove", "A02"),
                                     (work / "daemon.pid", "R01"), (active / "extra", "A03")):
                    marker.touch()
                    run(work, "pending/bootstrap/deploy.sh", "prepare", error=code)
                    marker.unlink()
                manifest = rt / "versions" / key / "runtime.sha256"
                content = manifest.read_bytes()
                manifest.write_bytes(content + b"modified")
                run(work, "pending/bootstrap/deploy.sh", "prepare", error="R02")
                manifest.write_bytes(content)
                assert not (rt / "next-install").exists()
            for name, suffix in (("core.pid", b""), ("daemon.pid", b" rust")):
                pid = work / name
                stale = b"345 678 " + prior + suffix + b"\n"
                for invalid in (stale.replace(prior, boot), stale.replace(prior, b"bad"),
                                stale + b"extra\n", stale.rstrip()):
                    pid.write_bytes(invalid)
                    run(work, "pending/bootstrap/deploy.sh", "prepare", error="R01")
                    assert not (stage / "install-id").exists() and not (rt / "next-install").exists()
                pid.write_bytes(stale)
            (work / "boot-id").write_bytes(b"invalid\n")
            run(work, "pending/bootstrap/deploy.sh", "prepare", error="R01")
            (work / "boot-id").write_bytes(boot + b"\n")
        elif not stable:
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
        if active.exists():
            active.rename(work / "original")
        if orphan:
            assert (work / "core.pid").read_bytes() == b"345 678 " + prior + b"\n"
            assert (work / "daemon.pid").read_bytes() == b"345 678 " + prior + b" rust\n"
            expected = (work / "removed/bootstrap/b.sha256").read_bytes()
            assert (rt / (key + ".sha256")).read_bytes() == expected
            assert (work / "validated").read_text() == (key if stable else "") + incoming
        stage.rename(active)
        run(work, "active/bootstrap/deploy.sh", "takeover")
        assert (rt / "latest-install").read_bytes() == (active / "install-id").read_bytes()
        assert "candidate=" + incoming in state.read_text()
        assert "good=" + (key if stable else "-") + "\n" in state.read_text()
        assert (work / "config.yaml").read_bytes() == b"mode: rule\n"
        if not stable and not orphan:
            for cmd in ("protection-policy", "protection-get"):
                assert run(work, "active/control.sh", cmd) == policy.read_text()
        assert policy.read_bytes() == b'{"policy":{"strictDns":true}}'
        print("PASS", old.name, "confirmed" if stable else "first-use", "orphan" if orphan else "active", flush=True)


def test_bootstrap_upgrade(source):
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
        work = Path(tmp)
        active, stage, rt = work / "active", work / "pending", work / "runtime"
        with ZipFile(source) as z:
            manifest = z.read("bootstrap/files.sha256")
            if pkg.digest(manifest).encode() not in pkg.production_script("paths.sh"):
                print("SKIP local test package is a different build")
                return
            for name in ("bootstrap/files.sha256", "bootstrap/runtime.sha256", "bootstrap/b.sha256",
                         "module.prop", "split-only-test"):
                z.extract(name, active)
            payload = z.read("payload/runtime.zip")
        key = pkg.digest(payload)
        version = rt / "versions" / key
        with ZipFile(io.BytesIO(payload)) as z:
            z.extractall(version)
            for name in z.namelist():
                (version / name).chmod(pkg.mode(name))
        (version / ".owned").write_text(key)
        tx = "a" * 64
        for path in (rt / "latest-install", active / "install-id"):
            path.write_text(tx)
        record = ("format=1\nphase=prepared\nselected=-\ngood=-\nprevious=-\ncandidate=" + key +
                  "\nfailed=-\ntransaction=" + tx + "\nboot=-\nsession=-\ngeneration=-\nintent=stop\nresult=none\n")
        (rt / ("prepare-" + tx)).write_bytes(record.encode())
        snapshot = record.replace("prepared", "stable").replace("selected=-", "selected=" + key).replace(
            "good=-", "good=" + key).replace("candidate=" + key, "candidate=-").encode()
        (rt / "state").write_bytes(snapshot)
        (work / "uuid").write_bytes(os.urandom(32))
        (work / "protection.json").write_bytes(b'{"policy":{"strictDns":true}}')
        incoming = fixture(new, stage, published=True)
        deploy = "pending/bootstrap/deploy.sh"
        run(work, deploy, "prepare", error="A03")
        (work / ".split-lab").write_bytes(b"split-v1")
        (work / ".split-lab").chmod(0o600)
        pinned = active / "bootstrap/files.sha256"
        pinned.write_bytes(manifest + b"modified")
        run(work, deploy, "prepare", error="A03")
        assert not (rt / "next-install").exists()
        pinned.write_bytes(manifest)
        run(work, deploy, "prepare")
        assert (rt / "state").read_bytes() == snapshot
        active.rename(work / "old")
        stage.rename(active)
        run(work, "active/bootstrap/deploy.sh", "takeover")
        state = (rt / "state").read_text()
        assert "candidate=" + incoming in state and "good=" + key in state
        print("PASS verified 1.3.3-test upgrade and rejected modified source", flush=True)


lab = ROOT / "build/split-test/minclash-module.zip"
if lab.exists():
    test_bootstrap_upgrade(lab)
if "--test-upgrade-only" in sys.argv:
    sys.exit(0)
nova_first_install()
staged_mirror()
image_mirror()
start_lock_wait()
PUBLISHED = ("4.6.10", "4.6.9", "4.6.8", "4.6.7", "4.6.6", "4.6.5", "4.6.4",
             "4.6.3", "4.6.2", "4.6.1", "4.6.0")
for release in PUBLISHED:
    path = next((ROOT / "dist" / ("release-" + release)).glob("*rust-split.zip"), None)
    if path:
        unrebooted_reinstall(path)
        scenario(path, release in ("4.6.10", "4.6.9", "4.6.8", "4.6.7",
                                   "4.6.6", "4.6.4", "4.6.3", "4.6.1"), orphan=True)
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
