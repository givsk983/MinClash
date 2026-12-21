"""Isolated Android x86_64 build. Never inject the lab root into a production target."""
import os
import subprocess
import ssl
from pathlib import Path
import build_rust_core as core
from build_lab import out

def patch(source):
    core.apply_android_patches_original(source)
    with (source / "Cargo.toml").open("a", encoding="utf8") as manifest:
        manifest.write("\n[profile.release.package.meow-dns]\ndebug-assertions = true\n")
    tun = source/"crates/meow-listener/src/tun"
    client = source/"crates/meow-dns/src/client.rs"
    der = out/"lab.der"
    (client.parent/"lab.der").write_bytes(der.read_bytes())
    def change(path, old, new):
        text = path.read_text(encoding="utf8")
        assert text.count(old) == 1, old
        path.write_text(text.replace(old,new),encoding="utf8")
    change(client,'"/dns-query").with_proxy(proxy);',
           '"/dns-query").with_tls_additional_roots(include_bytes!("lab.der").to_vec()).with_proxy(proxy);')
    change(client,'        reply.to_bytes().ok()','''        let mut reply = reply;
        for record in reply.answers.iter_mut().chain(&mut reply.authorities).chain(&mut reply.additionals) {
            record.ttl = 0;
        }
        reply.to_bytes().ok()''')
    change(tun/"private_dns.rs","pub(super) fn route(tunnel: &Tunnel, uid: Option<u32>)", "pub(super) fn route(tunnel: &Tunnel, dst: SocketAddr, uid: Option<u32>)")
    change(tun/"private_dns.rs","    let uid = uid?;",'''    // Only the isolated emulator routes this synthetic resolver to the test TUN.
    if dst.ip() == std::net::Ipv4Addr::new(192,0,2,53) {
        return Some(selected_node(tunnel));
    }
    let uid = uid?;''')
    change(tun/"private_dns.rs","route(tunnel, super::android_owner","route(tunnel, dst, super::android_owner")
    change(tun/"udp.rs","private_dns::route(&tunnel, uid)","private_dns::route(&tunnel, dst, uid)")

if __name__ == "__main__":
    out.mkdir(parents=True,exist_ok=True)
    if not (out/"lab.der").exists():
        subprocess.run([os.getenv("OPENSSL","openssl"),"req","-x509","-newkey","rsa:2048","-nodes","-days","2",
                        "-subj","/CN=emulator-only","-addext","subjectAltName=IP:1.1.1.1","-keyout","key.pem","-out","cert.pem"],
                       cwd=out,check=True,stderr=subprocess.DEVNULL)
        (out/"lab.der").write_bytes(ssl.PEM_cert_to_DER_cert((out/"cert.pem").read_text()))
    core.apply_android_patches_original = core.apply_android_patches
    core.apply_android_patches = patch
    core.RUST_BUILD = out/"lab-core"
    with core.build_lock(out):
        core.build_rust_core("x86_64-linux-android",offline=True)
