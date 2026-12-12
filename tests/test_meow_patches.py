from pathlib import Path
import tempfile
import unittest

from meow_patches import PatchPlan


class PatchPlanCheck(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.file = self.root / "lib.rs"
        self.file.write_bytes(b"start\nitem\nitem\nend\n")
        self.plan = PatchPlan(self.root)

    def test_late_mismatch_leaves_original_and_overlays_untouched(self):
        self.plan.replace("lib.rs", "start", "first")
        self.plan.add("overlay.rs", self.file)
        for anchor, count in [("removed", 0), ("item", 2)]:
            with self.assertRaisesRegex(RuntimeError, f"lib.rs.*found {count}"):
                self.plan.replace("lib.rs", anchor, "changed")
        self.assertEqual(self.file.read_bytes(), b"start\nitem\nitem\nend\n")
        self.assertFalse((self.root / "overlay.rs").exists())

    def test_staged_edits_are_sequential_and_lf_only(self):
        self.plan.replace("lib.rs", "start", "first")
        self.plan.replace("lib.rs", "first", "second")
        self.plan.write()
        self.assertEqual(self.file.read_bytes(), b"second\nitem\nitem\nend\n")

    def test_overlay_collision_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "lib.rs"):
            self.plan.add("lib.rs", self.file)
        self.plan.add("new.rs", self.file)
        with self.assertRaisesRegex(RuntimeError, "new.rs"):
            self.plan.add("new.rs", self.file)

    def test_sections_reject_reordered_or_ambiguous_boundaries(self):
        self.assertEqual(self.plan.section("lib.rs", "start", "end"), "start\nitem\nitem\n")
        for first, after in [("end", "start"), ("item", "end"), ("start", "missing")]:
            with self.assertRaisesRegex(RuntimeError, "lib.rs"):
                self.plan.section("lib.rs", first, after)
