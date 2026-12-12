// Run with rustc --edition 2024 --test tests/socket_table.rs
#[derive(Clone, Copy, PartialEq)]
enum Network { Tcp, Udp }
#[derive(Debug, PartialEq)]
struct Owner { uid: u32 }

#[path = "../meow-patches/socket_table.rs"]
mod socket_table;
use socket_table::{Evidence, scan_table};

const ANY4: &str = "00000000";
const ANY6: &str = "00000000000000000000000000000000";

fn row(local: &str, remote: &str, uid: u32, inode: u64) -> String {
    format!("0: {local}:1234 {remote} 07 0:0 0:0 0 {uid} 0 {inode}\n")
}

fn lookup(network: Network, v6: bool, rows: &[String]) -> std::io::Result<Option<Owner>> {
    let (src, dst) = if v6 {
        ("[::1]:4660", "[::2]:443")
    } else {
        ("127.0.0.1:4660", "127.0.0.2:443")
    };
    let mut evidence = Evidence::default();
    for table in rows {
        scan_table(
            format!(" sl local_address rem_address\n{table}").as_bytes(),
            network,
            src.parse().unwrap(),
            dst.parse().unwrap(),
            &mut evidence,
        )?;
    }
    Ok(evidence.verified())
}

#[test]
fn udp_wildcards_respect_address_family() {
    let v4 = row(ANY4, "00000000:0000", 42, 1);
    let v6 = row(ANY6, &format!("{ANY6}:0000"), 42, 2);
    assert_eq!(lookup(Network::Udp, true, &[v4]).unwrap(), None);
    for family in [false, true] {
        assert_eq!(lookup(Network::Udp, family, std::slice::from_ref(&v6)).unwrap(), Some(Owner { uid: 42 }));
    }
}

#[test]
fn ambiguous_or_dead_sockets_do_not_establish_ownership() {
    let v4 = row(ANY4, "00000000:0000", 43, 1);
    let v6 = row(ANY6, &format!("{ANY6}:0000"), 42, 2);
    assert_eq!(lookup(Network::Udp, true, &[v4, v6]).unwrap(), None);
    assert_eq!(lookup(Network::Udp, false, &[row(ANY4, "00000000:0000", 42, 0)]).unwrap(), None);
}

#[test]
#[cfg(target_endian="little")]
fn mapped_tcp_requires_exact_peer() {
    let local = "0000000000000000FFFF00000100007F";
    for (port, expected) in [("01BB", Some(Owner { uid: 42 })), ("0050", None)] {
        let remote = format!("0000000000000000FFFF00000200007F:{port}");
        assert_eq!(lookup(Network::Tcp, false, &[row(local, &remote, 42, 1)]).unwrap(), expected);
    }
}

#[test]
fn incomplete_second_table_invalidates_first_match() {
    for bad in ["broken\n", "truncated"] {
        assert!(lookup(Network::Udp, false, &[row(ANY4, "00000000:0000", 42, 1), bad.into()]).is_err());
    }
}

#[test]
fn malformed_rows_invalidate_otherwise_valid_owner() {
    let good = row(ANY4, "00000000:0000", 42, 1);
    for bad in [
        good.replace(":1234", ":01234"),
        good.replace(":0000 ", ":+000 "),
        good.replace(" 42 ", " +42 "),
        good.replace(" 1\n", " +1\n"),
        row(ANY6, "00000000:0000", 42, 1),
    ] {
        assert!(lookup(Network::Udp, false, &[good.clone(), bad]).is_err());
    }
}

#[test]
fn header_must_identify_socket_endpoints() {
    for (header, valid) in [
        ("  sl  local_address rem_address   st", true),
        ("  sl  local_address remote_address   st", true),
        ("sl", false),
        ("slot local_address rem_address", false),
        ("sl rem_address local_address", false),
    ] {
        let result = scan_table(
            format!("{header}\n").as_bytes(), Network::Tcp,
            "127.0.0.1:4660".parse().unwrap(), "127.0.0.2:443".parse().unwrap(),
            &mut Evidence::default(),
        );
        assert_eq!(result.is_ok(), valid, "{header}");
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
#[test]
#[ignore = "requires access to /proc/net socket tables in the current network namespace"]
fn live_loopback_socket_owners() -> std::io::Result<()> {
    use std::fs::File;
    use std::net::{TcpListener, TcpStream, UdpSocket};
    use std::os::unix::fs::MetadataExt;

    for local in ["127.0.0.1:0", "[::1]:0"] {
        let listener = TcpListener::bind(local)?;
        let tcp = TcpStream::connect(listener.local_addr()?)?;
        let udp = UdpSocket::bind(local)?;
        let uid = std::fs::metadata("/proc/self")?.uid();
        for (network, table, src, dst) in [
            (Network::Tcp, "tcp", tcp.local_addr()?, tcp.peer_addr()?),
            (Network::Udp, "udp", udp.local_addr()?, listener.local_addr()?),
        ] {
            let mut evidence = Evidence::default();
            for suffix in ["", "6"] {
                let file = File::open(format!("/proc/net/{table}{suffix}"))?;
                scan_table(file, network, src, dst, &mut evidence)?;
            }
            assert_eq!(evidence.verified(), Some(Owner { uid }), "{table} {src}");
        }
    }
    Ok(())
}
