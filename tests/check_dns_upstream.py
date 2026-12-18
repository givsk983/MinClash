"""Run RustCompatibilityCheck's generated DNS cases against the released parser offline."""
from pathlib import Path
import argparse
import hashlib
import os
import subprocess
import tarfile
import tempfile


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("cases", type=Path)
    cli.add_argument("source", type=Path)
    args = cli.parse_args()
    if hashlib.sha256(args.source.read_bytes()).hexdigest() != "c32465f8b0bc78a673b7e06d61f4186580365065f468788a7b7787ab5114534c":
        cli.error("Expected the unmodified MinClash 1.3.2 source archive")
    with tempfile.TemporaryDirectory() as tmp:
        project = Path(tmp)
        with tarfile.open(args.source) as archive:
            for path in ("Cargo.lock", "crates/meow-dns/src/upstream.rs"):
                item = archive.extractfile("meow-rs-v0.30.0-minclash-1.3.2-source/" + path)
                (project / Path(path).name).write_bytes(item.read())
        (project / "check.rs").write_bytes(Path(__file__).with_name("dns_upstream_compat.rs").read_bytes())
        (project / "Cargo.toml").write_text("""[package]
name = "dns-compat"
version = "0.1.0"
edition = "2024"
[[bin]]
name = "dns-compat"
path = "check.rs"
[features]
default = ["encrypted", "quic-dns"]
encrypted = []
quic-dns = []
[dependencies]
hickory-proto = "=0.26.3"
thiserror = "=2.0.21"
""", encoding="utf-8")
        env = dict(os.environ, MINCLASH_UPSTREAM_RS=str(project / "upstream.rs"), MINCLASH_MODULE_TRIAL="1")
        # Enable the Android-only #DIRECT branch just for the harness, leaving dependencies native.
        subprocess.run(["cargo", "rustc", "--offline", "--quiet", "--",
                        "-Aexplicit_builtin_cfgs_in_flags", "--cfg", 'target_os="android"'],
                       cwd=project, env=env, check=True)
        target = project / env.get("CARGO_TARGET_DIR", "target")
        exe = "dns-compat.exe" if os.name == "nt" else "dns-compat"
        subprocess.run([target / "debug" / exe, args.cases.resolve()], env=env, check=True)


if __name__ == "__main__":
    main()
