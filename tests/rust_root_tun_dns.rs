//! DNS probes and controlled upstreams for the isolated Android TUN fixture.

use std::io::{self, Read, Write};
use std::net::{TcpListener, TcpStream, ToSocketAddrs, UdpSocket};
use std::thread;
use std::time::Duration;

const TIMEOUT: Duration = Duration::from_secs(3);
const QUERY: &[u8] = b"\x12\x34\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00\x09root-test\x04test\x00\x00\x01\x00\x01";
const RESOLVERS: [(&str, &str); 2] = [
    ("0.0.0.0:0", "192.0.2.77:53"),
    ("[::]:0", "[2001:db8:ffff::77]:53"),
];
const WITNESS: &[u8] = b"plain-dns-witness";
const RACE: &[u8] = b"\x13\x37\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00\x04race\x04test\x00\x00\x01\x00\x01";

fn race_client(id: &str) -> io::Result<()> {
    if !matches!(id, "old" | "new") { return Err(io::Error::other("bad race nonce")); }
    let begin = std::time::Instant::now();
    let udp = UdpSocket::bind("0.0.0.0:0")?;
    udp.set_read_timeout(Some(TIMEOUT))?;
    udp.connect(RESOLVERS[0].1)?;
    udp.send(RACE)?;
    let mut buf = [0; 512];
    let size = udp.recv(&mut buf)?;
    let Some([198,19,a,b]) = answer(RACE, &buf[..size]) else {
        return Err(io::Error::other("missing fake IPv4 for race.test"));
    };
    let mut stream = TcpStream::connect_timeout(&([198,19,*a,*b],43988).into(),TIMEOUT)?;
    stream.set_read_timeout(Some(TIMEOUT))?;
    stream.set_write_timeout(Some(TIMEOUT))?;
    stream.write_all(id.as_bytes())?;
    let mut reply = [0; 3];
    stream.read_exact(&mut reply)?;
    if reply != id.as_bytes() { return Err(io::Error::other("wrong echo")); }
    println!("H10-04 {id} elapsed_ms={}",begin.elapsed().as_millis());
    Ok(())
}

// These probes send one question and expect one matching IN record.
fn matches_question(query: &[u8], wire: &[u8]) -> bool {
    wire.len() >= query.len() && query.len() >= 17
        && wire[..2] == query[..2]
        && wire[2] & 0xfa == 0x80 // Response, standard opcode, not truncated.
        && wire[4..6] == [0, 1]
        && wire[12..query.len()].eq_ignore_ascii_case(&query[12..])
}

fn answer<'a>(query: &[u8], wire: &'a [u8]) -> Option<&'a [u8]> {
    if !matches_question(query, wire) || wire[3] & 15 != 0 || wire[6..8] != [0, 1] {
        return None;
    }
    let record = &wire[query.len()..];
    let name = &query[12..query.len() - 4];
    let fields = if let Some(rest) = record.strip_prefix(&[0xc0, 12]) {
        rest
    } else if record.get(..name.len())?.eq_ignore_ascii_case(name) {
        &record[name.len()..]
    } else {
        return None;
    };
    let header = fields.get(..10)?;
    if header[..4] != query[query.len() - 4..] {
        return None;
    }
    let len = u16::from_be_bytes([header[8], header[9]]) as usize;
    fields.get(10..10 + len)
}

fn check(label: &str, response: &[u8]) -> io::Result<()> {
    if !matches!(answer(QUERY, response), Some([198, 19, _, _])) {
        return Err(io::Error::other(format!("{label}: no fake-IP DNS answer")));
    }
    println!("{label}: DNS intercepted and answered from the configured fake-IP range");
    Ok(())
}

fn read_tcp_frame(stream: &mut TcpStream) -> io::Result<Vec<u8>> {
    let mut length = [0; 2];
    stream.read_exact(&mut length)?;
    let mut wire = vec![0; u16::from_be_bytes(length).into()];
    stream.read_exact(&mut wire)?;
    Ok(wire)
}

fn write_tcp_frame(stream: &mut TcpStream, wire: &[u8]) -> io::Result<()> {
    stream.write_all(&(wire.len() as u16).to_be_bytes())?;
    stream.write_all(wire)
}

fn exchange(query: &[u8], mut check: impl FnMut(&str, &[u8]) -> io::Result<()>) -> io::Result<()> {
    for (local, resolver) in RESOLVERS {
        let resolver: std::net::SocketAddr = resolver.parse().map_err(io::Error::other)?;
        let begin = std::time::Instant::now();
        let udp = UdpSocket::bind(local)?;
        udp.set_read_timeout(Some(TIMEOUT))?;
        udp.connect(resolver)?;
        udp.send(query)?;
        let mut response = [0; 512];
        let n = udp.recv(&mut response)
            .map_err(|error| io::Error::other(format!("UDP {resolver}: {error}")))?;
        check("UDP", &response[..n])?;
        let family = if resolver.is_ipv4() { 4 } else { 6 };
        println!("DNS IPv{family} UDP reply_us={}", begin.elapsed().as_micros());

        let begin = std::time::Instant::now();
        let mut tcp = TcpStream::connect_timeout(&resolver, TIMEOUT)?;
        tcp.set_read_timeout(Some(TIMEOUT))?;
        tcp.set_write_timeout(Some(TIMEOUT))?;
        write_tcp_frame(&mut tcp, query)?;
        let response = read_tcp_frame(&mut tcp)
            .map_err(|error| io::Error::other(format!("TCP {resolver}: {error}")))?;
        check("TCP", &response)?;
        println!("DNS IPv{family} TCP reply_us={}", begin.elapsed().as_micros());
    }
    Ok(())
}

fn txt_probe(refuse: bool, label: &str) -> io::Result<()> {
    if label.is_empty() || label.len() > 63 || !label.bytes().all(|c| c.is_ascii_alphanumeric()) {
        return Err(io::Error::other("expected an alphanumeric DNS label"));
    }
    let mut query = QUERY[..12].to_vec();
    query.push(label.len() as u8);
    query.extend_from_slice(label.as_bytes());
    query.extend_from_slice(b"\x04test\x00\x00\x10\x00\x01");
    exchange(&query, |transport, wire| {
        let verdict = if refuse {
            matches_question(&query, wire)
                && matches!(wire[3] & 15, 2 | 5)
                && wire[6..8] == [0, 0]
        } else {
            answer(&query, wire).is_some_and(|data| {
                data.split_first() == Some((&(WITNESS.len() as u8), WITNESS))
            })
        };
        if !verdict {
            return Err(io::Error::other(format!("{transport}: unexpected TXT answer: {wire:02x?}")));
        }
        println!("{transport}: TXT {label} {}", if refuse { "failed closed" } else { "reached plain DNS witness" });
        Ok(())
    })
}

const AAAA: [u8; 16] = [0x20, 1, 0x0d, 0xb8, 0xff, 0xff, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x77];
const A: [u8; 4] = [192, 0, 2, 77];

fn addresses() -> io::Result<()> {
    for (kind, value) in [(1, A.as_slice()), (28, AAAA.as_slice())] {
        let mut query = QUERY.to_vec();
        let pos = query.len() - 3;
        query[pos] = kind;
        exchange(&query, |transport, wire| {
            if answer(&query, wire) != Some(value) {
                return Err(io::Error::other(format!("{transport}: expected type {kind}, got {wire:02x?}")));
            }
            println!("{transport}: DNS type {kind} matched the virtual peer");
            Ok(())
        })?;
    }
    Ok(())
}

fn plain_answer(query: &[u8]) -> io::Result<Vec<u8>> {
    // Keep the question only. EDNS options may be present on upstream requests.
    let mut end = 12;
    while let Some(size) = query.get(end).copied().filter(|size| *size != 0) {
        end += usize::from(size) + 1;
    }
    let mut response = query.get(..end + 5).ok_or_else(|| io::Error::other("bad query"))?.to_vec();
    response[2..4].copy_from_slice(&[0x81, 0x80]);
    response[6..12].copy_from_slice(&[0, 1, 0, 0, 0, 0]);
    let kind = &response[end + 1..end + 3];
    if kind == [0, 1] || kind == [0, 28] {
        let race = response[12..=end].eq_ignore_ascii_case(&RACE[12..RACE.len()-4]);
        let value = match (race,kind[1]) {
            (true,1) => &[1,1,1,1][..],
            (true,_) => &[0x26,6,0x47,0,0x47,0,0,0,0,0,0,0,0,0,0x11,0x11][..],
            (false,1) => A.as_slice(),
            _ => AAAA.as_slice(),
        };
        response.extend_from_slice(b"\xc0\x0c");
        response.extend_from_within(end + 1..end + 5);
        response.extend_from_slice(&[0, 0, 0, 30, 0, value.len() as u8]);
        response.extend_from_slice(value);
        return Ok(response);
    }
    response.extend_from_slice(b"\xc0\x0c\x00\x10\x00\x01\x00\x00\x00\x01");
    response.extend_from_slice(&[0, WITNESS.len() as u8 + 1, WITNESS.len() as u8]);
    response.extend_from_slice(WITNESS);
    Ok(response)
}

fn serve_peer(dns_only: bool) -> io::Result<()> {
    for (_, address) in RESOLVERS {
        let udp = UdpSocket::bind(address)?;
        let tcp = TcpListener::bind(address)?;
        thread::spawn(move || -> io::Result<()> {
            let mut query = [0; 4096];
            loop {
                let (size, source) = udp.recv_from(&mut query)?;
                println!("PLAIN UDP {source}");
                udp.send_to(&plain_answer(&query[..size])?, source)?;
            }
        });
        thread::spawn(move || -> io::Result<()> {
            loop {
                let (mut stream, source) = tcp.accept()?;
                println!("PLAIN TCP {source}");
                let _ = stream.set_read_timeout(Some(TIMEOUT));
                if let Ok(response) = read_tcp_frame(&mut stream).and_then(|query| plain_answer(&query)) {
                    let _ = write_tcp_frame(&mut stream, &response);
                }
            }
        });
    }
    if dns_only {
        println!("DNS peer ready");
        loop { thread::park(); }
    }
    // Both addresses are local to the isolated peer. IPv6 is deliberately
    // silent for this port only, while the IPv4 listener echoes a nonce.
    let echo = TcpListener::bind("1.1.1.1:43988")?;
    thread::spawn(move || -> io::Result<()> {
        loop {
            let (mut stream, _) = echo.accept()?;
            stream.set_read_timeout(Some(TIMEOUT))?;
            let mut buf = [0; 3];
            if stream.read_exact(&mut buf).is_ok() { stream.write_all(&buf)?; }
        }
    });
    for address in ["1.1.1.1:443", "1.0.0.1:443", "[2606:4700:4700::1111]:443"] {
        let listener = TcpListener::bind(address)?;
        thread::spawn(move || -> io::Result<()> {
            loop {
                let (mut stream, source) = listener.accept()?;
                stream.set_read_timeout(Some(TIMEOUT))?;
                let mut header = [0; 3];
                if stream.read_exact(&mut header).is_ok() && header[..2] == [0x16, 0x03] {
                    println!("TLS {address} via {}", source.ip());
                }
            }
        });
    }
    println!("DNS peer ready");
    loop { thread::park(); }
}

fn loopback_witness() -> io::Result<()> {
    let addresses: Vec<_> = ("localhost", 43894).to_socket_addrs()?.collect();
    if addresses.is_empty() || !addresses.iter().all(|addr| addr.ip().is_loopback()) {
        return Err(io::Error::other("system resolver cannot resolve the localhost witness"));
    }
    let listener = TcpListener::bind(addresses.as_slice())?;
    // Reachability control: resolve the name through the system and accept it.
    let _control = TcpStream::connect(listener.local_addr()?)?;
    let _ = listener.accept()?;
    println!("System name witness ready");
    loop {
        let _ = listener.accept()?;
        println!("SYSTEM NAME LEAK");
    }
}

fn main() -> io::Result<()> {
    let mut args = std::env::args().skip(1);
    match args.next().as_deref() {
        Some("serve") => serve_peer(false),
        Some("race") => race_client(&args.next().expect("nonce")),
        Some("dns-only") => serve_peer(true),
        Some("addresses") => addresses(),
        Some("system-witness") => loopback_witness(),
        Some("plain") => txt_probe(false, &args.next().unwrap_or_default()),
        Some("refused") => txt_probe(true, &args.next().unwrap_or_default()),
        None => exchange(QUERY, check),
        _ => Err(io::Error::other("expected serve, dns-only, addresses, system-witness, race, plain or refused")),
    }
}

#[test]
fn fake_ip_comes_from_a_record_even_with_edns() {
    for owner in [&[0xc0, 12][..], &QUERY[12..QUERY.len() - 4]] {
        let mut wire = QUERY.to_vec();
        wire[2] = 0x81;
        wire[7] = 1;
        wire.extend_from_slice(owner);
        wire.extend_from_slice(&[0, 1, 0, 1, 0, 0, 0, 30, 0, 4, 198, 19, 1, 2]);
        for end in 0..wire.len() {
            assert!(check("test", &wire[..end]).is_err());
        }
        wire[11] = 1;
        wire.extend_from_slice(&[0, 0, 41, 4, 0, 0, 0, 0, 0, 0, 0]);
        assert!(check("test", &wire).is_ok());
        wire[QUERY.len() + owner.len() + 10] = 192;
        wire.extend_from_slice(&[198, 19, 1, 2]);
        assert!(check("test", &wire).is_err());
    }
}

#[test]
fn witness_requires_matching_question_and_record() {
    let mut query = QUERY.to_vec();
    let kind = query.len() - 3;
    query[kind] = 16;
    let wire = plain_answer(&query).unwrap();
    assert_eq!(&answer(&query, &wire).unwrap()[1..], WITNESS);
    for index in [0, 13, query.len() + 1, query.len() + 3, query.len() + 5] {
        let mut bad = wire.clone();
        bad[index] ^= 1;
        assert_eq!(answer(&query, &bad), None);
    }
    let mut truncated = wire;
    truncated[2] |= 2;
    assert!(!matches_question(&query, &truncated));
}
