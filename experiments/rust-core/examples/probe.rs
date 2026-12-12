//! Exercise the outbound against a real SOCKS5 server on this device's loopback.
use minclash_core_prototype::{connect, UdpAssociation};
use std::io::{self, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, Shutdown, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::time::Duration;

const TIMEOUT: Duration = Duration::from_secs(5);

fn dial(proxy: SocketAddr) -> io::Result<TcpStream> {
    let stream = TcpStream::connect_timeout(&proxy, TIMEOUT)?;
    stream.set_read_timeout(Some(TIMEOUT))?;
    stream.set_write_timeout(Some(TIMEOUT))?;
    Ok(stream)
}

fn udp(ip: IpAddr) -> io::Result<UdpSocket> {
    let socket = UdpSocket::bind((ip, 0))?;
    socket.set_read_timeout(Some(TIMEOUT))?;
    socket.set_write_timeout(Some(TIMEOUT))?;
    Ok(socket)
}

fn check(ok: bool, message: &'static str) -> io::Result<()> {
    if ok { Ok(()) } else { Err(io::Error::other(message)) }
}

fn main() -> io::Result<()> {
    let proxy: SocketAddr = std::env::args().nth(1).and_then(|s| s.parse().ok())
        .filter(|addr: &SocketAddr| addr.ip().is_loopback())
        .ok_or_else(|| io::Error::other("expected loopback SOCKS5 host:port"))?;
    probe_family(proxy, Ipv4Addr::LOCALHOST.into())?;
    probe_family(proxy, Ipv6Addr::LOCALHOST.into())
}

fn probe_family(proxy: SocketAddr, ip: IpAddr) -> io::Result<()> {
    let server = TcpListener::bind((ip, 0))?;
    let mut client = connect(dial(proxy)?, server.local_addr()?)?;
    client.write_all(b"outbound")?;
    client.shutdown(Shutdown::Write)?;
    let (mut inbound, _) = server.accept()?;
    inbound.set_read_timeout(Some(TIMEOUT))?;
    let mut forward = Vec::new();
    inbound.read_to_end(&mut forward)?;
    check(forward == b"outbound", "wrong TCP request")?;
    inbound.write_all(b"return")?;
    inbound.shutdown(Shutdown::Write)?;
    let mut backward = Vec::new();
    client.read_to_end(&mut backward)?;
    check(backward == b"return", "wrong TCP reply after half-close")?;
    println!("{ip} TCP CONNECT round trip and half-close passed");

    let origin = udp(ip)?;
    let destination = origin.local_addr()?;
    let relay = UdpAssociation::open(dial(proxy)?, udp(proxy.ip())?)?;
    let mut packet = [0; 65535];
    // A DNS A query with a local responder exercises binary UDP in both directions.
    let query = b"\x00\xa5\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00\x04test\x00\x00\x01\x00\x01";
    relay.send_to(query, destination)?;
    let (length, source) = origin.recv_from(&mut packet)?;
    check(&packet[..length] == query, "wrong UDP query")?;
    let mut response = query.to_vec();
    response[2..4].copy_from_slice(&[0x81, 0x80]);
    origin.send_to(&response, source)?;
    let (peer, data) = relay.recv_from(&mut packet)?;
    check(peer == destination && data == response, "wrong UDP response or origin")?;
    println!("{ip} UDP ASSOCIATE DNS payload round trip passed");
    Ok(())
}
