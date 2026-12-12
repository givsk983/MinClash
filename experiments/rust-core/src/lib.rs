//! IP-literal, no-auth SOCKS5 outbound for the isolated core experiment.
//! The caller chooses the route and supplies an already-connected TCP socket.
use std::io::{self, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, TcpStream, UdpSocket};

fn invalid(reason: &'static str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, reason)
}

fn address_bytes(addr: SocketAddr, output: &mut Vec<u8>) -> io::Result<()> {
    if matches!(addr, SocketAddr::V6(v6) if v6.scope_id() != 0) {
        return Err(io::Error::new(io::ErrorKind::Unsupported, "SOCKS5 cannot encode an IPv6 scope ID"));
    }
    match addr.ip() {
        IpAddr::V4(ip) => {
            output.push(1);
            output.extend(ip.octets());
        }
        IpAddr::V6(ip) => {
            output.push(4);
            output.extend(ip.octets());
        }
    }
    output.extend(addr.port().to_be_bytes());
    Ok(())
}

// A CONNECT reply can carry a domain BND.ADDR even for an IP-literal target.
// Consume it without doing a separate, potentially unprotected DNS lookup.
fn read_address(reader: &mut impl Read) -> io::Result<Option<SocketAddr>> {
    let mut kind = [0; 1];
    reader.read_exact(&mut kind)?;
    let ip = match kind[0] {
        1 => {
            let mut octets = [0; 4];
            reader.read_exact(&mut octets)?;
            Some(IpAddr::from(octets))
        }
        4 => {
            let mut octets = [0; 16];
            reader.read_exact(&mut octets)?;
            Some(IpAddr::from(octets))
        }
        3 => {
            let mut length = [0; 1];
            reader.read_exact(&mut length)?;
            if length[0] == 0 {
                return Err(invalid("empty SOCKS5 domain"));
            }
            let mut domain = [0; 255];
            reader.read_exact(&mut domain[..usize::from(length[0])])?;
            None
        }
        _ => return Err(invalid("unknown SOCKS5 address type")),
    };
    let mut port = [0; 2];
    reader.read_exact(&mut port)?;
    Ok(ip.map(|ip| SocketAddr::new(ip, u16::from_be_bytes(port))))
}

fn request(stream: &mut (impl Read + Write), command: u8, target: SocketAddr) -> io::Result<Option<SocketAddr>> {
    let mut message = vec![5, command, 0];
    address_bytes(target, &mut message)?;
    stream.write_all(&[5, 1, 0])?;
    let mut method = [0; 2];
    stream.read_exact(&mut method)?;
    if method != [5, 0] {
        return Err(invalid("proxy did not accept SOCKS5 without authentication"));
    }
    stream.write_all(&message)?;
    let mut header = [0; 3];
    stream.read_exact(&mut header)?;
    if header[0] != 5 || header[2] != 0 {
        return Err(invalid("invalid SOCKS5 reply header"));
    }
    if header[1] != 0 {
        let kind = match header[1] {
            2 => io::ErrorKind::PermissionDenied,
            3 => io::ErrorKind::NetworkUnreachable,
            4 => io::ErrorKind::HostUnreachable,
            5 => io::ErrorKind::ConnectionRefused,
            7 | 8 => io::ErrorKind::Unsupported,
            _ => io::ErrorKind::Other,
        };
        return Err(io::Error::new(kind, format!("SOCKS5 request rejected (REP={})", header[1])));
    }
    read_address(stream)
}

pub fn connect(mut proxy: TcpStream, target: SocketAddr) -> io::Result<TcpStream> {
    request(&mut proxy, 1, target)?;
    Ok(proxy)
}

pub struct UdpAssociation {
    // RFC 1928 ties the lifetime of this association to the control connection.
    _control: TcpStream,
    socket: UdpSocket,
}

impl UdpAssociation {
    /// Supply a UDP socket bound using the caller's chosen outbound policy.
    pub fn open(mut proxy: TcpStream, socket: UdpSocket) -> io::Result<Self> {
        let mut peer = proxy.peer_addr()?;
        let wildcard = if peer.is_ipv4() {
            IpAddr::V4(Ipv4Addr::UNSPECIFIED)
        } else {
            IpAddr::V6(Ipv6Addr::UNSPECIFIED)
        };
        let mut relay = request(&mut proxy, 3, SocketAddr::new(wildcard, 0))?
            .ok_or_else(|| io::Error::new(io::ErrorKind::Unsupported, "domain-valued UDP relay"))?;
        if relay.port() == 0 {
            return Err(invalid("proxy returned UDP relay port zero"));
        }
        if relay.ip().is_unspecified() {
            peer.set_port(relay.port());
            relay = peer;
        }
        socket.connect(relay)?;
        Ok(Self { _control: proxy, socket })
    }

    pub fn send_to(&self, data: &[u8], target: SocketAddr) -> io::Result<()> {
        if data.len() > 65535 {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "oversized UDP payload"));
        }
        let mut packet = vec![0, 0, 0];
        address_bytes(target, &mut packet)?;
        packet.extend_from_slice(data);
        if self.socket.send(&packet)? != packet.len() {
            return Err(io::Error::new(io::ErrorKind::WriteZero, "partial UDP send"));
        }
        Ok(())
    }

    /// Use a full datagram buffer to avoid silent truncation.
    pub fn recv_from<'a>(&self, packet: &'a mut [u8; 65535]) -> io::Result<(SocketAddr, &'a [u8])> {
        let length = self.socket.recv(packet)?;
        let Some(mut body) = packet[..length].strip_prefix(&[0, 0, 0]) else {
            return Err(invalid("invalid or fragmented SOCKS5 datagram"));
        };
        let source = read_address(&mut body)?
            .ok_or_else(|| io::Error::new(io::ErrorKind::Unsupported, "domain-valued UDP source"))?;
        Ok((source, body))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn literal_addresses_round_trip() {
        for text in ["127.0.0.1:53", "[2001:db8::a]:65534"] {
            let addr = text.parse().unwrap();
            let mut data = Vec::new();
            address_bytes(addr, &mut data).unwrap();
            let mut input = data.as_slice();
            assert_eq!(read_address(&mut input).unwrap(), Some(addr));
            assert!(input.is_empty());
            for length in 0..data.len() {
                assert!(read_address(&mut &data[..length]).is_err());
            }
        }
    }

    #[test]
    fn domain_reply_consumes_only_the_bound_address() {
        let mut input = &b"\x03\x04test\x00\x35payload"[..];
        assert_eq!(read_address(&mut input).unwrap(), None);
        assert_eq!(input, b"payload");
        assert!(read_address(&mut &b"\x03\x00\x00\x35"[..]).is_err());
    }

    struct Exchange<'a> {
        replies: &'a [u8],
        sent: Vec<u8>,
    }

    impl Read for Exchange<'_> {
        fn read(&mut self, output: &mut [u8]) -> io::Result<usize> {
            self.replies.read(output)
        }
    }

    impl Write for Exchange<'_> {
        fn write(&mut self, data: &[u8]) -> io::Result<usize> { self.sent.write(data) }
        fn flush(&mut self) -> io::Result<()> { Ok(()) }
    }

    #[test]
    fn authentication_refusal_ends_before_sending_the_destination() {
        let mut exchange = Exchange { replies: &[5, 255], sent: Vec::new() };
        assert!(request(&mut exchange, 1, "127.0.0.1:443".parse().unwrap()).is_err());
        assert_eq!(exchange.sent, [5, 1, 0]);
    }

    #[test]
    fn route_and_policy_rejections_reach_the_caller() {
        for (code, kind) in [(2, io::ErrorKind::PermissionDenied), (3, io::ErrorKind::NetworkUnreachable),
                             (4, io::ErrorKind::HostUnreachable), (5, io::ErrorKind::ConnectionRefused)] {
            let mut exchange = Exchange { replies: &[5, 0, 5, code, 0], sent: Vec::new() };
            let result = request(&mut exchange, 1, "192.0.2.1:443".parse().unwrap());
            assert_eq!(result.unwrap_err().kind(), kind);
            assert_eq!(exchange.sent, [5, 1, 0, 5, 1, 0, 1, 192, 0, 2, 1, 1, 187]);
        }
    }
}
