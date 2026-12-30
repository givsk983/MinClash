//! Continuous traffic for tests/dual-core-traffic-check.sh. Standard library only.
//!   serve                                   echo and download servers
//!   flow LABEL SECONDS DNS FAKE steady      fail on any interruption
//!   flow LABEL SECONDS DNS FAKE broken      fail unless held connections broke
//! FLOW_IPV4=1 leaves out IPv6, for hotspots without IPv6 NAT.
use std::io::{self, Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::thread;
use std::time::{Duration, Instant};

const ORIGINS: [&str; 2] = ["192.0.2.77:43891", "[2001:db8:ffff::77]:43891"];
const BULK: &str = "192.0.2.77:43892";
const WAIT: Duration = Duration::from_secs(1);
const STEP: Duration = Duration::from_millis(20);

fn uptime() -> String {
    std::fs::read_to_string("/proc/uptime").unwrap_or_default()
        .split_whitespace().next().unwrap_or("?").to_owned()
}

fn serve() -> io::Result<()> {
    for origin in ORIGINS {
        let tcp = TcpListener::bind(origin)?;
        let udp = UdpSocket::bind(origin)?;
        thread::spawn(move || for stream in tcp.incoming().flatten() {
            thread::spawn(move || {
                let mut stream = stream;
                let mut frame = [0; 8];
                while stream.read_exact(&mut frame).is_ok() && stream.write_all(&frame).is_ok() {}
            });
        });
        thread::spawn(move || {
            let mut packet = [0; 64];
            loop {
                if let Ok((size, from)) = udp.recv_from(&mut packet) { let _ = udp.send_to(&packet[..size], from); }
            }
        });
    }
    // About 6 MB/s of numbered words, so loss, repeats and corruption show.
    for stream in TcpListener::bind(BULK)?.incoming().flatten() {
        thread::spawn(move || {
            let mut stream = stream;
            let mut next = 0u64;
            loop {
                let block: Vec<u8> = (next..next + 8192).flat_map(u64::to_be_bytes).collect();
                next += 8192;
                if stream.write_all(&block).is_err() { return; }
                thread::sleep(Duration::from_millis(10));
            }
        });
    }
    Ok(())
}

struct Stats { label: String, kind: &'static str, ok: u64, failed: u64, bytes: u64, last: Instant, gap: Duration, shown: u8, skip: bool }

impl Stats {
    fn new(label: &str, kind: &'static str) -> Self {
        Self { label: label.into(), kind, ok: 0, failed: 0, bytes: 0, last: Instant::now(), gap: Duration::ZERO, shown: 0, skip: ipv4_only() && kind.ends_with('6') }
    }
    fn mark(&mut self) { self.gap = self.gap.max(self.last.elapsed()); self.last = Instant::now(); }
    fn good(&mut self) { self.ok += 1; self.mark(); }
    fn bad(&mut self, why: &str) {
        self.failed += 1;
        self.shown += 1;
        if self.shown <= 3 { println!("  {} {} failed at {}: {why}", self.label, self.kind, uptime()); }
        else { self.shown = 3; }
    }
}

fn tcp(origin: SocketAddr) -> io::Result<TcpStream> {
    let stream = TcpStream::connect_timeout(&origin, WAIT)?;
    stream.set_read_timeout(Some(WAIT))?;
    stream.set_write_timeout(Some(WAIT))?;
    stream.set_nodelay(true)?;
    Ok(stream)
}

fn echo(stream: &mut TcpStream, seq: u64) -> io::Result<()> {
    let mut frame = [0; 8];
    stream.write_all(&seq.to_be_bytes())?;
    stream.read_exact(&mut frame)?;
    if frame == seq.to_be_bytes() { Ok(()) } else { Err(io::Error::other("wrong echo")) }
}

/// One connection for the whole run. Any error is an interruption.
fn held_tcp(mut s: Stats, origin: SocketAddr, end: Instant) -> Stats {
    let mut held = None;
    while !s.skip && Instant::now() < end {
        let result = (|| {
            if held.is_none() { held = Some(tcp(origin)?); }
            echo(held.as_mut().unwrap(), s.ok)
        })();
        match result {
            Ok(()) => s.good(),
            Err(e) => { held = None; s.bad(&e.to_string()); }
        }
        thread::sleep(STEP);
    }
    s.mark();
    s
}

fn bulk(mut s: Stats, end: Instant) -> Stats {
    let mut block = vec![0; 65536];
    while Instant::now() < end {
        let result = (|| -> io::Result<()> {
            let mut stream = tcp(BULK.parse().unwrap())?;
            let mut next = 0u64;
            while Instant::now() < end {
                stream.read_exact(&mut block)?;
                for word in block.chunks_exact(8) {
                    if word != next.to_be_bytes() { return Err(io::Error::other("corrupt download")); }
                    next += 1;
                }
                s.bytes += block.len() as u64;
                s.good();
            }
            Ok(())
        })();
        if let Err(e) = result { s.bad(&e.to_string()); thread::sleep(STEP); }
    }
    s.mark();
    s
}

/// One UDP socket for the whole run. A late reply counts as lost.
fn held_udp(mut s: Stats, origin: SocketAddr, end: Instant) -> io::Result<Stats> {
    let socket = UdpSocket::bind(if origin.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" })?;
    socket.set_read_timeout(Some(Duration::from_millis(500)))?;
    let mut seq = 0u64;
    while !s.skip && Instant::now() < end {
        seq += 1;
        let result = (|| {
            socket.send_to(&seq.to_be_bytes(), origin)?;
            let mut frame = [0; 9];
            loop {
                let (size, from) = socket.recv_from(&mut frame)?;
                if size == 8 && from == origin && frame[..8] == seq.to_be_bytes() { return Ok::<_, io::Error>(()); }
            }
        })();
        match result { Ok(()) => s.good(), Err(e) => s.bad(&e.to_string()) }
        thread::sleep(STEP);
    }
    s.mark();
    Ok(s)
}

fn ipv4_only() -> bool { std::env::var_os("FLOW_IPV4").is_some() }

fn fresh(mut s: Stats, end: Instant) -> Stats {
    let origins = if ipv4_only() { &ORIGINS[..1] } else { &ORIGINS[..] };
    for (seq, origin) in origins.iter().cycle().enumerate() {
        if Instant::now() >= end { break; }
        match tcp(origin.parse().unwrap()).and_then(|mut c| echo(&mut c, seq as u64)) {
            Ok(()) => s.good(),
            Err(e) => s.bad(&format!("{origin}: {e}")),
        }
        thread::sleep(STEP * 2);
    }
    s.mark();
    s
}

/// Resolve flow.test, require this core's own fake range, then connect to it.
fn names(mut s: Stats, server: SocketAddr, fake: &str, end: Instant) -> Stats {
    let mut id = 0u16;
    while Instant::now() < end {
        id = id.wrapping_add(1);
        let result = (|| -> io::Result<()> {
            let socket = UdpSocket::bind("0.0.0.0:0")?;
            socket.set_read_timeout(Some(WAIT))?;
            let mut query = id.to_be_bytes().to_vec();
            query.extend(b"\x01\x00\x00\x01\0\0\0\0\0\0\x04flow\x04test\0\0\x01\0\x01");
            socket.send_to(&query, server)?;
            let mut reply = [0; 512];
            let (size, from) = socket.recv_from(&mut reply)?;
            if from != server || size < query.len() + 16 || reply[..2] != query[..2] || reply[3] & 15 != 0 {
                return Err(io::Error::other("bad DNS reply"));
            }
            let ip = std::net::Ipv4Addr::from(<[u8; 4]>::try_from(&reply[size - 4..size]).unwrap());
            if !ip.to_string().starts_with(fake) { return Err(io::Error::other(format!("{ip} is not in {fake}"))); }
            echo(&mut tcp(SocketAddr::from((ip, 43891)))?, id.into())
        })();
        match result { Ok(()) => s.good(), Err(e) => s.bad(&format!("name: {e}")) }
        thread::sleep(STEP * 4);
    }
    s.mark();
    s
}

fn flow(args: &[String]) -> io::Result<()> {
    let [label, seconds, server, fake, expect] = args else { return Err(io::Error::other("flow arguments")); };
    let start = Instant::now();
    let end = start + Duration::from_millis((seconds.parse::<f64>().map_err(io::Error::other)? * 1000.0) as u64);
    let server: SocketAddr = server.parse().map_err(io::Error::other)?;
    let [v4, v6] = ORIGINS.map(|o| o.parse::<SocketAddr>().unwrap());
    let new = |kind| Stats::new(label, kind);
    let (a, b, c, d, e, f, g) = (new("bulk"), new("tcp4"), new("tcp6"), new("udp4"), new("udp6"), new("new"), new("dns"));
    let all = thread::scope(|scope| {
        [scope.spawn(move || Ok(bulk(a, end))), scope.spawn(move || Ok(held_tcp(b, v4, end))),
         scope.spawn(move || Ok(held_tcp(c, v6, end))), scope.spawn(move || held_udp(d, v4, end)),
         scope.spawn(move || held_udp(e, v6, end)), scope.spawn(move || Ok(fresh(f, end))),
         scope.spawn(move || Ok(names(g, server, fake, end)))]
            .map(|worker| worker.join().unwrap())
    });
    let (mut steady, mut broke, mut held) = (true, 0, 0);
    for s in all {
        let s = s?;
        if s.skip { continue; }
        println!("{} {:4} ok={} failed={} max_gap_ms={}{}", s.label, s.kind, s.ok, s.failed, s.gap.as_millis(),
                 if s.bytes > 0 { format!(" mib={}", s.bytes >> 20) } else { String::new() });
        steady &= s.failed == 0 && s.ok > 0 && s.gap < WAIT;
        if matches!(s.kind, "bulk" | "tcp4" | "tcp6") {
            held += 1;
            if s.failed > 0 { broke += 1; }
        }
    }
    match expect.as_str() {
        "steady" if steady => Ok(()),
        "steady" => Err(io::Error::other(format!("{label} was interrupted"))),
        "broken" if broke == held => Ok(()),
        _ => Err(io::Error::other(format!("{label} should have lost its held connections, lost {broke} of {held}"))),
    }
}

fn main() -> io::Result<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.first().map(String::as_str) {
        Some("serve") => serve(),
        Some("flow") => flow(&args[1..]),
        _ => Err(io::Error::other("expected serve or flow")),
    }
}
