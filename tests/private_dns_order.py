"""Verify generated Android ingress before any common DNS cache."""
from build_rust_core import BUILD, COMMIT, DOWNLOADS, extract_source
from meow_patches import apply
from tempfile import TemporaryDirectory
from pathlib import Path
with TemporaryDirectory(dir=BUILD) as tmp:
    root = Path(tmp)
    extract_source(DOWNLOADS / f"meow-{COMMIT}.tar.gz", root, f"meow-rs-{COMMIT}/")
    apply(root)
    tun = root / "crates/meow-listener/src/tun"
    udp = (tun / "udp.rs").read_text(encoding="utf8")
    assert udp.index("checked.flatten()") < udp.index("private_dns::route")
    assert udp.index("private_dns::route") < udp.index("DnsServer::try_answer_local")
    assert (tun / "mod.rs").read_text(encoding="utf8").count("private_dns::serve_tcp") == 2
    print("UDP before local cache, both TCP stacks dispatched")
    main = (root / "crates/meow-app/src/main.rs").read_text(encoding="utf8")
    assert "system_dns::start(tunnel.clone())" in main
    system = (tun / "system_dns.rs").read_text(encoding="utf8")
    assert "let port=49152 | u16::from_be_bytes" in system
    assert (system.index("UdpSocket::bind((ip,port))")
            < system.index("TcpListener::bind((ip,port))")
            < system.index('.arg("--resolver-network").arg(ip.to_string()).arg(dir).arg(port.to_string())'))
    assert "bind((ip,53))" not in system
    query = system.split("async fn query(", 1)[1].split("async fn listen(", 1)[0]
    assert (query.index("private_dns::answer(tunnel,private_dns::selected_node(tunnel)")
            < query.index("!Arc::ptr_eq(&resolver,&tunnel.resolver())")
            < query.index("DnsClient::system_reply"))
    assert "try_answer_local" not in query and "answer_wire" not in query
    assert system.count("query(&tunnel,&packet).await") == 2
    client = (root / "crates/meow-dns/src/client.rs").read_text(encoding="utf8")
    reply = client.split("pub fn system_reply(", 1)[1].split("pub async fn private_wire(", 1)[0]
    assert "record.ttl = 0" in reply
    print("System UDP/TCP use private selection, resolver identity guard and zero TTL")
