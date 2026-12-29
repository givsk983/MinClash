"""Offline split-v1 package builder. Production and isolated Lab packages."""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import stat
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED, ZIP_STORED

SOURCE = "9ebe6e188d81cc77d26321fc07482bf987e01788f67569f88e8e6e62da9b74e9"
LIMIT = 64 * 1024 * 1024
ROOT = Path(__file__).parent / "experiments/lightweight"
LEGACY = set("""module.prop control.sh hotspot.sh keepalive.sh protection.sh root-env.sh runtime.sh
webrtc.sh rust-trial.sh rust-standalone rust-default LICENSE-meow.txt bin/socket-request
bin/live-profile bin/protection bin/meow bin/libc++_shared.so""".split())
BOOT = set("customize.sh post-fs-data.sh service.sh skip_mount uninstall.sh".split())
INNER = LEGACY | {"runtime.prop", "runtime.sha256"}
OUTER = BOOT | set("""module.prop control.sh bootstrap/protection bootstrap/recovery.sha256
bootstrap/runtime.sha256 payload/runtime.zip split-only-test bootstrap/files.sha256
bootstrap/legacy-control.sh bootstrap/deploy.sh bootstrap/state.sh bootstrap/offline.sh bootstrap/task.sh
bootstrap/a40.sha256 bootstrap/recovery40.sha256 bootstrap/a42.sha256 bootstrap/a43.sha256 bootstrap/recovery42.sha256 bootstrap/recovery43.sha256
bootstrap/paths.sh bootstrap/session.sh bootstrap/session.dex bootstrap/a.sha256 bootstrap/b.sha256""".split())
RUNTIME = (b"id=minclash\nversion=1.3.2\nversionCode=54\nrevision=44\n"
           b"bootstrapApi=1\nabi=arm64-v8a\ncapabilities=rust,tun,protection,strict-dns\n")
MODULE = (b"id=minclash\nname=MinClash split (isolated test)\nversion=1.3.3-test\n"
          b"versionCode=55\nrevision=45\nlayout=split-v1\nbootstrapApi=1\nauthor=MinClash\n"
          b"description=Isolated migration test only.\n")


def digest(data):
    return sha256(data).hexdigest()


def mode(name):
    executable = (name.endswith(".sh") or name == "bootstrap/protection" or
                  name.startswith("bin/") and not name.endswith(".so"))
    return 0o755 if executable else 0o644


def manifest(files):
    return "".join(f"{digest(files[k])}  {k}\n" for k in sorted(files)).encode("ascii")


def pack(files):
    output = BytesIO()
    with ZipFile(output, "w") as archive:
        for name, data in sorted(files.items()):
            item = ZipInfo(name)
            item.create_system = 3
            item.external_attr = (stat.S_IFREG | mode(name)) << 16
            item.compress_type = ZIP_STORED if name.endswith(".zip") else ZIP_DEFLATED
            archive.writestr(item, data)
    return output.getvalue()


def unpack(data, expected, allowed):
    if len(data) > LIMIT or digest(data) != expected:
        raise ValueError("archive size or digest")
    with ZipFile(BytesIO(data)) as archive:
        entries = archive.infolist()
        if len(entries) != len(allowed) or set(archive.namelist()) != allowed:
            raise ValueError("unexpected, duplicate or missing file")
        if sum(i.file_size for i in entries) > LIMIT:
            raise ValueError("expanded size")
        for i in entries:
            if (i.orig_filename != i.filename or i.flag_bits & 1 or
                    i.external_attr >> 16 != stat.S_IFREG | mode(i.filename)):
                raise ValueError("invalid path, link or mode")
        return {i.filename: archive.read(i) for i in entries}


def verify_runtime(data, expected, metadata=RUNTIME):
    files = unpack(data, expected, INNER)
    hashes = files.pop("runtime.sha256")
    if (manifest(files) != hashes or files["runtime.prop"] != metadata or
            files["rust-default"] or files["rust-standalone"]):
        raise ValueError("runtime manifest or metadata")
    for name in LEGACY:
        if name.startswith("bin/"):
            binary = files[name]
            if binary[:6] != b"\x7fELF\x02\x01" or binary[18:20] != b"\xb7\0":
                raise ValueError("expected ARM64 ELF")
    files["runtime.sha256"] = hashes
    return files


def verify_outer(data, expected, production=False):
    allowed = OUTER - {"split-only-test"} | {"split-production"} if production else OUTER
    files = unpack(data, expected, allowed)
    hashes = files.pop("bootstrap/files.sha256")
    if hashes != manifest(files) or files["module.prop"] != (FORMAL if production else MODULE) or files["split-production" if production else "split-only-test"]:
        raise ValueError("bootstrap manifest or metadata")
    payload = files["payload/runtime.zip"]
    if files["bootstrap/runtime.sha256"] != manifest({"payload/runtime.zip": payload}):
        raise ValueError("payload identity")
    runtime = verify_runtime(payload, digest(payload), COMPONENT if production else RUNTIME)
    if files["bootstrap/b.sha256"] != manifest(runtime):
        raise ValueError("candidate manifest")
    if files["bootstrap/protection"] != runtime["bin/protection"]:
        raise ValueError("bootstrap protection mismatch")
    return files


def adapt_control(control):
    # 1.3.2 starts its supervisor via $MODDIR/control.sh. Pin both invocations.
    old = b'enabled() { [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ]; }'
    if control.count(old) != 1:
        raise ValueError("unsupported legacy entry")
    return control.replace(old, b'''MANAGER=$MODDIR
case "$MODDIR" in
    /data/adb/minclash/runtime/versions/*) MANAGER=/data/adb/modules/minclash ;;
esac
enabled() { [ -d "$MANAGER" ] && [ ! -e "$MANAGER/disable" ] && [ ! -e "$MANAGER/remove" ]; }''')


# Release 4.5.6 and 4.5.7 differ from 4.5.9 only in module.prop and bin/meow.
HISTORICAL = {
    40: ("18e5120479d2c0246e14d5bf2fa5b09a74fd833fa215f505d849dbc9cb90193f",
         "850ee10dcc759079c82cba9e804b1a092f9c705ec676956879b5595773cd69fa"),
    42: ("6f47a9998d48fcfb02a06685e8ec43e6de1cce17f207fc60505e0386e0ad4bbf",
         "850ee10dcc759079c82cba9e804b1a092f9c705ec676956879b5595773cd69fa"),
    43: ("a4f0f437d90dd387e8a24eca68abee0b86634f389bbd51fd84947caaff2709ee",
         "b300821970325a34abef2bc48324b0d2c0981de629ee9b92516793d86722a3c9"),
}


def historical_manifest(files, revision):
    hashes = dict(zip(("module.prop", "bin/meow"), HISTORICAL[revision]))
    # Release 4.5.5 also predates the hotspot fix.
    if revision == 40:
        hashes["hotspot.sh"] = "da1486f0820ddcf328ae705b7dd2ca4fc14bdc6c64fabb33a4eb51c3d70ea82a"
    return "".join(f"{hashes.get(k) or digest(files[k])}  {k}\n" for k in sorted(files)).encode()


def build_split(source, session_dex=b""):
    old = unpack(source, SOURCE, LEGACY | BOOT)
    runtime = {k: old[k] for k in LEGACY}
    recovery = manifest(runtime)
    runtime["control.sh"] = adapt_control(old["control.sh"])
    runtime["runtime.prop"] = RUNTIME
    runtime["runtime.sha256"] = manifest(runtime)
    payload = pack(runtime)
    outer = {k: old[k] for k in BOOT}
    # File-only fixtures never launch a session or the manager installer.
    outer["bootstrap/session.dex"] = session_dex
    outer["bootstrap/legacy-control.sh"] = b"# Verified 1.3.2 recovery entry\n" + runtime["control.sh"]
    backup = {k: old[k] for k in LEGACY}
    backup["legacy-control.sh"] = old["control.sh"]
    backup["control.sh"] = outer["bootstrap/legacy-control.sh"]
    outer["bootstrap/a.sha256"] = manifest(backup)
    for rev in HISTORICAL:
        outer[f"bootstrap/a{rev}.sha256"] = historical_manifest(backup, rev)
        outer[f"bootstrap/recovery{rev}.sha256"] = historical_manifest({k: old[k] for k in LEGACY}, rev)
    outer["bootstrap/b.sha256"] = manifest(runtime)
    for name in ("deploy.sh", "state.sh", "offline.sh", "task.sh", "paths.sh", "session.sh"):
        outer["bootstrap/" + name] = (ROOT / name).read_bytes().replace(b"\r\n", b"\n")
    outer.update({"module.prop": MODULE, "split-only-test": b"", "payload/runtime.zip": payload,
                  "bootstrap/runtime.sha256": manifest({"payload/runtime.zip": payload}),
                  "bootstrap/recovery.sha256": recovery, "bootstrap/protection": old["bin/protection"]})
    for name in ("customize.sh", "control.sh", "service.sh", "uninstall.sh"):
        outer[name] = (ROOT / name).read_bytes().replace(b"\r\n", b"\n")
    outer["bootstrap/files.sha256"] = manifest(outer)
    data = pack(outer)
    verify_outer(data, digest(data))
    return data, payload

FORMAL = (b"id=minclash\nname=MinClash Root TUN\nversion=1.3.11\nversionCode=63\nrevision=53\n"
          b"layout=split-v1\nbootstrapApi=1\nauthor=MinClash\ndescription=Rust runtime with independent updates and rollback.\n")
COMPONENT = (b"id=minclash\nversion=1.3.11\nversionCode=63\nrevision=53\nbootstrapApi=1\n"
             b"abi=arm64-v8a\ncapabilities=rust,tun,protection,strict-dns,multi-subscription,wifi-handoff,private-system-dns,game-compat\n")


def production_script(name):
    text = (ROOT / name).read_text(encoding="utf8")
    if name == "paths.sh":
        return (ROOT / "production-paths.sh").read_bytes().replace(b"\r\n", b"\n")
    if name == "session.sh":
        text = text.replace("validate_profile() {", """validate_profile() {
    compatible_mix "$1" || return 1""")
    if name == "offline.sh":
        text = text.replace('            candidate=$previous', '            compatible_mix "$previous" || exit 1\n            candidate=$previous')
    if name == "control.sh":
        text = text.replace("echo split_lab=1", """echo split_live=1
            echo "bootstrap_id=$(sha256sum "$boot/bootstrap/files.sha256" | cut -d ' ' -f1)" """)
        text = text.replace('echo "runtime_revision=$revision"', """echo "runtime_revision=$revision"
        if [ -f "$runtime/runtime.prop" ]; then
            sed -n 's/^capabilities=/runtime_capabilities=/p' "$runtime/runtime.prop"
        fi""")
    if name == "customize.sh":
        text = text.replace("    cd /data/adb/minclash", """    umask 077
    [ ! -L /data/adb/minclash ] || exit 1
    mkdir -p /data/adb/minclash || exit 1
    chmod 700 /data/adb/minclash || exit 1
    cd /data/adb/minclash""").replace("isolated ", "")
    text = text.replace(' && [ -f "$data/.split-lab" ]', '').replace('split_lab=1', 'split_live=1')
    text = text.replace("split-only-test", "split-production").replace("$lab", "$live")
    return text.encode()


def build_production(source, session_dex):
    files = unpack(source, digest(source), LEGACY | BOOT)
    if not session_dex.startswith(b"dex\n") or not all(line in files["module.prop"].splitlines()
            for line in COMPONENT.splitlines()[:4]):
        raise ValueError("invalid runtime version or session verifier")
    runtime = {k: files[k] for k in LEGACY}
    runtime["control.sh"] = adapt_control(runtime["control.sh"])
    runtime["runtime.prop"] = COMPONENT
    runtime["runtime.sha256"] = manifest(runtime)
    payload = pack(runtime)
    outer = {k: files[k] for k in BOOT}
    for name in OUTER:
        if name.endswith(".sh") and name not in ("post-fs-data.sh", "bootstrap/legacy-control.sh"):
            outer[name] = production_script(Path(name).name)
    legacy = (ROOT / "legacy/control.sh").read_bytes().replace(b"\r\n", b"\n")
    recovery = {name: h for h, name in (line.split() for line in
                (ROOT / "legacy/recovery.sha256").read_text().splitlines())}
    if set(recovery) != LEGACY:
        raise ValueError("legacy recovery manifest incomplete")
    for rev in [44, *HISTORICAL]:
        hashes = recovery.copy()
        suffix = "" if rev == 44 else str(rev)
        if suffix:
            hashes["module.prop"], hashes["bin/meow"] = HISTORICAL[rev]
        if rev == 40:
            hashes["hotspot.sh"] = "da1486f0820ddcf328ae705b7dd2ca4fc14bdc6c64fabb33a4eb51c3d70ea82a"
        for key in ("recovery", "a"):
            outer[f"bootstrap/{key}{suffix}.sha256"] = "".join(
                f"{hashes[k]}  {k}\n" for k in sorted(hashes)).encode()
            hashes["legacy-control.sh"] = hashes["control.sh"]
            hashes["control.sh"] = digest(legacy)
    outer.update({"module.prop": FORMAL, "split-production": b"", "bootstrap/session.dex": session_dex,
                  "bootstrap/legacy-control.sh": legacy, "bootstrap/b.sha256": manifest(runtime),
                  "payload/runtime.zip": payload, "bootstrap/protection": files["bin/protection"],
                  "bootstrap/runtime.sha256": manifest({"payload/runtime.zip": payload})})
    outer["bootstrap/files.sha256"] = manifest(outer)
    data = pack(outer)
    verify_outer(data, digest(data), True)
    return data, payload
