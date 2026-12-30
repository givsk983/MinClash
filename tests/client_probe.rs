//! Continuous plain-HTTP probe for a real tethered client without curl.
//!   client_probe SECONDS HOST[/PATH]...
//! For each host: a new connection every 250 ms and one kept-alive connection.
//! The first host is also downloaded from when given as get:HOST/PATH.
use std::io::{Read, Write};
use std::net::{TcpStream, ToSocketAddrs};
use std::time::{Duration, Instant};

fn connect(host: &str) -> std::io::Result<TcpStream> {
    let addr = (host, 80).to_socket_addrs()?.find(|a| a.is_ipv4()).ok_or(std::io::ErrorKind::NotFound)?;
    let s = TcpStream::connect_timeout(&addr, Duration::from_secs(2))?;
    s.set_read_timeout(Some(Duration::from_secs(2)))?;
    s.set_write_timeout(Some(Duration::from_secs(2)))?;
    s.set_nodelay(true)?;
    Ok(s)
}

fn request(s: &mut TcpStream, host: &str, path: &str, keep: bool) -> std::io::Result<()> {
    write!(s, "HEAD /{path} HTTP/1.1\r\nHost: {host}\r\nConnection: {}\r\n\r\n", if keep { "keep-alive" } else { "close" })?;
    let (mut all, mut buf) = (Vec::new(), [0; 2048]);
    while !all.windows(4).any(|w| w == b"\r\n\r\n") {
        let n = s.read(&mut buf)?;
        if n == 0 { return Err(std::io::ErrorKind::UnexpectedEof.into()); }
        all.extend_from_slice(&buf[..n]);
    }
    if all.starts_with(b"HTTP/1.") { Ok(()) } else { Err(std::io::ErrorKind::InvalidData.into()) }
}

struct Tally { name: String, start: Instant, last: Instant, ok: u32, bad: u32, gap: (u128, f32) }
impl Tally {
    fn new(name: String, start: Instant) -> Self { Self { name, start, last: start, ok: 0, bad: 0, gap: (0, 0.0) } }
    fn note(&mut self, ok: bool) {
        if !ok { self.bad += 1; return; }
        let gap = self.last.elapsed().as_millis();
        if gap > self.gap.0 { self.gap = (gap, (self.last - self.start).as_secs_f32()); }
        self.last = Instant::now();
        self.ok += 1;
    }
    fn print(&mut self) {
        let tail = self.last.elapsed().as_millis();
        println!("{:34} ok={} failed={} max_gap_ms={} at={:.1}s silent_at_end_ms={tail}", self.name, self.ok, self.bad, self.gap.0, self.gap.1);
    }
}

fn main() {
    let args: Vec<_> = std::env::args().skip(1).collect();
    let start = Instant::now();
    let end = start + Duration::from_secs(args[0].parse().unwrap());
    let mut jobs = Vec::new();
    for target in &args[1..] {
        let (get, rest) = target.strip_prefix("get:").map_or((false, target.as_str()), |r| (true, r));
        let (host, path) = rest.split_once('/').map_or((rest, ""), |(h, p)| (h, p));
        let (host, path) = (host.to_owned(), path.to_owned());
        if get {
            jobs.push(std::thread::spawn(move || {
                let mut t = Tally::new(format!("download {host}"), start);
                let (mut bytes, mut buf) = (0u64, vec![0; 65536]);
                while Instant::now() < end {
                    let r = connect(&host).and_then(|mut s| {
                        write!(s, "GET /{path} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n")?;
                        loop {
                            let n = s.read(&mut buf)?;
                            if n == 0 { return Ok(()); }
                            bytes += n as u64;
                            t.note(true);
                            if Instant::now() > end { return Ok(()); }
                        }
                    });
                    if r.is_err() { t.note(false); std::thread::sleep(Duration::from_millis(100)); }
                }
                t.print();
                println!("{:34} {} MiB", "", bytes >> 20);
            }));
            continue;
        }
        let (h, p) = (host.clone(), path.clone());
        jobs.push(std::thread::spawn(move || {
            let mut t = Tally::new(format!("new  {h}"), start);
            while Instant::now() < end {
                t.note(connect(&h).and_then(|mut s| request(&mut s, &h, &p, false)).is_ok());
                std::thread::sleep(Duration::from_millis(250));
            }
            t.print();
        }));
        jobs.push(std::thread::spawn(move || {
            let mut t = Tally::new(format!("keep {host}"), start);
            let (mut conn, mut opened) = (None, 0);
            while Instant::now() < end {
                if conn.is_none() { conn = connect(&host).ok(); opened += u32::from(conn.is_some()); }
                let ok = conn.as_mut().is_some_and(|s| request(s, &host, &path, true).is_ok());
                if !ok { conn = None; }
                t.note(ok);
                std::thread::sleep(Duration::from_millis(250));
            }
            t.print();
            println!("{:34} connections={opened}", "");
        }));
    }
    for job in jobs { let _ = job.join(); }
}
