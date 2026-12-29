"""Offline host lab. Set OPENSSL and optionally CARGO_TARGET_DIR for incremental builds."""
import os
import ssl
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from tempfile import TemporaryDirectory
from build_rust_core import BUILD, COMMIT, DOWNLOADS, extract_source
from meow_patches import apply


client = Path("crates/meow-dns/src/client.rs")
with TemporaryDirectory(dir=BUILD) as d:
    tmp = Path(d)
    extract_source(DOWNLOADS / f"meow-{COMMIT}.tar.gz", tmp, f"meow-rs-{COMMIT}/")
    apply(tmp)
    code = (tmp / client).read_text(encoding="utf8")
    root = tmp
    original = (root / client).read_bytes()
    # Exercise the actual private_wire code with a test trust root and a loopback-only proxy.
    code = code.replace('#[cfg(target_os = "android")]\n    pub async fn private_wire', '#[cfg(test)]\n    pub async fn private_wire')
    code = code.replace('"/dns-query").with_proxy(proxy);',
        '"/dns-query").with_tls_additional_roots(std::fs::read(std::env::var("ROOT_DER").unwrap()).unwrap()).with_proxy(proxy);')
    start = code.index("    struct CapturingMetaProxy")
    end = code.index("    #[tokio::test]", start)
    proxy = code[start:end].replace("CapturingMetaProxy", "LoopProxy").replace("struct LoopProxy {","struct LoopProxy { port: u16,")
    proxy = proxy[:proxy.index("            Err(")] + """
            assert_eq!(m.dst_ip.unwrap().to_string(),self.expected);
            assert_eq!(m.dst_port,443);
            Ok(Box::new(tokio::net::TcpStream::connect(("127.0.0.1", self.port)).await?))
        }
""" + proxy[proxy.index("        async fn dial_udp"):]
    proxy = proxy.replace("struct LoopProxy {", "struct LoopProxy { expected: &'static str,")
    scope = Path("meow-patches/dns_scope.rs").read_text(encoding="utf8")
    code = code[:start] + proxy + scope + Path("tests/private_dns_lab.rs").read_text(encoding="utf8") + code[start:]
    openssl = os.getenv("OPENSSL", "openssl")
    subprocess.run([openssl,"req","-x509","-newkey","rsa:2048","-nodes","-days","1","-subj","/CN=lab",
        "-addext","subjectAltName=IP:1.1.1.1,IP:1.0.0.1,IP:2606:4700:4700::1111","-keyout","key","-out","cert"],cwd=tmp,check=True,stderr=subprocess.DEVNULL)
    (tmp/"root.der").write_bytes(ssl.PEM_cert_to_DER_cert((tmp/"cert").read_text()))
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(tmp/"cert",tmp/"key")
    counts = [0]*5

    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args): pass
        def do_POST(self):
            q = self.rfile.read(int(self.headers["Content-Length"]))
            i = self.server.index
            counts[i] += 1
            assert self.path == "/dns-query" and q[12:24] == b"\x04same\x04test\0\0" and q[24] in (1,16,28,64,65)
            if i == 1 and counts[i] == 7:
                # Keep A outstanding until the client has validated B.
                (tmp/"held").touch()
                deadline = time.monotonic() + 4
                while not (tmp/"release").exists():
                    if time.monotonic() >= deadline:
                        self.send_error(504)
                        return
                    time.sleep(0.005)
            if i == 3:
                self.send_error(503)
                return
            r = q[:2]+bytes.fromhex("81800001000100000000")+q[12:]+bytes.fromhex("c00c000100010000003c0004c00002")+bytes([10+i])
            if q[24] != 1:
                r = q[:2] + bytes.fromhex("81800001000000000000") + q[12:]
            self.send_response(200)
            self.send_header("Content-Type","application/dns-message")
            self.send_header("Content-Length",str(len(r)))
            self.end_headers()
            self.wfile.write(r)

    env = dict(os.environ,ROOT_DER=str(tmp/"root.der"),LAB_SYNC=str(tmp))
    for i in [0,1,2,3,4]:
        srv = ThreadingHTTPServer(("127.0.0.1",0),Handler)
        srv.index = i
        srv.socket = ctx.wrap_socket(srv.socket,server_side=True)
        threading.Thread(target=srv.serve_forever,daemon=True).start()
        env["STRICT_LAB" if i == 4 else f"LAB{i}"] = str(srv.server_port)
    try:
        (root/client).write_text(code,encoding="utf8")
        subprocess.run(["cargo","test","--offline","--locked","-p","meow-dns","--lib","private_dns_lab","--","--nocapture"],cwd=root,env=env,check=True)
        print("ordinary / A / B / HTTP 503 / strict DoH",counts)
        assert counts == [3,7,3,1,3]
    finally:
        (root/client).write_bytes(original)
