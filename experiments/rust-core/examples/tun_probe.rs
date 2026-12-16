//! The peer echoes a nonce plus the source address it saw, identifying the real uplink.
use std::io::{self, Read, Write};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::process::Command;
use std::thread;
use std::time::{Duration, Instant};

const ORIGINS: [&str; 2] = ["192.0.2.77:43891", "[2001:db8:ffff::77]:43891"];
const TURN_PORTS: [u16; 2] = [3478, 5349];
const ATTEMPT: Duration = Duration::from_millis(300);
const WINDOW: Duration = Duration::from_secs(4);

fn reply(nonce: [u8; 8], source: IpAddr) -> [u8; 9] {
    let mut frame = [0; 9];
    frame[..8].copy_from_slice(&nonce);
    frame[8] = match source.to_string().as_str() {
        "198.18.1.1" | "fd73:1::1" => b'A',
        "198.18.2.1" | "fd73:2::1" => b'B',
        _ => b'?',
    };
    frame
}

fn serve() -> io::Result<()> {
    let endpoints = ORIGINS.into_iter().flat_map(|origin| {
        let origin: SocketAddr = origin.parse().unwrap();
        [origin.port(), TURN_PORTS[0], TURN_PORTS[1]]
            .map(|port| SocketAddr::new(origin.ip(), port))
    });
    for origin in endpoints {
        let tcp = TcpListener::bind(origin)?;
        let udp = UdpSocket::bind(origin)?;
        thread::spawn(move || -> io::Result<()> {
            loop {
                let (mut stream, source) = tcp.accept()?;
                thread::spawn(move || {
                    let mut nonce = [0; 8];
                    while stream.read_exact(&mut nonce).is_ok() {
                        if stream.write_all(&reply(nonce, source.ip())).is_err() {
                            break;
                        }
                    }
                });
            }
        });
        thread::spawn(move || -> io::Result<()> {
            let mut packet = [0; 64];
            loop {
                let (n, source) = udp.recv_from(&mut packet)?;
                if &packet[..n] == b"source-port" {
                    udp.send_to(&source.port().to_be_bytes(), source)?;
                } else if n == 8 {
                    let nonce = packet[..8].try_into().unwrap();
                    udp.send_to(&reply(nonce, source.ip()), source)?;
                } else {
                    udp.send_to(&packet[..n], source)?;
                }
            }
        });
    }
    println!("peer ready");
    loop { thread::park() }
}

fn tcp_connect(origin: SocketAddr) -> io::Result<TcpStream> {
    let stream = TcpStream::connect_timeout(&origin, ATTEMPT)?;
    stream.set_read_timeout(Some(ATTEMPT))?;
    stream.set_write_timeout(Some(ATTEMPT))?;
    Ok(stream)
}

fn tcp_exchange(stream: &mut TcpStream, nonce: [u8; 8]) -> io::Result<[u8; 9]> {
    stream.write_all(&nonce)?;
    let mut frame = [0; 9];
    stream.read_exact(&mut frame)?;
    Ok(frame)
}

fn exchange(origin: SocketAddr, protocol: &str, nonce: [u8; 8]) -> io::Result<[u8; 9]> {
    if protocol == "TCP" {
        return tcp_exchange(&mut tcp_connect(origin)?, nonce);
    }
    let local = if origin.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" };
    let client = UdpSocket::bind(local)?;
    client.set_read_timeout(Some(ATTEMPT))?;
    client.connect(origin)?;
    client.send(&nonce)?;
    let mut packet = [0; 10];
    if client.recv(&mut packet)? != 9 {
        return Err(io::Error::other("wrong UDP reply length"));
    }
    Ok(packet[..9].try_into().unwrap())
}

fn first_reply(start: Instant, origin: SocketAddr, protocol: &str, expected: u8) -> bool {
    let mut attempts = 0u64;
    let mut old_path = 0;
    loop {
        attempts += 1;
        let nonce = attempts.to_be_bytes();
        let result = exchange(origin, protocol, nonce).and_then(|frame| {
            if frame[..8] != nonce {
                return Err(io::Error::other("invalid nonce"));
            }
            if frame[8] != expected {
                old_path += 1;
                return Err(io::Error::other(format!("peer observed path {}", char::from(frame[8]))));
            }
            Ok(())
        });
        if result.is_ok() {
            println!("{origin} {protocol} path={} first_reply_us={} attempts={attempts} old_path={old_path}",
                     char::from(expected), start.elapsed().as_micros());
            return true;
        }
        if start.elapsed() >= WINDOW {
            eprintln!("{origin} {protocol} no reply on {} within {}ms; attempts={attempts} old_path={old_path} last={}",
                      char::from(expected), start.elapsed().as_millis(), result.unwrap_err());
            return false;
        }
        thread::sleep(Duration::from_millis(10));
    }
}

fn measure(expected: u8) -> io::Result<()> {
    // Start timing after the kernel acknowledges the route changes.
    let start = Instant::now();
    let mut tasks = Vec::new();
    for origin in ORIGINS {
        let addr = origin.parse().unwrap();
        for protocol in ["TCP", "UDP"] {
            tasks.push(thread::spawn(move || first_reply(start, addr, protocol, expected)));
        }
    }
    let mut passed = true;
    for task in tasks {
        passed &= task.join().map_err(|_| io::Error::other("probe thread failed"))?;
    }
    if passed { Ok(()) } else { Err(io::Error::other("new-flow check failed")) }
}

fn switch() -> io::Result<()> {
    if std::fs::read_link("/proc/self/ns/net")? == std::fs::read_link("/proc/1/ns/net")? {
        return Err(io::Error::other("switch requires the private fixture namespace"));
    }
    // An already-open stream exchanges data both before and after the switch.
    let mut existing = Vec::new();
    let mut datagrams = Vec::new();
    for origin in ORIGINS {
        let addr: SocketAddr = origin.parse().unwrap();
        let mut stream = tcp_connect(addr)?;
        let nonce = 0u64.to_be_bytes();
        let response = tcp_exchange(&mut stream, nonce)?;
        if response[..8] != nonce || response[8] != b'A' {
            return Err(io::Error::other("existing stream did not start on A"));
        }
        existing.push((origin, stream));
        let socket = UdpSocket::bind(if addr.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" })?;
        socket.set_read_timeout(Some(ATTEMPT))?;
        socket.connect(addr)?;
        socket.send(&nonce)?;
        let mut packet = [0; 10];
        if socket.recv(&mut packet)? != 9 || packet[..8] != nonce || packet[8] != b'A' {
            return Err(io::Error::other("existing UDP did not start on A"));
        }
        datagrams.push((origin, socket));
    }
    for (family, gateway) in [("-4", "198.18.2.2"), ("-6", "fd73:2::2")] {
        let status = Command::new("ip")
            .args([family, "route", "replace", "default", "via", gateway,
                   "dev", "pathb", "metric", "50"]).status()?;
        if !status.success() { return Err(io::Error::other("route replacement failed")); }
    }
    let measured = measure(b'B');
    for (origin, socket) in datagrams {
        // Both uplinks are still live. The already-connected client must
        // receive replies without reopening its socket or losing a packet.
        let nonce = u64::MAX.to_be_bytes();
        let start = Instant::now();
        socket.send(&nonce)?;
        let mut packet = [0; 10];
        if socket.recv(&mut packet)? != 9 || packet[..8] != nonce || !matches!(packet[8], b'A' | b'B') {
            return Err(io::Error::other("existing UDP lost its peer"));
        }
        println!("{origin} existing UDP path={} reply_us={}", char::from(packet[8]), start.elapsed().as_micros());
    }
    for (origin, mut stream) in existing {
        let nonce = u64::MAX.to_be_bytes();
        let response = tcp_exchange(&mut stream, nonce)?;
        if response[..8] != nonce || response[8] != b'A' {
            return Err(io::Error::other("existing stream lost its peer"));
        }
        println!("{origin} existing TCP retained on A");
    }
    measured
}

fn v6_unavailable() -> io::Result<()> {
    let v4 = ORIGINS[0].parse().unwrap();
    let v6 = ORIGINS[1].parse().unwrap();
    for protocol in ["TCP", "UDP"] {
        if !first_reply(Instant::now(), v4, protocol, b'B') {
            return Err(io::Error::other("IPv4 interrupted during IPv6 outage"));
        }
        let attempted = Instant::now();
        match exchange(v6, protocol, [1; 8]) {
            Ok(_) => return Err(io::Error::other("unexpected IPv6 reply on a prohibited route")),
            Err(e) => println!("IPv6 {protocol} no echo: {:?}, elapsed_us={}", e.kind(), attempted.elapsed().as_micros()),
        }
    }
    Ok(())
}

fn udp_unavailable(index: usize) -> io::Result<()> {
    let origin = ORIGINS[index].parse().unwrap();
    let start = Instant::now();
    match exchange(origin, "UDP", [2; 8]) {
        Err(e) if e.kind() == io::ErrorKind::ConnectionRefused => {
            println!("{origin} UDP unreachable reported in {} us", start.elapsed().as_micros());
            Ok(())
        }
        result => Err(io::Error::other(format!("expected a connected UDP refusal for {origin}: {result:?}"))),
    }
}

#[cfg(target_os = "android")]
fn fixture_app_uid() -> io::Result<u32> {
    if std::fs::read_link("/proc/self/ns/net")? == std::fs::read_link("/proc/1/ns/net")? {
        return Err(io::Error::other("UID check requires the private fixture namespace"));
    }
    std::env::args().nth(2).and_then(|arg| arg.parse().ok())
        .filter(|uid| (10_000..20_000).contains(uid))
        .ok_or_else(|| io::Error::other("expected an Android app UID for user 0"))
}

#[cfg(target_os = "android")]
fn socket_uid(uid: u32) -> io::Result<()> {
    unsafe extern "C" {
        fn setfsuid(uid: u32) -> i32;
    }
    // Set the new socket's inode owner while preserving the fixture process's
    // effective UID. The shell runs a reachability check for each candidate UID.
    // SAFETY: setfsuid accepts a UID by value and the probe has one thread.
    unsafe { setfsuid(uid) };
    if unsafe { setfsuid(uid) } != uid as i32 {
        return Err(io::Error::other("could not change the fixture socket UID"));
    }
    Ok(())
}

#[cfg(target_os = "android")]
fn check_uid() -> io::Result<()> {
    let uid = fixture_app_uid()?;
    let expected = match std::env::args().nth(3).as_deref() {
        Some("allow") => Some(b'A'),
        Some("proxy") => Some(b'?'),
        Some("deny") => None,
        _ => return Err(io::Error::other("expected allow, proxy or deny")),
    };
    socket_uid(uid)?;
    for origin in ORIGINS {
        for protocol in ["UDP-unconnected", "UDP", "TCP"] {
            let origin: SocketAddr = origin.parse().unwrap();
            let nonce = [17; 8];
            let result = if protocol == "UDP-unconnected" {
                let local = if origin.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" };
                let client = UdpSocket::bind(local)
                    .map_err(|error| io::Error::other(format!("UID {uid} bind {local}: {error}")))?;
                client.set_read_timeout(Some(ATTEMPT))?;
                let mut packet = [0; 9];
                client.send_to(&nonce, origin)
                    .and_then(|_| client.recv_from(&mut packet))
                    .map(|_| packet)
            } else {
                exchange(origin, protocol, nonce)
            };
            match (expected, result) {
                (Some(path), Ok(frame)) if frame[..8] == nonce && frame[8] == path => (),
                (None, Err(error)) if matches!(error.kind(), io::ErrorKind::ConnectionReset |
                    io::ErrorKind::ConnectionAborted | io::ErrorKind::WouldBlock |
                    io::ErrorKind::TimedOut | io::ErrorKind::UnexpectedEof |
                    io::ErrorKind::ConnectionRefused | io::ErrorKind::PermissionDenied) => (),
                (_, result) => return Err(io::Error::other(format!("UID {uid} {origin} {protocol}: {result:?}"))),
            }
        }
    }
    Ok(())
}

#[cfg(target_os = "android")]
fn check_same_uid_rebind(origin: SocketAddr, local: &str) -> io::Result<()> {
    let mut bind = local.parse::<SocketAddr>().unwrap();
    let mut previous = None;
    // A fresh relay can randomly get the same ephemeral port. Allow a
    // second rebind, while requiring stability within each socket lifetime.
    for _ in 0..3 {
        let client = UdpSocket::bind(bind)?;
        bind = client.local_addr()?;
        client.set_read_timeout(Some(ATTEMPT))?;
        let query = || -> io::Result<u16> {
            client.send_to(b"source-port", origin)?;
            let mut buf = [0; 3];
            let (size, peer) = client.recv_from(&mut buf)?;
            if size != 2 || peer != origin {
                return Err(io::Error::other("invalid UDP source-port response"));
            }
            Ok(u16::from_be_bytes([buf[0], buf[1]]))
        };
        let port = query()?;
        if query()? != port {
            return Err(io::Error::other("healthy UDP socket lost its relay"));
        }
        if previous.replace(port).is_some_and(|old| old != port) {
            return Ok(());
        }
    }
    Err(io::Error::other(format!("same UID reused the stale UDP relay for {origin}")))
}

#[cfg(target_os = "android")]
fn check_uid_reuse() -> io::Result<()> {
    let uid = fixture_app_uid()?;
    for origin in ORIGINS {
        let origin: SocketAddr = origin.parse().unwrap();
        let local = if origin.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" };
        socket_uid(0)?;
        check_same_uid_rebind(origin, local)?;
        let allowed = UdpSocket::bind(local)?;
        allowed.set_read_timeout(Some(ATTEMPT))?;
        let bound = allowed.local_addr()?;
        allowed.send_to(&[1; 8], origin)?;
        let mut reply = [0; 9];
        let (size, _) = allowed.recv_from(&mut reply)?;
        if size != reply.len() || reply[..8] != [1; 8] {
            return Err(io::Error::other("UID reuse setup did not receive the origin nonce"));
        }
        drop(allowed);
        socket_uid(uid)?;
        let denied = UdpSocket::bind(bound)
            .map_err(|e| io::Error::other(format!("rebind {bound} as UID {uid}: {e}")))?;
        denied.set_read_timeout(Some(ATTEMPT))?;
        denied.send_to(&[2; 8], origin)
            .map_err(|e| io::Error::other(format!("rebound UID {uid} send to {origin}: {e}")))?;
        match denied.recv_from(&mut reply) {
            Err(error) if matches!(error.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut) => (),
            result => return Err(io::Error::other(format!("new UID reused the old UDP flow for {origin}: {result:?}"))),
        }
        // Interleave allowed and rejected senders in one reader burst.
        // Keep both live until all ownership checks have finished.
        socket_uid(0)?;
        let other = UdpSocket::bind(local)?;
        other.set_read_timeout(Some(ATTEMPT))?;
        for seq in 1..=16 {
            other.send_to(&[seq; 8], origin)
                .map_err(|e| io::Error::other(format!("allowed send {seq} to {origin}: {e}")))?;
            denied.send_to(&[seq + 64; 8], origin)
                .map_err(|e| io::Error::other(format!("denied send {seq} to {origin}: {e}")))?;
        }
        for seq in 1..=16 {
            let (size, peer) = other.recv_from(&mut reply)?;
            if size != reply.len() || peer != origin || reply[..8] != [seq; 8] {
                return Err(io::Error::other("mixed UDP flow lost or reordered an allowed packet"));
            }
        }
        match denied.recv_from(&mut reply) {
            Err(e) if matches!(e.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut) => (),
            result => return Err(io::Error::other(format!("mixed UDP flow borrowed another UID: {result:?}"))),
        }
    }
    Ok(())
}

#[cfg(target_os = "android")]
fn check_webrtc() -> io::Result<()> {
    const STUN: [u8; 20] = [0, 1, 0, 0, 0x21, 0x12, 0xa4, 0x42, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12];
    let uid = fixture_app_uid()?;
    let blocked = match std::env::args().nth(3).as_deref() {
        Some("allow") => { socket_uid(uid)?; false }
        Some("block") => { socket_uid(uid)?; true }
        Some("root") => false,
        _ => return Err(io::Error::other("expected allow, block or root")),
    };
    for origin in ORIGINS {
        let origin: SocketAddr = origin.parse().unwrap();
        for port in TURN_PORTS {
            let turn = SocketAddr::new(origin.ip(), port);
            for protocol in ["TCP", "UDP"] {
                match exchange(turn, protocol, [3; 8]) {
                    Ok(frame) if !blocked && frame[..8] == [3; 8] => (),
                    Err(e) if blocked && matches!(e.kind(),
                        io::ErrorKind::ConnectionReset | io::ErrorKind::ConnectionAborted |
                        io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut |
                        io::ErrorKind::UnexpectedEof | io::ErrorKind::ConnectionRefused) => (),
                    result => return Err(io::Error::other(format!("WebRTC {turn} {protocol}: {result:?}"))),
                }
            }
        }

        // First establish an ordinary UDP flow, then send STUN over the same socket.
        let local = if origin.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" };
        let socket = UdpSocket::bind(local)?;
        socket.set_read_timeout(Some(ATTEMPT))?;
        socket.connect(origin)?;
        let mut malformed = STUN;
        malformed[3] = 4;
        let mut reply = [0; 64];
        for (packet, deny) in [(&malformed, false), (&STUN, blocked), (&malformed, false)] {
            socket.send(packet)?;
            match socket.recv(&mut reply) {
                Ok(size) if !deny && reply[..size] == packet[..] => (),
                Err(e) if deny && matches!(e.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut) => (),
                result => return Err(io::Error::other(format!("WebRTC {origin} reused UDP flow: {result:?}"))),
            }
        }
    }
    Ok(())
}

fn main() -> io::Result<()> {
    match std::env::args().nth(1).as_deref() {
        Some("serve") => serve(),
        Some("baseline") => measure(b'A'),
        Some("switch") => switch(),
        Some("v6-unavailable") => v6_unavailable(),
        Some("udp4-unavailable") => udp_unavailable(0),
        Some("udp6-unavailable") => udp_unavailable(1),
        Some("restored") => measure(b'B'),
        #[cfg(target_os = "android")]
        Some("uid") => check_uid(),
        #[cfg(target_os = "android")]
        Some("uid-reuse") => check_uid_reuse(),
        #[cfg(target_os = "android")]
        Some("webrtc") => check_webrtc(),
        _ => Err(io::Error::other("expected serve, baseline, switch, v6-unavailable or restored")),
    }
}
