use super::{Network, Owner};
use std::io::{self, BufRead, BufReader, Read};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};

const MAX_TABLE_SIZE: u64 = 16 * 1024 * 1024;

#[derive(Default)]
pub(super) struct Evidence {
    candidate: Option<u32>,
    inode: Option<u64>,
    shared: bool,
    port_uid: Option<u32>,
    conflict: bool,
}

impl Evidence {
    pub(super) fn verified(self) -> Option<Owner> {
        if self.conflict {
            return None;
        }
        Some(Owner {
            uid: self.candidate?,
            inode: if self.shared { None } else { self.inode },
        })
    }

    fn consider(&mut self, network: Network, src: SocketAddr, dst: SocketAddr, row: SocketRow) {
        if row.src.port() != src.port() {
            return;
        }
        if network == Network::Udp {
            // sendmsg can override the local IP and the connected peer. A
            // different owner on the port makes even an exact match ambiguous.
            self.conflict |= row.inode == 0 || self.port_uid.replace(row.uid).is_some_and(|uid| uid != row.uid);
        }
        let exact = row.src == src && row.dst == dst;
        let unconnected = network == Network::Udp
            // An IPv6 wildcard may be dual-stack, but an IPv4 socket
            // cannot send IPv6. Still count every UID for port conflicts.
            && (src.is_ipv4() || row.src.is_ipv6())
            && (row.src.ip() == src.ip() || row.src.ip().is_unspecified())
            && row.dst.ip().is_unspecified()
            && row.dst.port() == 0;
        if exact || unconnected {
            self.conflict |= row.inode == 0 || self.candidate.replace(row.uid).is_some_and(|uid| uid != row.uid);
            // SO_REUSEPORT can leave the UID certain but the sender ambiguous.
            self.shared |= self.inode.replace(row.inode).is_some_and(|old| old != row.inode);
        }
    }
}

#[derive(Clone, Copy)]
struct SocketRow {
    src: SocketAddr,
    dst: SocketAddr,
    uid: u32,
    inode: u64,
}

impl SocketRow {
    fn parse(line: &str) -> Option<Self> {
        let mut fields = line.split_ascii_whitespace();
        let local = fields.nth(1)?;
        let remote = fields.next()?;
        // Check the original family before canonicalizing IPv4-mapped addresses.
        if local.len() != remote.len() {
            return None;
        }
        let src = parse_endpoint(local)?;
        let dst = parse_endpoint(remote)?;
        let uid = fields.nth(4)?;
        let inode = fields.nth(1)?;
        if !uid.bytes().chain(inode.bytes()).all(|b| b.is_ascii_digit()) {
            return None;
        }
        let uid = uid.parse().ok()?;
        let inode = inode.parse().ok()?;
        Some(Self { src, dst, uid, inode })
    }
}

fn parse_endpoint(field: &str) -> Option<SocketAddr> {
    let (address, port) = field.split_once(':')?;
    if port.len() != 4 || !address.bytes().chain(port.bytes()).all(|byte| byte.is_ascii_hexdigit()) {
        return None;
    }
    let word = |value| u32::from_str_radix(value, 16).ok().map(u32::to_ne_bytes);
    let ip = match address.len() {
        8 => IpAddr::V4(Ipv4Addr::from(word(address)?)),
        32 => {
            let mut bytes = [0; 16];
            for (index, chunk) in bytes.chunks_exact_mut(4).enumerate() {
                chunk.copy_from_slice(&word(&address[index * 8..(index + 1) * 8])?);
            }
            IpAddr::V6(Ipv6Addr::from(bytes)).to_canonical()
        }
        _ => return None,
    };
    Some(SocketAddr::new(ip, u16::from_str_radix(port, 16).ok()?))
}

pub(super) fn scan_table(
    file: impl Read,
    network: Network,
    src: SocketAddr,
    dst: SocketAddr,
    evidence: &mut Evidence,
) -> io::Result<()> {
    visit_table(file, |row| evidence.consider(network, src, dst, row))
}

// All endpoints were already queued before opening either table. Parse each
// row once, but keep the full same-port conflict check for each endpoint.
pub(super) fn udp_owners(
    v4: impl Read,
    v6: impl Read,
    endpoints: &[(SocketAddr, SocketAddr)],
) -> io::Result<Vec<Option<Owner>>> {
    let mut evidence: Vec<_> = endpoints.iter().map(|_| Evidence::default()).collect();
    let mut visit = |row: SocketRow| {
        for (&(src, dst), owner) in endpoints.iter().zip(&mut evidence) {
            if src.port() == row.src.port() {
                owner.consider(Network::Udp, src, dst, row);
            }
        }
    };
    visit_table(v4, &mut visit)?;
    visit_table(v6, visit)?;
    Ok(endpoints.iter().zip(evidence).map(|(&(src, dst), owner)| {
        if src.ip().is_unspecified() || dst.ip().is_unspecified() || src.port() == 0 || dst.port() == 0 {
            None
        } else {
            owner.verified()
        }
    }).collect())
}

fn visit_table(file: impl Read, mut visit: impl FnMut(SocketRow)) -> io::Result<()> {
    let mut table = BufReader::new(file.take(MAX_TABLE_SIZE + 1));
    let mut line = String::new();
    let mut bytes = table.read_line(&mut line)? as u64;
    let mut columns = line.split_ascii_whitespace();
    if bytes > MAX_TABLE_SIZE || !line.ends_with('\n')
        || columns.next() != Some("sl")
        || columns.next() != Some("local_address")
        || !matches!(columns.next(), Some("rem_address" | "remote_address"))
    {
        return Err(io::Error::other("missing socket table header"));
    }
    loop {
        line.clear();
        let count = table.read_line(&mut line)?;
        if count == 0 {
            return Ok(());
        }
        bytes += count as u64;
        if bytes > MAX_TABLE_SIZE || !line.ends_with('\n') {
            return Err(io::Error::other("incomplete socket table"));
        }
        let row = SocketRow::parse(&line).ok_or_else(|| io::Error::other("invalid socket table row"))?;
        visit(row);
    }
}
