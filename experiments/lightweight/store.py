"""Host-only split-v1 reference store. No Android filesystem or shell access."""
from dataclasses import dataclass, replace
from pathlib import Path
import os
import re
import shutil
import tempfile

from split_package import INNER, LEGACY, manifest, mode, verify_runtime


def valid(value):
    return isinstance(value, str) and re.fullmatch("[0-9a-f]{64}", value) is not None


@dataclass(frozen=True)
class State:
    phase: str = "stable"
    selected: str = "-"
    good: str = "-"
    previous: str = "-"
    candidate: str = "-"
    failed: str = "-"
    transaction: str = "-"
    boot: str = "-"
    session: str = "-"
    generation: str = "-"
    intent: str = "stop"
    result: str = "none"

    def encode(self):
        if self.phase not in ("stable", "prepared", "switching", "verifying", "confirmed", "rollback", "repair"):
            raise ValueError("phase")
        if self.intent not in ("start", "stop") or self.result not in ("none", "ok", "interrupted", "invalid", "offline"):
            raise ValueError("outcome")
        for key, value in vars(self).items():
            if key not in ("phase", "intent", "result") and value != "-" and not valid(value):
                raise ValueError(key)
        trial = self.phase in ("prepared", "switching", "verifying")
        if trial != valid(self.candidate) or trial and (not valid(self.transaction) or self.candidate == self.good):
            raise ValueError("candidate")
        if self.selected != (self.candidate if self.phase == "verifying" else self.good):
            raise ValueError("selection")
        return ("format=1\n" + "".join(f"{k}={v}\n" for k, v in vars(self).items())).encode("ascii")

    @classmethod
    def decode(cls, data):
        if len(data) > 2048:
            raise ValueError("oversized state")
        values = dict(line.split("=", 1) for line in data.decode("ascii").splitlines())
        values.pop("format", None)
        if values.keys() != cls.__dataclass_fields__.keys():
            raise ValueError("schema")
        state = cls(**values)
        if data != state.encode():
            raise ValueError("noncanonical state")
        return state

    def interrupted(self, boot, healthy):
        if self.phase not in ("switching", "verifying"):
            return self
        if (self.phase == "verifying" and self.boot == boot and healthy == self.candidate
                and self.result not in ("invalid", "interrupted")):
            return self
        return replace(self, phase="rollback" if valid(self.good) else "repair", selected=self.good,
                       failed=self.candidate, candidate="-",
                       result="invalid" if self.result == "invalid" else "interrupted")


def sync_dir(path):
    if os.name != "nt":
        fd = os.open(path, os.O_DIRECTORY | os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def atomic(path, data):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
        temp = Path(f.name)
        try:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        except BaseException:
            f.close()
            temp.unlink(missing_ok=True)
            raise
    try:
        temp.replace(path)
        sync_dir(path.parent)
    finally:
        temp.unlink(missing_ok=True)


def plain(path):
    if path.is_symlink() or (hasattr(path, "is_junction") and path.is_junction()):
        raise ValueError("redirected path")
    return path


class Store:
    def __init__(self, root):
        self.root = plain(root)
        self.versions = plain(root / "versions")
        self.staging = plain(root / "staging")
        for path in (root, self.versions, self.staging):
            path.mkdir(mode=0o700, exist_ok=True)

    def read(self):
        path = plain(self.root / "state")
        if not path.exists():
            return State()
        with path.open("rb") as stream:
            return State.decode(stream.read(2049))

    def commit(self, state):
        atomic(self.root / "state", state.encode())

    def version(self, identity):
        if not valid(identity):
            raise ValueError("identity")
        return plain(self.versions / identity)

    def deploy(self, payload, expected):
        files = verify_runtime(payload, expected)
        return self.publish(expected, files)

    def publish(self, expected, files):
        if set(files) not in (INNER, LEGACY | {"legacy-control.sh"}):
            raise ValueError("unexpected version layout")
        target = self.version(expected)
        if not target.exists():
            if shutil.disk_usage(self.staging).free < sum(map(len, files.values())) + 1048576:
                raise OSError("insufficient storage")
            with tempfile.TemporaryDirectory(dir=self.staging) as tmp:
                stage = Path(tmp) / "version"
                stage.mkdir()
                (stage / "bin").mkdir()
                for name, data in files.items():
                    path = stage / name
                    atomic(path, data)
                    path.chmod(mode(name))
                atomic(stage / ".owned", expected.encode("ascii"))
                stage.rename(target)
                sync_dir(self.versions)
        self.check(expected, files)
        atomic(self.root / (expected + ".sha256"), manifest(files))
        return target

    def check(self, identity, files):
        target = self.version(identity)
        plain(target / "bin")
        if plain(target / ".owned").read_bytes() != identity.encode("ascii"):
            raise ValueError("version identity")
        paths = {p.name for p in target.iterdir()} | {"bin/" + p.name for p in (target / "bin").iterdir()}
        if paths != set(files) | {"bin", ".owned"}:
            raise ValueError("unexpected installed file")
        for name, data in files.items():
            path = plain(target / name)
            if (not path.is_file() or path.stat().st_nlink != 1 or path.read_bytes() != data or
                    os.name != "nt" and path.stat().st_mode & 0o777 != mode(name)):
                raise ValueError("installed file or permissions")

    def intact(self, identity):
        try:
            target = self.version(identity)
            plain(target / "bin")
            layout = INNER if (target / "runtime.prop").exists() else LEGACY | {"legacy-control.sh"}
            files = {name: plain(target / name).read_bytes() for name in layout}
            self.check(identity, files)
            return manifest(files) == plain(self.root / (identity + ".sha256")).read_bytes()
        except (OSError, ValueError):
            return False

    def collect(self, live, pending):
        state = self.read()
        keep = {state.selected, state.good, state.previous, state.candidate, state.failed, *live, *pending}
        # Before the first boot there may be no state yet. The manager can still
        # promote a staged install, so both versions must remain available.
        if not (self.root / "state").exists():
            for path in self.root.glob("prepare-*"):
                with plain(path).open("rb") as stream:
                    record = State.decode(stream.read(2049))
                if record.phase != "prepared" or path.name != "prepare-" + record.transaction:
                    raise ValueError("unidentified preparation")
                keep.update((record.good, record.candidate))
        for path in self.versions.iterdir():
            if not valid(path.name) or path.name in keep or not plain(path).is_dir():
                continue
            marker = plain(path / ".owned")
            if marker.is_file() and self.intact(path.name):
                shutil.rmtree(path)
                (self.root / (path.name + ".sha256")).unlink(missing_ok=True)
