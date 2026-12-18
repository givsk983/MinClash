// Run with the TSV emitted by RustCompatibilityCheck. Include the unmodified release parser.
// cargo rustc --offline -- -Aexplicit_builtin_cfgs_in_flags --cfg 'target_os="android"' --cfg 'feature="encrypted"'
// Dependencies for 1.3.2: thiserror 2.0.21, hickory-proto 0.26.3. Set MINCLASH_UPSTREAM_RS
// to the absolute path of crates/meow-dns/src/upstream.rs, and MINCLASH_MODULE_TRIAL=1 at runtime.
include!(env!("MINCLASH_UPSTREAM_RS"));

fn main() {
    assert_eq!(std::env::var("MINCLASH_MODULE_TRIAL").as_deref(), Ok("1"));
    let path = std::env::args().nth(1).unwrap();
    let cases = std::fs::read_to_string(path).unwrap();
    let mut count = 0;
    for line in cases.lines() {
        let mut fields = line.split('\t');
        let kind = fields.next().unwrap();
        let name = fields.next().unwrap();
        let url = fields.next().unwrap();
        let parsed = NameServerEntry::parse(url);
        if kind == "dual" {
            assert!(parsed.is_err(), "dual fragment must not be accepted as SNI");
            continue;
        }
        let entry = parsed.unwrap();
        let NameServerUrl::Https { addr, port: 443, path, sni, h3: H3Policy::Off } = entry.url
            else { panic!("expected HTTPS over TCP") };
        assert_eq!(path, "/dns-query");
        match kind {
            "proxy" => {
                assert_eq!(entry.proxy.as_deref(), Some(name));
                assert_eq!(sni, "1.1.1.1");
                count += 1;
            }
            "direct" => {
                assert!(entry.proxy.is_none());
                assert_eq!(sni, addr.to_string());
                assert_eq!(sni, name);
            }
            "legacy" => {
                assert!(entry.proxy.is_none());
                assert_eq!(sni, name);
            }
            _ => panic!("unexpected case"),
        }
    }
    assert!(count >= 6);
    assert!(matches!(NameServerEntry::parse("system").unwrap().url,
        NameServerUrl::Udp { addr: HostOrIp::Host(host), port: 53 } if host == "system"));
    println!("PASS: {count} App-generated proxied upstreams, independent bootstrap, legacy SNI, dual rejection and system:53");
}
