"""Host regression for the App installer receipt (M20).

Runs the real app/res/raw/manager_install.sh with /data/adb rewritten to a
temporary root and a mock manager CLI. Covers directory staging, image-mode
KernelSU staging that is unmounted before the CLI returns, and stale or
mismatched records. Run with: python tests/manager-receipt-check.py
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
SHELL = os.environ.get("BASH_EXE", "bash")
CANDIDATE = "c" * 64
OLD_ID = "a" * 64
NEW_ID = "b" * 64
OTHER = "d" * 64
PROP = b"id=minclash\nname=MinClash Root TUN\nversion=9.9.9\nversionCode=99\nrevision=99\nlayout=split-v1\n"
OLD_PROP = b"id=minclash\nversion=1.0.0\nversionCode=1\nrevision=1\nlayout=split-v1\n"
MANIFEST = b"0" * 64 + b"  module.prop\n"

# The mock manager reads its scenario from the environment and writes only
# under the temporary root. It never runs a real manager.
MOCK = r'''#!/usr/bin/env bash
set -eu
adb=$TEST_ADB
rt=$adb/minclash/runtime
a=$adb/modules/minclash
prepare() {
    printf 'format=1\nphase=prepared\ntransaction=%s\ncandidate=%s\n' "$1" "${2:-$TEST_CANDIDATE}" > "$rt/prepare-$1"
}
mirror() {
    mkdir -p "$a"
    cp "$TEST_PROP" "$a/module.prop"
    : > "$a/update"
    rm -f "$a/disable" "$a/remove"
}
case "$TEST_CASE" in
    image-fresh|image-fail)
        prepare "$TEST_NEW"
        printf %s "$TEST_NEW" > "$rt/latest-install"
        mirror
        : > "$adb/ksu/modules_update.img"
        [ "$TEST_CASE" = image-fresh ] || exit 19 ;;
    image-upgrade)
        prepare "$TEST_NEW"
        printf '%s %s %s\n' "$TEST_NEW" "$(cat "$rt/latest-install")" "$TEST_OTHER" > "$rt/next-install"
        mirror
        : > "$adb/ksu/modules_update.img" ;;
    image-prior-mismatch)
        prepare "$TEST_NEW"
        printf '%s %s %s\n' "$TEST_NEW" "$TEST_OTHER" "$TEST_OTHER" > "$rt/next-install"
        mirror
        : > "$adb/ksu/modules_update.img" ;;
    image-candidate)
        prepare "$TEST_NEW" "$TEST_OTHER"
        printf %s "$TEST_NEW" > "$rt/latest-install"
        mirror
        : > "$adb/ksu/modules_update.img" ;;
    image-no-mirror)
        prepare "$TEST_NEW"
        printf %s "$TEST_NEW" > "$rt/latest-install"
        : > "$adb/ksu/modules_update.img" ;;
    image-disabled)
        prepare "$TEST_NEW"
        printf %s "$TEST_NEW" > "$rt/latest-install"
        mirror
        : > "$a/disable"
        : > "$adb/ksu/modules_update.img" ;;
    image-symlink)
        prepare "$TEST_NEW"
        printf %s "$TEST_NEW" > "$rt/latest-install"
        mirror
        ln -s "$TEST_ROOT/elsewhere.img" "$adb/ksu/modules_update.img" ;;
    image-uncommitted)
        # The image predates this prepare: the manager kept an earlier one.
        prepare "$TEST_NEW"
        printf %s "$TEST_NEW" > "$rt/latest-install"
        mirror ;;
    stale) ;;
    dir)
        p=$adb/modules_update/minclash
        mkdir -p "$p/bootstrap"
        cp "$TEST_PROP" "$p/module.prop"
        cp "$TEST_EXPECTED" "$p/bootstrap/files.sha256"
        : > "$p/split-production"
        printf %s "$TEST_NEW" > "$p/install-id"
        prepare "$TEST_NEW"
        printf %s "$TEST_NEW" > "$rt/latest-install" ;;
    *) exit 64 ;;
esac
'''


def run(case, manager="ksu", setup=None):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        adb = root / "adb"
        rt = adb / "minclash/runtime"
        for path in (rt, adb / "modules", adb / "modules_update", adb / "ksu"):
            path.mkdir(parents=True)
        stage = root / "stage"
        stage.mkdir()
        with ZipFile(stage / "module.zip", "w") as z:
            z.writestr("module.prop", PROP)
            z.writestr("bootstrap/files.sha256", MANIFEST)
        (root / "prop").write_bytes(PROP)
        (root / "expected").write_bytes(MANIFEST)
        mock = root / "mock-manager"
        mock.write_text(MOCK)
        mock.chmod(0o700)
        if setup:
            setup(adb, rt, stage)
        script = (ROOT / "app/res/raw/manager_install.sh").read_text(encoding="utf-8")
        script = script.replace("/data/adb", str(adb))
        (root / "manager_install.sh").write_text(script)
        driver = f'''
set -u
. "{root}/manager_install.sh"
mc_select() {{ manager={manager}; installer="{mock}"; }}
stage="{stage}"
marker=split-production
candidate={CANDIDATE}
mc_install
'''
        env = dict(os.environ, TEST_ADB=str(adb), TEST_ROOT=str(root), TEST_CASE=case,
                   TEST_NEW=NEW_ID, TEST_OTHER=OTHER, TEST_CANDIDATE=CANDIDATE,
                   TEST_PROP=str(root / "prop"), TEST_EXPECTED=str(root / "expected"))
        result = subprocess.run([SHELL, "-c", driver], env=env, capture_output=True, text=True, timeout=30)
        return result.returncode, result.stderr


def upgrade_state(adb, rt, stage):
    active = adb / "modules/minclash"
    (active / "bootstrap").mkdir(parents=True)
    (active / "module.prop").write_bytes(OLD_PROP)
    (active / "split-production").write_bytes(b"")
    (active / "install-id").write_text(OLD_ID)
    (rt / "latest-install").write_text(OLD_ID)
    (rt / f"prepare-{OLD_ID}").write_text(f"transaction={OLD_ID}\ncandidate={CANDIDATE}\n")


def retry_state(adb, rt, stage):
    # A first image attempt staged OLD_ID; the retry must issue a new record.
    upgrade_state(adb, rt, stage)
    (rt / "next-install").write_text(f"{OTHER} {OLD_ID} {OTHER}\n")


def stale_state(adb, rt, stage):
    # Everything from an earlier attempt looks valid except freshness.
    (rt / "latest-install").write_text(NEW_ID)
    (rt / f"prepare-{NEW_ID}").write_text(f"transaction={NEW_ID}\ncandidate={CANDIDATE}\n")
    active = adb / "modules/minclash"
    active.mkdir()
    (active / "module.prop").write_bytes(PROP)
    (active / "update").write_bytes(b"")
    image = adb / "ksu/modules_update.img"
    image.write_bytes(b"")
    old = 1577836800
    for path in (image, rt / f"prepare-{NEW_ID}"):
        os.utime(path, (old, old))


def earlier_image(adb, rt, stage):
    # The ZIP predates the image, so only the preparation order can tell.
    now = stage.joinpath("module.zip").stat().st_mtime
    os.utime(stage / "module.zip", (now - 120, now - 120))
    image = adb / "ksu/modules_update.img"
    image.write_bytes(b"")
    os.utime(image, (now - 60, now - 60))


def main():
    failures = []

    def expect(name, code, err, ok, text=None):
        good = (code == 0) == ok and (text is None or text in err)
        print(("PASS " if good else "FAIL ") + name + ("" if good else f" (exit {code}) {err.strip()[-300:]}"))
        if not good:
            failures.append(name)

    expect("directory staging receipt", *run("dir"), True)
    expect("image-mode first install", *run("image-fresh"), True)
    expect("image-mode upgrade keeps latest-install", *run("image-upgrade", setup=upgrade_state), True)
    expect("image-mode retry issues new next-install", *run("image-upgrade", setup=retry_state), True)
    expect("stale image and record rejected", *run("stale", setup=stale_state), False, "未确认本次安装记录")
    expect("image older than this preparation rejected",
           *run("image-uncommitted", setup=earlier_image), False, "未确认本次安装记录")
    expect("next-install not chained to latest-install rejected",
           *run("image-prior-mismatch", setup=upgrade_state), False, "未确认本次安装记录")
    expect("candidate from another runtime rejected", *run("image-candidate"), False, "未确认本次安装记录")
    expect("descriptor not mirrored rejected", *run("image-no-mirror"), False, "未确认本次安装记录")
    expect("disabled active module rejected", *run("image-disabled"), False, "未确认本次安装记录")
    expect("symlinked image rejected", *run("image-symlink"), False, "未确认本次安装记录")
    expect("image receipt limited to KernelSU", *run("image-fresh", manager="ap"), False, "未确认本次安装记录")
    expect("nonzero exit after image receipt still reported", *run("image-fail"), False, "已核实本次安装记录")
    if failures:
        sys.exit(1)


if __name__ == "__main__":
    main()
