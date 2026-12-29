import contextlib
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import build


class ModuleBuildCheck(unittest.TestCase):
    def test_selection_provider_and_transfer_exclusions(self):
        import xml.etree.ElementTree as ET
        android = "{http://schemas.android.com/apk/res/android}"
        app = ET.parse(build.ROOT / "app/AndroidManifest.xml").find("application")
        provider = app.find("provider")
        self.assertEqual(provider.get(android + "authorities"), "io.minclash.app.selections")
        self.assertEqual(provider.get(android + "exported"), "false")
        self.assertIsNone(provider.get(android + "process"))
        self.assertTrue(any(s.get(android + "process") == ":notification" for s in app.findall("service")))
        self.assertEqual(app.get(android + "dataExtractionRules"), "@xml/data_extraction_rules")
        rules = ET.parse(build.ROOT / "app/res/xml/data_extraction_rules.xml")
        for kind in ("cloud-backup", "device-transfer"):
            excluded = {e.get("domain") for e in rules.find(kind).findall("exclude") if e.get("path") == "."}
            self.assertTrue({"root", "file", "sharedpref", "database"} <= excluded)

    def test_latest_release_notes_match_module_revision_and_version(self):
        props = dict(line.split("=", 1) for line in
                     (build.ROOT / "module/module.prop").read_text(encoding="utf-8").splitlines()
                     if "=" in line and not line.startswith("#"))
        notes = json.loads((build.ROOT / "app/res/raw/module_release_notes.json").read_text(encoding="utf-8"))
        self.assertEqual(notes[0]["revision"], int(props["revision"]))
        self.assertEqual(notes[0]["version"], props["version"])
        self.assertTrue(all(a["revision"] > b["revision"] for a, b in zip(notes, notes[1:])))

    def setUp(self):
        build_directory = build.ROOT / "build"
        temporary = tempfile.TemporaryDirectory(dir=build_directory if build_directory.is_dir() else None)
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        # A real APK build may hold the workspace lock during test discovery.
        self.enterContext(patch.object(build, "BUILD", self.root))
        self.module = self.root / "MinClash-module.zip"

    def make_module(self, props="id=minclash\nversion=0.1.2\nversionCode=21\nrevision=11\n"):
        with zipfile.ZipFile(self.module, "w") as archive:
            archive.writestr("module.prop", props)
            archive.writestr("control.sh", "#!/system/bin/sh\n")
        return self.module.read_bytes()

    def test_distribution_uses_the_version_of_the_signed_apk(self):
        apk = self.root / "signed.apk"
        apk.write_bytes(b"verified APK")
        generic = self.root / "MinClash.apk"
        named = self.root / "MinClash-1.2.3.apk"
        named.write_bytes(b"stale build")
        badging = "package: name='io.minclash.app' versionCode='100' versionName='1.2.3' compileSdkVersion='36'"
        with patch.object(build, "DIST", self.root), patch.object(build.subprocess, "check_output", return_value=badging):
            build.store_verified_apk(apk, "aapt2")
            self.assertEqual(named.read_bytes(), apk.read_bytes())
            self.assertEqual(generic.read_bytes(), apk.read_bytes())
            apk.write_bytes(b"next build")
            replace = Path.replace
            def locked_current_file(path, destination):
                if destination == generic:
                    raise PermissionError("APK is in use")
                return replace(path, destination)
            with patch.object(Path, "replace", locked_current_file), self.assertRaises(PermissionError):
                build.store_verified_apk(apk, "aapt2")
            self.assertEqual(generic.read_bytes(), b"verified APK")
            self.assertEqual(named.read_bytes(), generic.read_bytes())

    def test_simultaneous_build_cannot_replace_shared_outputs(self):
        with build.build_lock():
            with self.assertRaisesRegex(RuntimeError, "build lock"), build.build_lock():
                self.fail("second builder acquired the same output directory")
            with build.build_lock(self.root / "rust-mihomo"):
                pass
        with build.build_lock():
            pass

    def test_app_only_embeds_verified_bytes_and_archive_metadata(self):
        data = self.make_module()
        digest = hashlib.sha256(data).hexdigest()
        output = self.root / "dist"

        def fake_build_apk(yaml_jar, license_path, module_archive, keystore, release, output):
            self.module.write_bytes(b"changed after verification")
            with zipfile.ZipFile(output / "MinClash.apk", "w") as apk:
                module_archive.add_to(apk)

        with (
            patch.multiple(build, DOWNLOADS=self.root / "downloads", DIST=output),
            patch.object(build, "download"),
            patch.object(build, "build_apk", side_effect=fake_build_apk),
            patch.object(build, "ndk_clang", side_effect=AssertionError("App-only build asked for NDK")),
            patch.object(build, "build_mihomo", side_effect=AssertionError("App-only build rebuilt Mihomo")),
            patch.object(build, "build_module", side_effect=AssertionError("App-only build repackaged module")),
            patch("sys.argv", ["build.py", "--module-zip", str(self.module), "--module-sha256", digest.upper()]),
            contextlib.redirect_stdout(io.StringIO()),
        ):
            build.main()

        self.assertEqual([entry.name for entry in output.iterdir()], ["MinClash.apk"])
        with zipfile.ZipFile(output / "MinClash.apk") as apk:
            self.assertEqual(apk.read("assets/minclash-module.zip"), data)
            self.assertEqual(apk.read("assets/minclash-module.sha256"), (digest + "\n").encode())
            self.assertEqual(apk.read("assets/minclash-module.properties"), b"version=0.1.2\nversionCode=21\nrevision=11\n")

    def test_rejects_incomplete_malformed_or_mismatched_checksum_before_build(self):
        self.make_module()
        output = self.root / "dist"
        for args in (
            ["--module-zip", str(self.module)],
            ["--module-sha256", "0" * 64],
            ["--module-zip", str(self.module), "--module-sha256", "x" * 64],
        ):
            with self.subTest(args=args), patch("sys.argv", ["build.py", *args]), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as error:
                    build.main()
                self.assertEqual(error.exception.code, 2)
        with (
            patch.multiple(build, DOWNLOADS=self.root / "downloads", DIST=output),
            patch.object(build, "download", side_effect=AssertionError("Bad digest led to downloads")),
            patch("sys.argv", ["build.py", "--module-zip", str(self.module), "--module-sha256", "0" * 64]),
            self.assertRaisesRegex(RuntimeError, "SHA-256 mismatch"),
        ):
            build.main()
        self.assertFalse(output.exists())

    def test_legacy_revision_and_invalid_module_metadata(self):
        self.make_module("id=minclash\r\nversion=0.0.1\r\nversionCode=10\r\n")
        self.assertEqual(build.read_module_archive(self.module).properties, "version=0.0.1\nversionCode=10\nrevision=1\n")
        for props in (
            "id=other\nversion=0.1.2\nversionCode=21\nrevision=11\n",
            "id=minclash\nversion=0.1.2\nversionCode=21\n",
            "id=minclash\nversion=0.1.2\nversionCode=21\nrevision=11\nrevision=12\n",
        ):
            with self.subTest(props=props):
                self.make_module(props)
                with self.assertRaises(RuntimeError):
                    build.read_module_archive(self.module)

    def test_default_build_embeds_production_split_and_exports_runtime(self):
        data = self.make_module()
        source = self.root / "mihomo-source.tar.gz"
        source.write_bytes(b"core source")
        output = self.root / "dist"

        def fake_build_apk(yaml_jar, license_path, module_archive, keystore, release, output):
            with zipfile.ZipFile(output / "MinClash.apk", "w") as apk:
                module_archive.add_to(apk)

        with (
            patch.multiple(build, DOWNLOADS=self.root / "downloads", DIST=output),
            patch.object(build, "download"),
            patch.object(build, "build_apk", side_effect=fake_build_apk),
            patch.object(build, "ndk_clang"),
            patch.object(build, "build_mihomo", return_value=(None, None, source)) as core_builder,
            patch.object(build, "build_default_rust", return_value=self.root / "rust") as rust_builder,
            patch.object(build, "build_module", return_value=self.module) as module_builder,
            patch.object(build, "session_dex", return_value=b"dex"),
            patch("split_package.build_production", return_value=(b"outer", b"inner")) as split,
            patch("sys.argv", ["build.py"]),
            contextlib.redirect_stdout(io.StringIO()),
        ):
            build.main()

        core_builder.assert_not_called()
        rust_builder.assert_called_once()
        module_builder.assert_called_once_with(None, None, rust_default=self.root / "rust", standalone=True)
        split.assert_called_once_with(data, b"dex")
        self.assertEqual((output / (self.module.stem + "-split.zip")).read_bytes(), b"outer")
        self.assertEqual((output / (self.module.stem + "-runtime.zip")).read_bytes(), b"inner")
        with zipfile.ZipFile(output / "MinClash.apk") as apk:
            self.assertEqual(apk.read("assets/minclash-module.zip"), b"outer")

    def test_rust_trial_and_rust_only_modules_use_separate_archives(self):
        elf = bytearray(64)
        elf[:6] = b"\x7fELF\x02\x01"
        elf[18:20] = (183).to_bytes(2, "little")
        core = self.root / "mihomo"
        core.write_bytes(elf + b"go")
        license_path = self.root / "LICENSE-mihomo.txt"
        license_path.write_text("Go core license", encoding="utf-8")
        candidate = self.root / "candidate"
        candidate.mkdir()
        (candidate / "meow").write_bytes(elf + b"rust")
        (candidate / "libc++_shared.so").write_bytes(elf)
        (candidate / "LICENSE-meow.txt").write_text("Rust core license", encoding="utf-8")
        helper = self.root / "minclash-protection"
        helper.write_bytes(elf + b"protection")
        with (
            patch.object(build, "build_socket_request", return_value=core),
            patch.object(build, "build_live_profile", return_value=core),
            patch.object(build, "build_protection", return_value=helper),
        ):
            trial = build.build_module(core, license_path, rust_trial=candidate)
            normal = build.build_module(core, license_path, rust_default=candidate)
            with (
                patch("sys.argv", ["build.py", "--rust-only-module", str(candidate)]),
                patch.object(build, "build_mihomo", side_effect=AssertionError("Rust-only build invoked Go")),
                patch.object(build, "assemble", side_effect=AssertionError("Rust-only build invoked APK assembly")),
                contextlib.redirect_stdout(io.StringIO()),
            ):
                build.main()
            def embed(yaml, license_file, archive, keystore, release, output):
                with zipfile.ZipFile(output / "MinClash.apk", "w") as apk:
                    archive.add_to(apk)

            with (
                patch.multiple(build, DIST=self.root / "dist", DOWNLOADS=self.root / "downloads"),
                patch.object(build, "download"),
                patch.object(build, "build_apk", side_effect=embed),
                patch.object(build, "build_mihomo", side_effect=AssertionError("Unexpected Go build")),
                patch("sys.argv", ["build.py", "--rust-only-apk", str(candidate)]),
                contextlib.redirect_stdout(io.StringIO()),
            ):
                build.main()
            output = self.root / "dist/rust-only"
            standalone = output / (normal.stem + "-rust.zip")
            with zipfile.ZipFile(output / "MinClash.apk") as apk:
                self.assertEqual(apk.read("assets/minclash-module.zip"), standalone.read_bytes())
                self.assertIn(b"rustOnly=true", apk.read("assets/minclash-module.properties").splitlines())
            self.assertNotIn("rustOnly", build.read_module_archive(normal).properties)
            self.assertNotIn("rustOnly", build.read_module_archive(trial).properties)
            with zipfile.ZipFile(standalone) as package:
                self.assertTrue({"rust-standalone", "rust-default", "bin/meow", "bin/protection"}
                                .issubset(package.namelist()))
                self.assertTrue({"rust-only-test", "bin/mihomo", "LICENSE-mihomo.txt", "MIHOMO-SOURCE.txt"}
                                .isdisjoint(package.namelist()))
        self.assertEqual(trial.stem, normal.stem + "-rust-trial")
        rust_only = normal.with_stem(normal.stem + "-rust-only")
        with zipfile.ZipFile(rust_only) as isolated:
            self.assertIsNone(isolated.testzip())
            self.assertEqual(isolated.read("bin/meow"), (candidate / "meow").read_bytes())
            self.assertEqual(isolated.read("bin/protection"), helper.read_bytes())
            self.assertEqual((isolated.getinfo("bin/protection").external_attr >> 16) & 0o777, 0o755)
            self.assertTrue({"rust-only-test", "rust-default", "bin/libc++_shared.so", "LICENSE-meow.txt",
                             "bin/socket-request", "bin/live-profile"}.issubset(isolated.namelist()))
            self.assertTrue({"bin/mihomo", "LICENSE-mihomo.txt", "MIHOMO-SOURCE.txt"}.isdisjoint(isolated.namelist()))
        with self.assertRaisesRegex(RuntimeError, "cannot be embedded"):
            build.read_module_archive(rust_only)
        with zipfile.ZipFile(normal) as default, zipfile.ZipFile(trial) as experimental:
            self.assertIn("rust-default", default.namelist())
            self.assertIn("rust-trial.sh", default.namelist())
            self.assertEqual(default.read("bin/protection"), helper.read_bytes())
            self.assertEqual(default.read("bin/meow"), (candidate / "meow").read_bytes())
            self.assertEqual(default.read("bin/mihomo"), core.read_bytes())
            self.assertNotIn("rust-default", experimental.namelist())
            self.assertEqual(experimental.read("bin/mihomo"), core.read_bytes())
            self.assertEqual(experimental.read("bin/meow"), (candidate / "meow").read_bytes())
            self.assertEqual(experimental.read("module.prop"), default.read("module.prop"))
            self.assertEqual((experimental.getinfo("rust-trial.sh").external_attr >> 16) & 0o777, 0o755)


if __name__ == "__main__":
    unittest.main()
