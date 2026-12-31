"""Host regression for Module.MANAGER_STATUS pending detection (M20).

Extracts the MANAGER_STATUS text block from Module.java, rewrites /data/adb
to a temporary root and checks directory staging, image-mode KernelSU
staging (unmounted modules_update.img) and stale states.
Run with: python tests/manager-status-check.py [exported MANAGER_STATUS.sh]
The optional argument, from SplitClientScripts, must match the extraction.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SHELL = os.environ.get("BASH_EXE", "bash")
OLD_ID, NEW_ID, OTHER = "a" * 64, "b" * 64, "d" * 64
NEW_PROP = "id=minclash\nversion=9.9.9\nversionCode=99\nrevision=99\nlayout=split-v1\nbootstrapApi=1\n"
OLD_PROP = "id=minclash\nversion=1.0.0\nversionCode=1\nrevision=1\nlayout=split-v1\nbootstrapApi=1\n"
LEGACY_PROP = "id=minclash\nversion=1.2.9\nversionCode=50\nrevision=40\n"
PENDING = {"pending=9.9.9", "pending_revision=99"}


def extract():
    source = (ROOT / "app/src/io/minclash/app/Module.java").read_text(encoding="utf-8")
    start = source.index('static final String MANAGER_STATUS = """\n') + len('static final String MANAGER_STATUS = """\n')
    block = source[start:source.index('""";', start)]
    if "\\" in block:
        raise ValueError("MANAGER_STATUS gained escapes; compare with SplitClientScripts output")
    lines = block.split("\n")
    indent = min(len(l) - len(l.lstrip()) for l in lines if l.strip())
    return "\n".join(l[indent:] for l in lines)


def write(path, text=""):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)


def run(script, build, moddir="modules/minclash"):
    with tempfile.TemporaryDirectory() as tmp:
        adb = Path(tmp) / "adb"
        for d in ("modules", "modules_update", "ksu", "minclash/runtime"):
            (adb / d).mkdir(parents=True)
        build(adb, adb / "minclash/runtime", adb / "modules/minclash")
        mod = adb / moddir
        body = script.replace("/data/adb", str(adb))
        env = dict(os.environ, MODDIR=str(mod), ACTIVE_PROP=str(mod / "module.prop"))
        out = subprocess.run([SHELL, "-c", body], env=env, capture_output=True, text=True, timeout=20)
        if out.returncode != 0:
            raise RuntimeError(out.stderr)
        return set(out.stdout.split())


def prepare(rt, tx):
    write(rt / f"prepare-{tx}", f"format=1\nphase=prepared\ntransaction={tx}\ncandidate={OTHER}\n")


def image_fresh(adb, rt, a):
    write(a / "module.prop", NEW_PROP)
    write(a / "update")
    write(rt / "latest-install", NEW_ID)
    prepare(rt, NEW_ID)
    write(adb / "ksu/modules_update.img")  # committed after prepare returns


def image_upgrade(adb, rt, a):
    for name in ("control.sh", "split-production", "bootstrap/files.sha256"):
        write(a / name)
    write(a / "install-id", OLD_ID)
    write(a / "module.prop", NEW_PROP)  # mirrored by the installer
    write(a / "update")
    write(rt / "state", "phase=stable\n")
    write(rt / "latest-install", OLD_ID)
    prepare(rt, OLD_ID)
    write(rt / "next-install", f"{NEW_ID} {OLD_ID} {OTHER}\n")
    prepare(rt, NEW_ID)
    write(adb / "ksu/modules_update.img")


def then(*steps):
    def build(adb, rt, a):
        for step in steps:
            step(adb, rt, a)
    return build


def main():
    script = extract()
    if len(sys.argv) > 1 and Path(sys.argv[1]).read_text().strip() != script.strip():
        sys.exit("FAIL extraction differs from SplitClientScripts export")
    failures = []

    def expect(name, build, want, moddir="modules/minclash"):
        got = run(script, build, moddir)
        ok = all((w in got) if not w.startswith("!") else (w[1:] not in got) for w in want)
        print(("PASS " if ok else "FAIL ") + name + ("" if ok else f" -> {sorted(got)}"))
        if not ok:
            failures.append(name)

    def directory(adb, rt, a):
        p = adb / "modules_update/minclash"
        write(p / "module.prop", NEW_PROP)
        write(p / "install-id", NEW_ID)

    def directory_partial(adb, rt, a):
        write(adb / "modules_update/minclash/module.prop", NEW_PROP)

    def rm(rel):
        return lambda adb, rt, a: (adb / rel).unlink()

    def taken_over(adb, rt, a):
        write(rt / "latest-install", NEW_ID)

    def symlink_image(adb, rt, a):
        (adb / "ksu/modules_update.img").unlink()
        (adb / "ksu/modules_update.img").symlink_to(adb / "elsewhere.img")

    def stale_state(adb, rt, a):
        write(rt / "state", "phase=stable\n")

    def legacy(adb, rt, a):
        write(a / "module.prop", LEGACY_PROP)
        write(a / "update")
        write(adb / "ksu/modules_update.img")

    def stale_image(adb, rt, a):
        # Left by an earlier install, or kept when this commit failed.
        when = (rt / f"prepare-{NEW_ID}").stat().st_mtime - 60
        os.utime(adb / "ksu/modules_update.img", (when, when))

    def bad_record(adb, rt, a):
        write(rt / f"prepare-{NEW_ID}", f"transaction={OTHER}\n")

    expect("directory staging still reported", directory, PENDING | {"!pending_image=1"})
    expect("incomplete directory staging not reported", then(directory_partial, image_fresh), {"!pending=9.9.9"})
    expect("image first install reported with missing bootstrap", image_fresh, PENDING | {"state=missing", "pending_image=1"})
    expect("image upgrade reported", image_upgrade, PENDING | {"!state=missing", "pending_image=1"})
    expect("after takeover not reported", then(image_upgrade, taken_over), {"!pending=9.9.9"})
    expect("no image not reported", then(image_fresh, rm("ksu/modules_update.img")), {"!pending=9.9.9", "state=missing"})
    expect("no update marker not reported", then(image_fresh, rm("modules/minclash/update")), {"!pending=9.9.9"})
    expect("first install already taken over not reported", then(image_fresh, stale_state), {"!pending=9.9.9"})
    expect("missing preparation not reported", then(image_fresh, rm(f"minclash/runtime/prepare-{NEW_ID}")), {"!pending=9.9.9"})
    expect("mismatched preparation not reported", then(image_fresh, bad_record), {"!pending=9.9.9"})
    expect("image older than first-install preparation not reported", then(image_fresh, stale_image), {"!pending=9.9.9"})
    expect("image older than upgrade preparation not reported", then(image_upgrade, stale_image), {"!pending=9.9.9"})
    expect("symlinked image not reported", then(image_fresh, symlink_image), {"!pending=9.9.9"})
    expect("legacy package staged in image reported", legacy, {"pending=1.2.9", "pending_revision=40"})
    expect("standalone directory ignores image", image_fresh, {"!pending=9.9.9", "!pending_image=1"}, moddir="minclash/standalone")
    if failures:
        sys.exit(1)


if __name__ == "__main__":
    main()
