// python3 build_rust_core.py --source-only && rustc --edition 2024 --test tests/udp_ingress.rs
// Tests the fork's copy, extracted to build/meow-source.
// Real UDP delivery, simulated TUN write and interface metadata. No privileges,
// external network, or unbounded echo. Each upstream reuses a closed app port.
#[path = "../build/meow-source/crates/meow-common/src/android_ingress.rs"]
mod android_ingress;
use android_ingress::Ingress;
use std::{net::UdpSocket, time::Duration};

const LIMIT: usize = 64;
const DATA: [u8; 1200] = [5; 1200];

fn replay(ip: &str, wildcard: &str, count: usize, guarded: bool) -> (usize, usize) {
    let peer = UdpSocket::bind((ip, 0)).unwrap();
    let injected = UdpSocket::bind((ip, 0)).unwrap();
    let apps: Vec<_> = (0..count).map(|_| UdpSocket::bind((ip, 0)).unwrap()).collect();
    let ports: Vec<_> = apps.iter().map(|s| s.local_addr().unwrap()).collect();
    for app in &apps {
        app.send_to(b"request", peer.local_addr().unwrap()).unwrap();
    }
    drop(apps);
    let sockets: Vec<_> = ports.iter().map(|p| {
        let s = UdpSocket::bind((wildcard, p.port())).unwrap();
        s.set_read_timeout(Some(Duration::from_millis(500))).unwrap();
        s
    }).collect();
    let guard = Ingress::default();
    guard.publish(7);
    peer.send_to(&DATA, ports[0]).unwrap();
    let mut buf = [0; 1500];
    let mut bytes = 0;
    let mut writes = 0;
    for i in 0..LIMIT {
        let (n, from) = sockets[i % count].recv_from(&mut buf).unwrap();
        assert_eq!(&buf[..n], DATA);
        // Only the test uses sender identity to emulate the kernel's ifindex.
        let index = if from == injected.local_addr().unwrap() { 7 } else { 3 };
        if guarded && !guard.external(index) {
            for s in sockets {
                s.set_nonblocking(true).unwrap();
                assert_eq!(s.recv_from(&mut buf).unwrap_err().kind(), std::io::ErrorKind::WouldBlock);
            }
            break;
        }
        bytes += n;
        injected.send_to(&buf[..n], ports[(i + 1) % count]).unwrap();
        writes += 1;
    }
    (writes, bytes)
}

#[test]
fn single_and_cross_flow() {
    for (ip, wildcard) in [("127.0.0.1", "0.0.0.0"), ("::1", "::")] {
        for count in [1, 2] {
            assert_eq!(replay(ip, wildcard, count, false), (LIMIT, LIMIT * DATA.len()));
            assert_eq!(replay(ip, wildcard, count, true), (1, DATA.len()));
        }
    }
}

#[test]
fn repeated_payloads_and_network_changes() {
    let guard = &android_ingress::TUN;
    guard.publish(7);
    assert!(!guard.external(0));
    let receiver = UdpSocket::bind(("127.0.0.1", 0)).unwrap();
    receiver.set_read_timeout(Some(Duration::from_secs(1))).unwrap();
    let sender = UdpSocket::bind(("127.0.0.1", 0)).unwrap();
    let mut total = 0;
    for i in 0..16384 {
        if i == 8192 { guard.publish(9); }
        assert!(!guard.external(if i < 8192 { 7 } else { 9 }));
        sender.send_to(&DATA, receiver.local_addr().unwrap()).unwrap();
        let mut buf = [0; 1500];
        let (n, _) = receiver.recv_from(&mut buf).unwrap();
        assert_eq!(DATA, &buf[..n]);
        assert!(guard.external(if i < 4096 { 3 } else { 4 }));
        total += n;
    }
    assert_eq!(total, 16384 * DATA.len());
}

#[test]
fn simultaneous_reuse_and_rebinding() {
    let mapped: std::net::IpAddr = "::ffff:127.0.0.1".parse().unwrap();
    let ip = mapped.to_canonical().to_string();
    std::thread::scope(|scope| {
        for _ in 0..4 {
            scope.spawn(|| {
                assert_eq!(replay(&ip, "0.0.0.0", 2, true), (1, DATA.len()));
            });
        }
    });

    // Once the upstream closes, its prior receive queue must not follow
    // the port to the next socket (even when the peer stays the same).
    let sender = UdpSocket::bind(("127.0.0.1", 0)).unwrap();
    let old = UdpSocket::bind(("127.0.0.1", 0)).unwrap();
    let addr = old.local_addr().unwrap();
    old.set_read_timeout(Some(Duration::from_secs(1))).unwrap();
    sender.send_to(b"old", addr).unwrap();
    let mut buf = [0; 8];
    old.peek_from(&mut buf).unwrap();
    drop(old);
    let new = UdpSocket::bind(addr).unwrap();
    new.set_read_timeout(Some(Duration::from_secs(1))).unwrap();
    sender.send_to(b"new", addr).unwrap();
    let (n, _) = new.recv_from(&mut buf).unwrap();
    assert_eq!(&buf[..n], b"new");
}
