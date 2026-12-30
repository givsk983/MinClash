"""Run with python -m tests.direct_lab using the pinned offline Cargo cache."""
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from build_rust_core import BUILD, COMMIT, DOWNLOADS, extract_source
from meow_patches import apply


def scheduler(path):
    code = path.read_text(encoding="utf8")
    return code[code.index("async fn connect_candidates_before"):code.index("// Race address families,")]


# The scheduler uses a stub for error selection. Tests assert
# connection timing, cancellation and winner, not precedence among errors.
PRELUDE = """#![cfg(test)]
use std::{io, net::SocketAddr, sync::Arc};
async fn connect_tcp(addr: SocketAddr) -> io::Result<()> {
    assert!(addr.is_ipv6());
    assert_eq!(addr.port(), 443);
    let delay = match addr.ip().to_string().as_str() {
        "2400:2::1" => 1100, "2400:3::1" => 3000, _ => 40,
    };
    tokio::time::sleep(tokio::time::Duration::from_millis(delay)).await;
    Ok(())
}
struct MeowError;
impl MeowError {
    fn prefer_errno_io(_: Option<io::Error>, e: io::Error) -> Option<io::Error> { Some(e) }
}
mod udp { pub type UdpPkt = (Vec<u8>, std::net::SocketAddr, std::net::SocketAddr); }
mod vnet {
    pub const HDR_LEN: usize = 0;
    pub fn encode_partial_udp(_: &mut [u8], _: usize) { panic!() }
}
"""

with TemporaryDirectory(dir=BUILD) as tmp:
    root = Path(tmp)
    extract_source(DOWNLOADS / f"meow-{COMMIT}.tar.gz", root, f"meow-rs-{COMMIT}/")
    common = root / "crates/meow-common/src"
    tun = root / "crates/meow-listener/src/tun"
    baseline = scheduler(common / "socket_protect.rs")
    apply(root)
    updated = scheduler(common / "socket_protect.rs").replace('#[cfg(target_os = "android")]', '')
    updated = updated.replace("fn connect_candidates_before", "fn updated")
    overlay = (common / "android_direct.rs").read_text(encoding="utf8")
    # Substitute a fixed supervisor generation and a deterministic socket above.
    overlay = overlay.replace('std::fs::read_to_string(crate::minclash_instance::current().direct_network).unwrap_or_default()', 'wifi()')
    overlay = overlay.replace("tracing::info!", "println!")
    tunnel = (root / "crates/meow-tunnel/src/tunnel.rs").read_text(encoding="utf8")
    method = tunnel.split("pub fn android_early_direct", 1)[1].split("#[cfg", 1)[0]
    policy = Path(__file__).with_name("direct_policy.rs").read_text(encoding="utf8")
    policy = policy.replace("// INSERT_POLICY", "pub fn android_early_direct" + method)
    tests = Path(__file__).with_suffix(".rs").read_text(encoding="utf8")
    udp = (tun / "direct_udp.rs").read_text(encoding="utf8").split("#[cfg(test)]")[0]
    feedback = (tun / "android_feedback.rs").read_text(encoding="utf8")
    # Host has no TUN device. Exercise packet construction and checksum tests.
    packets = feedback[:feedback.index("pub(super) fn report")] + feedback[feedback.index("#[cfg(test)]"):]
    lab = BUILD / "direct-lab"
    (lab / "src").mkdir(parents=True, exist_ok=True)
    (lab / "Cargo.lock").write_bytes((root / "Cargo.lock").read_bytes())
    (lab / "Cargo.toml").write_text("""[package]
name="direct-lab"
version="0.1.0"
edition="2024"
[dependencies]
tokio={version="1",features=["time","rt","macros","test-util","sync"]}
futures="0.3"
""")
    (lab / "src/lib.rs").write_text("\n".join([
        PRELUDE, baseline, updated,
        "mod policy {", policy, "}",
        "mod android_direct {", overlay, tests, "}",
        "#[allow(dead_code)] mod direct_udp {", udp, "}",
        "mod feedback {", packets, "}",
        "mod android_syn {", (tun / "android_syn.rs").read_text(encoding="utf8"), "}",
    ]), encoding="utf8")
    subprocess.run(["cargo", "test", "--offline", "--", "--nocapture"], cwd=lab, check=True)
