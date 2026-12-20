"""Simulate the manager boundary in a temporary filesystem, never on a device."""
from pathlib import Path
from dataclasses import replace
import secrets
import tempfile

from split_package import LEGACY, digest, manifest, mode, verify_outer
from .store import State, atomic, plain, valid


def read_regular(path):
    if not plain(path).is_file() or path.stat().st_nlink != 1:
        raise ValueError("not an ordinary file")
    return path.read_bytes()


def recover_legacy(store, active, outer):
    plain(active)
    plain(active / "bin")
    if any((active / name).exists() for name in
           ("disable", "remove", "bin/mihomo", ".app-managed", "rust-only-test", "split-only-test")):
        raise ValueError("unsupported or inactive module")
    files = {k: read_regular(active / k) for k in LEGACY}
    if manifest(files) != outer["bootstrap/recovery.sha256"]:
        raise ValueError("modified legacy files")
    # Preserve the verified old entry alongside its adapter, never copy session files.
    files["legacy-control.sh"] = files["control.sh"]
    files["control.sh"] = outer["bootstrap/legacy-control.sh"]
    if manifest(files) != outer["bootstrap/a.sha256"]:
        raise ValueError("recovery manifest")
    key = digest(manifest(files))
    store.publish(key, files)
    return key


def prepare(store, active, pending, archive, expected, validate):
    outer = verify_outer(archive, expected)
    if plain(pending).exists() or (store.root.parent / "standalone").exists():
        raise ValueError("existing installation conflict")
    if (store.root / "state").exists():
        raise ValueError("use runtime update")
    a = recover_legacy(store, active, outer) if plain(active).exists() else "-"
    payload = outer.pop("payload/runtime.zip")
    b = digest(payload)
    store.deploy(payload, b)
    for key in (a, b):
        if valid(key) and not validate(store.version(key)):
            raise ValueError("preflight rejected")
    tx = secrets.token_hex(32)
    record = State(phase="prepared", selected=a, good=a, candidate=b, transaction=tx)
    atomic(store.root / ("prepare-" + tx), record.encode())
    with tempfile.TemporaryDirectory(dir=pending.parent) as tmp:
        stage = Path(tmp) / "minclash"
        (stage / "bootstrap").mkdir(parents=True)
        for name, data in outer.items():
            atomic(stage / name, data)
            (stage / name).chmod(mode(name))
        atomic(stage / "install-id", tx.encode())
        stage.rename(pending)
    if read_regular(pending / "install-id") != tx.encode():
        raise ValueError("unconfirmed staging")
    return record


def takeover(store, active, archive, expected, hold):
    plain(active)
    plain(active / "bootstrap")
    if any(plain(active / name).exists() for name in ("disable", "remove")):
        raise ValueError("manager disabled")
    if not hold(active / "bootstrap/protection"):
        raise ValueError("early protection unavailable")
    tx = read_regular(active / "install-id").decode("ascii")
    if not valid(tx):
        raise ValueError("invalid installation")
    outer = verify_outer(archive, expected)
    for name in outer.keys() - {"payload/runtime.zip"}:
        if read_regular(active / name) != outer[name]:
            raise ValueError("manager identity mismatch")
    record = State.decode(read_regular(store.root / ("prepare-" + tx)))
    candidate = digest(outer["payload/runtime.zip"])
    good = digest(outer["bootstrap/a.sha256"]) if record.good != "-" else "-"
    if record != State(phase="prepared", selected=good, good=good, candidate=candidate, transaction=tx):
        raise ValueError("stale preparation")
    if (store.root / "state").exists():
        return store.read()
    def intact(key, label):
        return (store.intact(key) and read_regular(store.root / (key + ".sha256"))
                == outer["bootstrap/" + label + ".sha256"])
    if valid(good) and not intact(good, "a"):
        record = replace(record, phase="repair", good="-", selected="-", candidate="-",
                         failed=candidate, result="invalid")
    elif not intact(candidate, "b"):
        record = replace(record, phase="rollback" if valid(good) else "repair",
                         candidate="-", failed=candidate, result="invalid")
    store.commit(record)
    return record
