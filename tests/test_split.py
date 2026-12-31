import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import build
from experiments.lightweight.update import Update
from experiments.lightweight import migration
import split_package as pkg
from dataclasses import replace
from experiments.lightweight.store import State, Store


def fixture():
    elf = b"\x7fELF\x02\x01" + bytes(12) + b"\xb7\0"
    files = {k: elf if k.startswith("bin/") else b"" for k in pkg.LEGACY | pkg.BOOT}
    files["module.prop"] = b"id=minclash\nversion=1.3.2\nversionCode=54\nrevision=44\n"
    files["control.sh"] = b'#!/system/bin/sh\nenabled() { [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ]; }\n'
    old = pkg.pack(files)
    with patch.object(pkg, "SOURCE", pkg.digest(old)):
        outer, payload = pkg.build_split(old)
    return files, outer, payload


class SplitCheck(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.store = Store(self.root / "runtime")
        self.files, self.outer, self.payload = fixture()
        self.key = pkg.digest(self.payload)
        self.inner = pkg.verify_runtime(self.payload, self.key)

    def test_production(self):
        files = dict(self.files)
        files["module.prop"] = pkg.COMPONENT
        outer, payload = pkg.build_production(pkg.pack(files), b"dex\n035")
        boot = pkg.verify_outer(outer, pkg.digest(outer), True)
        runtime = pkg.verify_runtime(payload, pkg.digest(payload), pkg.COMPONENT)
        self.assertIn(b"multi-subscription", runtime["runtime.prop"])
        self.assertIn(b"wifi-handoff", runtime["runtime.prop"])
        self.assertIn(b"split_live=1", boot["control.sh"])
        self.assertIn(b"bootstrap_id=", boot["control.sh"])
        self.assertIn(b"runtime_capabilities=", boot["control.sh"])
        self.assertIn(b"compatible_mix", boot["bootstrap/session.sh"])
        self.assertNotIn("split-only-test", boot)
        for name, data in boot.items():
            if name == "bootstrap/paths.sh":
                self.assertIn(b"check_source_marker()", data)
                self.assertIn(b"88b715047b87ed36878042fd95b880f170c9b408ab1c7cfdfe574de8e427ffce", data)
                self.assertNotIn(b"lab=1", data)
            elif name.endswith(".sh"):
                self.assertNotIn(b".split-lab", data)
                self.assertNotIn(b"split-only-test", data)
        path = self.root / "prod.zip"
        path.write_bytes(outer)
        self.assertIn(pkg.digest(payload), build.read_module_archive(path, pkg.digest(outer)).properties)
        with self.assertRaises(ValueError):
            pkg.verify_outer(outer, pkg.digest(outer))

    def test_removed_bootstrap_manifests(self):
        paths = pkg.production_script("paths.sh")
        files = self.files | {"module.prop": pkg.COMPONENT}
        new, _ = pkg.build_production(pkg.pack(files), b"dex\n035")
        incoming = pkg.verify_outer(new, pkg.digest(new), True)
        # Every published split release, including pre-releases (M10).
        for patch_number in range(11):
            directory = build.ROOT / f"dist/release-4.6.{patch_number}"
            with self.subTest(release=directory.name):
                archive = next(directory.glob("*-rust-split.zip"), None)
                if not archive:
                    self.skipTest("local split release unavailable")
                with ZipFile(archive) as outer:
                    payload = outer.read("payload/runtime.zip")
                    self.assertIn(pkg.digest(outer.read("module.prop")).encode(), incoming["bootstrap/deploy.sh"])
                    for suffix in ("", "40", "42", "43"):
                        name = f"bootstrap/a{suffix}.sha256"
                        self.assertEqual(outer.read(name), incoming[name])
                    with ZipFile(io.BytesIO(payload)) as runtime:
                        metadata = runtime.read("runtime.prop")
                    # The old bootstrap may be gone. Validate every file the
                    # reconstructed manifest will cover, including control.sh.
                    verified = pkg.verify_runtime(payload, pkg.digest(payload), metadata)
                    manifest = verified["runtime.sha256"]
                    checksum = pkg.digest(manifest)
                    self.assertIn(f"{pkg.digest(payload)}) hash={checksum} ;;".encode(), paths)
                    lines = manifest.splitlines(keepends=True) + [f"{checksum}  runtime.sha256\n".encode()]
                    self.assertEqual(b"".join(sorted(lines, key=lambda line: line.split()[1])),
                                     outer.read("bootstrap/b.sha256"))

    def test_release_recovery_files(self):
        baseline = build.ROOT / "dist/release-4.5.9/MinClash-Root-arm64-v1.3.2-rust.zip"
        if not baseline.is_file():
            self.skipTest("local migration baseline unavailable")
        outer, _ = pkg.build_split(baseline.read_bytes())
        files = pkg.verify_outer(outer, pkg.digest(outer))
        runtime = dict(self.files)
        runtime["module.prop"] = pkg.COMPONENT
        production, _ = pkg.build_production(pkg.pack(runtime), b"dex\n035")
        verified = pkg.verify_outer(production, pkg.digest(production), True)
        for suffix, release, version in (("40", 5, "1.2.9"), ("42", 6, "1.3.0"),
                                         ("43", 7, "1.3.1"), ("", 9, "1.3.2")):
            with self.subTest(version=version):
                path = build.ROOT / f"dist/release-4.5.{release}/MinClash-Root-arm64-v{version}-rust.zip"
                if not path.is_file():
                    self.skipTest("historical package unavailable")
                with ZipFile(path) as archive:
                    original = {name: archive.read(name) for name in pkg.LEGACY}
                self.assertEqual(pkg.manifest(original), files[f"bootstrap/recovery{suffix}.sha256"])
                original["legacy-control.sh"] = original["control.sh"]
                original["control.sh"] = files["bootstrap/legacy-control.sh"]
                self.assertEqual(pkg.manifest(original), files[f"bootstrap/a{suffix}.sha256"])
                for key in ("a", "recovery"):
                    name = f"bootstrap/{key}{suffix}.sha256"
                    self.assertEqual(verified[name], files[name])

    def test_historical_recovery(self):
        outer = pkg.verify_outer(self.outer, pkg.digest(self.outer))
        for revision, (prop, core) in pkg.HISTORICAL.items():
            for prefix in ("a", "recovery"):
                def lines(suffix):
                    content = outer[f"bootstrap/{prefix}{suffix}.sha256"]
                    return {path: checksum for checksum, path in
                            (line.split("  ") for line in content.decode().splitlines())}
                expected = lines("") | {"module.prop": prop, "bin/meow": core}
                if revision == 40:
                    expected["hotspot.sh"] = "da1486f0820ddcf328ae705b7dd2ca4fc14bdc6c64fabb33a4eb51c3d70ea82a"
                self.assertEqual(lines(str(revision)), expected)

    def test_export(self):
        outer = pkg.verify_outer(self.outer, pkg.digest(self.outer))
        self.assertEqual(outer["payload/runtime.zip"], self.payload)
        self.assertNotIn("bin/meow", outer)
        self.assertEqual(outer["bootstrap/recovery.sha256"], pkg.manifest(
            {k: self.files[k] for k in pkg.LEGACY}))
        self.assertEqual(outer["bootstrap/b.sha256"], pkg.manifest(self.inner))
        self.assertIn(b"minclash-split.????????", outer["bootstrap/paths.sh"])
        self.assertIn(b".split-lab", outer["bootstrap/paths.sh"])
        self.assertIn(b"run takeover", outer["service.sh"])
        self.assertIn(b"run watch", outer["service.sh"])
        self.assertIn(b"commit verifying", outer["bootstrap/session.sh"])
        outer["bootstrap/b.sha256"] = outer["bootstrap/a.sha256"]
        outer["bootstrap/files.sha256"] = pkg.manifest(outer)
        wrong = pkg.pack(outer)
        with self.assertRaisesRegex(ValueError, "candidate manifest"):
            pkg.verify_outer(wrong, pkg.digest(wrong))
        path = self.root / "module.zip"
        path.write_bytes(self.outer)
        with self.assertRaises(RuntimeError):
            build.read_module_archive(path)
        with self.assertRaises(ValueError):
            pkg.build_split(self.outer)

    def test_reject(self):
        with self.assertRaises(ValueError):
            self.store.deploy(self.payload, "0"*64)
        for change in ({"../config.yaml": b""}, {"disable": b""}, {"control.sh": b"bad"},
                       {".app-managed": b""}, {"bin/meow": b"x86"}, {"runtime.prop": b"abi=x86"}):
            files = self.inner | change
            if "bin/meow" in change or "runtime.prop" in change:
                files.pop("runtime.sha256")
                files["runtime.sha256"] = pkg.manifest(files)
            bad = pkg.pack(files)
            with self.assertRaises(ValueError):
                self.store.deploy(bad, pkg.digest(bad))
        del self.inner["bin/meow"]
        bad = pkg.pack(self.inner)
        with self.assertRaises(ValueError):
            self.store.deploy(bad, pkg.digest(bad))
        for attr in (0o120755, 0o100644):
            buf = io.BytesIO(self.payload)
            with ZipFile(buf, "a") as archive:
                archive.getinfo("bin/meow").external_attr = attr << 16
                archive._didModify = True
            with self.assertRaises(ValueError):
                self.store.deploy(buf.getvalue(), pkg.digest(buf.getvalue()))
        self.assertEqual(list(self.store.versions.iterdir()), [])

    def test_storage(self):
        with patch("shutil.disk_usage") as usage:
            usage.return_value.free = 0
            with self.assertRaises(OSError):
                self.store.deploy(self.payload, self.key)
        with patch.object(Path, "chmod", side_effect=PermissionError):
            with self.assertRaises(PermissionError):
                self.store.deploy(self.payload, self.key)
        self.assertEqual(list(self.store.staging.iterdir()), [])
        target = self.store.deploy(self.payload, self.key)
        self.inner.pop("runtime.sha256")
        self.inner["control.sh"] += b"# another build\n"
        self.inner["runtime.sha256"] = pkg.manifest(self.inner)
        other = pkg.pack(self.inner)
        second = self.store.deploy(other, pkg.digest(other))
        self.assertNotEqual(target, second)
        self.store.collect([self.key], [second.name])
        self.assertTrue(target.exists() and second.exists())
        self.store.commit(State(selected=self.key, good=self.key))
        self.store.collect([], [])
        self.assertFalse(second.exists())
        (target / "control.sh").write_bytes(b"bad")
        with self.assertRaises(ValueError):
            self.store.deploy(self.payload, self.key)

    def test_crash(self):
        old = State(selected=self.key, good=self.key)
        self.store.commit(old)
        trial = replace(old, candidate="a"*64, phase="switching", transaction="b"*64, boot="c"*64)
        with patch.object(Path, "replace", side_effect=OSError):
            with self.assertRaises(OSError):
                self.store.commit(trial)
        self.assertEqual(self.store.read(), old)
        self.store.commit(trial)
        recovered = self.store.read().interrupted("d"*64, "-")
        self.assertEqual(recovered.selected, self.key)
        self.assertEqual(recovered.interrupted("-", "-"), recovered)
        for bad in (b"format=1\n", old.encode()+b"selected=x\n", old.encode().replace(self.key.encode(), b"../x")):
            with self.assertRaises(ValueError):
                State.decode(bad)

class MigrationCheck(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.store = Store(self.root / "runtime")
        self.active = self.root / "modules/minclash"
        self.pending = self.root / "modules_update/minclash"
        self.pending.parent.mkdir()
        self.files, self.outer, self.payload = fixture()
        for name, data in self.files.items():
            path = self.active / name
            path.parent.mkdir(exist_ok=True, parents=True)
            path.write_bytes(data)
        (self.active / "core.pid").write_bytes(b"not a migration file")

    def stage(self, validate=lambda path: True):
        return migration.prepare(self.store, self.active, self.pending, self.outer,
                                 pkg.digest(self.outer), validate)

    def boot(self, hold=lambda path: True):
        return migration.takeover(self.store, self.active, self.outer, pkg.digest(self.outer), hold)

    def activate(self):
        self.active.rename(self.root / "retired")
        self.pending.rename(self.active)

    def test_migrate(self):
        record = self.stage()
        self.assertEqual((self.active / "control.sh").read_bytes(), self.files["control.sh"])
        self.assertFalse((self.store.root / "state").exists())
        self.assertFalse((self.pending / "payload/runtime.zip").exists())
        backup = self.store.version(record.good)
        self.assertFalse((backup / "core.pid").exists())
        self.assertFalse((backup / "uninstall.sh").exists())
        self.assertEqual((backup / "legacy-control.sh").read_bytes(), self.files["control.sh"])
        self.assertNotEqual(record.good, record.candidate)
        with self.assertRaises(ValueError):
            self.stage()
        self.activate()
        with self.assertRaises(ValueError):
            self.boot(lambda path: False)
        self.assertFalse((self.store.root / "state").exists())
        self.assertEqual(record, self.boot())
        trial = replace(record, phase="verifying", selected=record.candidate, boot="c"*64)
        self.store.commit(trial)
        self.assertEqual(self.boot(), trial)
        self.assertEqual(trial.interrupted("d"*64, "-").selected, record.good)

    def test_reject(self):
        with self.assertRaises(ValueError):
            self.stage(lambda path: False)
        for marker in ("disable", "remove", "bin/mihomo", ".app-managed"):
            path = self.active / marker
            path.touch()
            with self.assertRaises(ValueError):
                self.stage()
            path.unlink()
        (self.active / "module.prop").write_bytes(b"version=0.0.2")
        with self.assertRaises(ValueError):
            self.stage()
        self.assertFalse(self.pending.exists())

    def test_cancel_or_replace(self):
        self.stage()
        self.pending.rename(self.root / "cancelled")
        with self.assertRaises(ValueError):
            self.boot()
        self.stage()
        self.activate()
        (self.active / "install-id").write_bytes(b"f"*64)
        with self.assertRaisesRegex(ValueError, "ordinary file"):
            self.boot()
        self.assertFalse((self.store.root / "state").exists())

    def test_latest_boot_preference_and_bad_candidate(self):
        record = self.stage()
        self.activate()
        (self.root / "boot-off").touch()
        self.boot()
        service = Service(None)
        service.wanted = not (self.root / "boot-off").exists()
        runner = Update(self.store, service)
        self.assertEqual(runner.apply(record.transaction, start=True), record)
        self.assertFalse(service.events)
        service.wanted = True
        (self.store.version(record.candidate) / "control.sh").unlink()
        self.assertEqual(runner.apply(record.transaction, start=True).phase, "rollback")
        self.assertEqual(service.active, record.good)
        self.assertEqual(service.events, [record.good])

    def test_damaged_before_takeover(self):
        record = self.stage()
        self.activate()
        (self.store.version(record.candidate) / ".app-managed").touch()
        result = self.boot()
        self.assertEqual((result.phase, result.good, result.failed),
                         ("rollback", record.good, record.candidate))
        self.assertEqual(self.boot(), result)

    def test_collect_before_first_boot(self):
        record = self.stage()
        self.store.collect([], [])
        self.assertTrue(self.store.intact(record.good))
        self.assertTrue(self.store.intact(record.candidate))
        self.activate()
        self.assertEqual(self.boot(), record)

    def test_collect_unknown_files(self):
        record = self.stage()
        self.activate()
        self.boot()
        self.store.commit(State(selected=record.good, good=record.good))
        unknown = self.store.version(record.candidate) / "unknown"
        unknown.write_bytes(b"not ours")
        self.store.collect([], [])
        self.assertTrue(unknown.exists())

    def test_unusable_recovery_copy(self):
        record = self.stage()
        self.activate()
        (self.store.version(record.good) / "control.sh").unlink()
        result = self.boot()
        self.assertEqual((result.phase, result.selected), ("repair", "-"))

    def test_wrong_recovery_identity(self):
        record = self.stage()
        self.activate()
        forged = replace(record, good="a"*64, selected="a"*64)
        (self.store.root / ("prepare-" + record.transaction)).write_bytes(forged.encode())
        with self.assertRaisesRegex(ValueError, "stale preparation"):
            self.boot()

    def test_fresh(self):
        self.active.rename(self.root / "unused")
        record = self.stage()
        self.pending.rename(self.active)
        self.assertEqual(self.boot().good, "-")
        self.assertEqual(replace(record, phase="switching").interrupted("-", "-").phase, "repair")

    def test_published_if_present(self):
        path = build.ROOT / "dist/release-4.5.9/MinClash-Root-arm64-v1.3.2-rust.zip"
        if not path.is_file():
            self.skipTest("local historical ZIP unavailable")
        data = path.read_bytes()
        self.outer, self.payload = pkg.build_split(data)
        for name, blob in pkg.unpack(data, pkg.SOURCE, pkg.LEGACY | pkg.BOOT).items():
            (self.active / name).write_bytes(blob)
        record = self.stage()
        self.activate()
        self.assertEqual(self.boot(), record)
        self.assertEqual((self.store.version(record.good) / "bin/meow").read_bytes(),
                         (self.store.version(record.candidate) / "bin/meow").read_bytes())

class Service:
    def __init__(self, active):
        from threading import Lock
        self.action = Lock()
        self.active = active
        self.boot = "b"*64
        self.generation = "c"*64
        self.session = "1"*64
        self.enabled = self.wanted = self.protected = True
        self.events = []
        self.results = {}

    def compatible(self, key):
        return self.results.get(key) != "reject"

    def hold(self):
        self.events.append("hold")
        return self.protected

    def stop_and_check(self):
        self.events.append("stop")
        self.active = None
        return True

    def start(self, key):
        if self.active or self.action.locked():
            raise AssertionError("duplicate start or nested action lock")
        self.session = pkg.digest(self.session.encode())
        self.events.append(key)
        self.active = key
        return True

    def health(self, key):
        return self.results.get(key, "ok") if self.active == key else "missing"


class UpdateCheck(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.store = Store(self.root / "runtime")
        _, _, original = fixture()
        self.a = pkg.digest(original)
        self.store.deploy(original, self.a)
        self.store.commit(State(selected=self.a, good=self.a))
        files = pkg.verify_runtime(original, self.a)
        files.pop("runtime.sha256")
        files["control.sh"] += b"# test update\n"
        files["runtime.sha256"] = pkg.manifest(files)
        self.payload = pkg.pack(files)
        self.b = pkg.digest(self.payload)
        self.service = Service(self.a)
        self.update = Update(self.store, self.service)
        self.prepared = self.update.prepare(self.payload, self.b)
        self.tx = self.prepared.transaction

    def test_update_and_rollback(self):
        self.assertEqual(self.update.apply(self.tx, defer=True), self.prepared)
        self.assertEqual(self.service.events, [])
        state = self.update.apply(self.tx)
        self.assertEqual((state.good, state.previous), (self.b, self.a))
        self.assertEqual(self.update.apply(self.tx), state)
        self.assertEqual(self.service.events, ["hold", "stop", self.b])
        back = self.update.rollback()
        self.assertEqual(self.update.apply(back.transaction).good, self.a)
        with self.assertRaises(ValueError):
            self.update.apply(self.tx)

    def test_stop(self):
        self.service.active = None
        self.assertEqual(self.update.apply(self.tx), self.prepared)
        self.assertEqual(self.service.events, [])
        self.assertEqual(self.update.apply(self.tx, start=True).good, self.b)

    def test_failure(self):
        self.service.protected = False
        self.assertEqual(self.update.apply(self.tx), self.prepared)
        self.assertEqual(self.service.events, ["hold"])
        self.service.protected = True
        self.service.results[self.b] = "bad-control"
        self.assertEqual(self.update.apply(self.tx).phase, "rollback")
        self.assertEqual(self.service.active, self.a)
        with self.assertRaises(ValueError):
            self.update.prepare(self.payload, self.b)
        retry = self.update.prepare(self.payload, self.b, retry=True)
        self.service.results[self.a] = "bad-routes"
        self.assertEqual(self.update.apply(retry.transaction).phase, "repair")
        self.assertIsNone(self.service.active)

    def test_offline(self):
        self.service.results[self.b] = "offline"
        self.assertEqual(self.update.apply(self.tx).phase, "verifying")
        self.service.results.clear()
        self.assertEqual(self.update.recover().good, self.b)
        self.assertEqual(self.service.events.count("stop"), 1)

    def test_interruptions(self):
        for phase in ("switching", "verifying", "confirmed"):
            with self.subTest(phase=phase):
                self.store.commit(self.prepared)
                self.service.active = self.a
                commit = self.store.commit
                def crash(state):
                    commit(state)
                    if state.phase == phase:
                        raise InterruptedError()
                with patch.object(self.store, "commit", crash):
                    with self.assertRaises(InterruptedError):
                        self.update.apply(self.tx)
                runner = Update(self.store, self.service)
                if phase == "verifying":
                    self.service.active = None
                    self.service.boot = "d"*64
                recovered = runner.recover()
                self.assertEqual(recovered, runner.recover())
                self.assertEqual(self.service.active, self.b if phase == "confirmed" else self.a)

    def test_stop_wins(self):
        self.service.results[self.b] = "offline"
        self.update.apply(self.tx)
        self.service.wanted = False
        self.assertEqual(self.update.recover().phase, "rollback")
        self.assertIsNone(self.service.active)

    def test_concurrent(self):
        from concurrent.futures import ThreadPoolExecutor
        with ThreadPoolExecutor(2) as pool:
            other = Update(Store(self.store.root), self.service)
            first, second = pool.map(lambda runner: runner.apply(self.tx), [self.update, other])
        self.assertEqual(first, second)
        self.assertEqual(self.service.events.count(self.b), 1)

    def test_changed_config(self):
        def change(key):
            self.service.generation = "e"*64
            return True
        self.service.compatible = change
        self.assertEqual(self.update.apply(self.tx), self.prepared)
        self.assertEqual(self.service.events, [])

    def test_damage_before_commit(self):
        (self.store.version(self.b) / "bin/meow").write_bytes(b"broken")
        self.assertEqual(self.update.apply(self.tx).phase, "rollback")
        self.assertEqual(self.service.events, [])

    def test_backup_damaged(self):
        (self.store.version(self.a) / ".app-managed").touch()
        with self.assertRaisesRegex(ValueError, "recovery files"):
            self.update.apply(self.tx)
        self.assertEqual(self.service.events, [])

    def test_cancel_only_prepared(self):
        with self.assertRaises(ValueError):
            self.update.cancel("f"*64)
        stable = self.update.cancel(self.tx)
        self.assertEqual((stable.phase, stable.good, stable.candidate), ("stable", self.a, "-"))
        with self.assertRaises(ValueError):
            self.update.apply(self.tx)
        self.assertFalse(self.service.events)

    def test_replaced_during_preflight(self):
        def replaced(key):
            self.service.session = "e"*64
            return False
        self.service.compatible = replaced
        self.assertEqual(self.update.apply(self.tx), self.prepared)
        self.assertFalse(self.service.events)

    def test_stop_during_health(self):
        def stop(key):
            self.service.wanted = False
            return "ok"
        self.service.health = stop
        self.assertEqual(self.update.apply(self.tx).phase, "rollback")
        self.assertIsNone(self.service.active)

    def test_interrupted_protected_rollback(self):
        self.service.results[self.b] = "offline"
        pending = self.update.apply(self.tx)
        self.service.protected = False
        self.service.results[self.b] = "bad-control"
        with self.assertRaises(RuntimeError):
            self.update.recover()
        self.assertEqual(self.store.read(), replace(pending, result="invalid"))
        self.assertEqual(self.service.active, self.b)
        self.service.protected = True
        self.service.results.clear()
        recovered = self.update.recover()
        self.assertEqual(recovered.phase, "rollback")
        self.assertEqual(self.service.active, self.a)
        self.assertEqual(self.update.recover(), recovered)

    def test_damage_during_health(self):
        def damage(key):
            if key == self.b:
                (self.store.version(key) / "bin/meow").unlink()
            return "ok"
        self.service.health = damage
        self.assertEqual(self.update.apply(self.tx).phase, "rollback")
        self.assertEqual(self.service.active, self.a)

    def test_interrupted_after_start(self):
        start = self.service.start
        def crash(key):
            start(key)
            raise InterruptedError()
        with patch.object(self.service, "start", crash):
            with self.assertRaises(InterruptedError):
                self.update.apply(self.tx)
        self.assertEqual(self.store.read().phase, "switching")
        self.assertEqual(self.update.recover().phase, "rollback")
        self.assertEqual(self.service.active, self.a)

    def test_process_lock_released_on_exit(self):
        import subprocess
        import sys
        # A second interpreter exits without unwinding the lock context.
        script = """
import os, sys
from pathlib import Path
from experiments.lightweight.store import Store
from experiments.lightweight.update import Update
with Update(Store(Path(sys.argv[1])), None).lock():
    print('locked', flush=True)
    sys.stdin.readline()
    os._exit(0)
"""
        with subprocess.Popen([sys.executable, "-c", script, str(self.store.root)], cwd=build.ROOT,
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as child:
            try:
                self.assertEqual(child.stdout.readline().strip(), "locked")
                with (self.store.root / "update.lock").open("a+b") as stream:
                    if sys.platform == "win32":
                        import msvcrt
                        with self.assertRaises(OSError):
                            msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
                    else:
                        import fcntl
                        with self.assertRaises(BlockingIOError):
                            fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
            finally:
                child.communicate(input="exit\n", timeout=10)
        self.assertEqual(child.returncode, 0)
        self.assertEqual(self.update.apply(self.tx).good, self.b)

    def test_detached_worker_and_reopened_client(self):
        import subprocess
        import sys
        # The mock service pauses after publication, before confirmation. The
        # original request stream is closed before validation can complete.
        script = """
import sys
from pathlib import Path
sys.path.insert(0, 'tests')
from test_split import Service, Store, Update
store = Store(Path(sys.argv[1]))
class Paused(Service):
    def health(self, key):
        print('verifying', flush=True)
        assert sys.stdin.read() == ''
        return super().health(key)
service = Paused(store.read().good)
Update(store, service).apply(sys.argv[2])
assert service.events == ['hold', 'stop', store.read().good]
"""
        with subprocess.Popen([sys.executable, "-c", script, str(self.store.root), self.tx],
                              cwd=build.ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                              text=True) as worker:
            try:
                self.assertEqual(worker.stdout.readline().strip(), "verifying")
                observer = Update(Store(self.store.root), None)
                self.assertEqual(observer.query(self.tx).phase, "verifying")
                with self.assertRaises(ValueError):
                    observer.query("-")
            finally:
                worker.communicate(timeout=15)
        self.assertEqual(worker.returncode, 0)
        reopened = Update(Store(self.store.root), None)
        final = reopened.query(self.tx)
        self.assertEqual((final.phase, final.good), ("confirmed", self.b))
        self.assertEqual(reopened.apply(self.tx), final)
