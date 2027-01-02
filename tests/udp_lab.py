"""python -m tests.udp_lab [--android]. Offline loopback, no device access."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from build_rust_core import BUILD, ndk_clang, prepare_source

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--android", action="store_true", help="Cross-compile the native test only")
options = parser.parse_args()
lab = BUILD / "udp-lab"
lab.mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(dir=lab) as tmp:
    root = prepare_source(Path(tmp).resolve(), offline=True)
    (lab / "Cargo.lock").write_bytes((root / "Cargo.lock").read_bytes())
    proxy = root / "crates/meow-proxy/src"
    direct = (proxy / "direct.rs").read_text(encoding="utf8")
    # meow 0.34: enable on the pinned, extra-candidate and literal sockets;
    # poll_recv on Single async/poll reads and on the multi-candidate poll.
    if direct.count("android_recv::enable(") != 3 or direct.count("android_recv::poll_recv(") != 3:
        raise ValueError("DIRECT pinned/candidate/literal socket or async/poll/multi read path missing")
    recv = (proxy / "android_recv.rs").read_text(encoding="utf8")
    (lab / "android_ingress.rs").write_bytes((root / "crates/meow-common/src/android_ingress.rs").read_bytes())

# Windows has no Linux control-message ABI. Exercise the patched Tokio poll
# loop with a real nonblocking socket and an explicit simulated ingress index.
test = Path(__file__).with_name("udp_pktinfo.rs").read_text(encoding="utf8")
if os.name == "nt" and not options.android:
    recv = """
use std::{io, net::SocketAddr, os::windows::io::AsSocket, task::{Context, Poll}};
use tokio::{io::Interest, net::UdpSocket};

pub(super) fn enable(_: &UdpSocket, _: bool) -> io::Result<()> { Ok(()) }

fn receive(socket: &UdpSocket, buf: &mut [u8]) -> io::Result<Option<(usize, SocketAddr)>> {
    let s = std::net::UdpSocket::from(socket.as_socket().try_clone_to_owned()?);
    let (n, from) = s.recv_from(buf)?;
    let addr = socket2::SockAddr::from(from);
    let index = 1u32;
""" + recv[recv.index("    if !meow_common::android_ingress"):]
    print("Windows: simulated ifindex, production poll loop", flush=True)
(lab / "android_recv.rs").write_text(recv, encoding="utf8")
(lab / "pktinfo.rs").write_text(test, encoding="utf8")
(lab / "Cargo.toml").write_text("""[package]
name="udp-lab"
version="0.1.0"
edition="2024"
[[test]]
name="pktinfo"
path="pktinfo.rs"
[dependencies]
tokio={version="1",features=["net","rt","macros","time"]}
socket2="0.5"
libc="0.2"
""", encoding="utf8")
cmd = ["cargo", "test", "--offline"]
env = os.environ.copy()
if options.android:
    env["CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"] = str(ndk_clang())
    env["CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS"] = "-C link-arg=--target=aarch64-linux-android28"
    cmd += ["--target", "aarch64-linux-android", "--no-run"]
subprocess.run(cmd, cwd=lab, env=env, check=True, timeout=180)
