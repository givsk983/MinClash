//! Only unfragmented initial TCP SYNs, before lwIP sends a SYN-ACK.
use std::net::{Ipv6Addr, SocketAddr};
use super::direct_udp::{fold, sum16};

pub(super) fn syn(p: &[u8]) -> Option<(SocketAddr, SocketAddr)> {
    if p.len() < 60 || p[0] >> 4 != 6 || p[6] != 6 || p[53] & 0x3f != 2
        || usize::from(u16::from_be_bytes([p[4], p[5]])) + 40 != p.len()
        || p[52] >> 4 < 5 || 40 + usize::from(p[52] >> 4) * 4 > p.len()
    {
        return None;
    }
    let addr = |bytes: &[u8], port: &[u8]| -> Option<SocketAddr> {
        let ip = Ipv6Addr::from(<[u8; 16]>::try_from(bytes).ok()?);
        let port = u16::from_be_bytes(port.try_into().ok()?);
        (port != 0 && !ip.is_multicast() && !ip.is_unspecified())
            .then_some(SocketAddr::new(ip.into(), port))
    };
    let src = addr(&p[8..24], &p[40..42])?;
    let dst = addr(&p[24..40], &p[42..44])?;
    if dst.port() == 53 || src == dst { return None; }
    Some((src, dst))
}

// ICMPv6 Destination Unreachable, no route. Quote the original IPv6 and
// TCP headers (including options and sequence number), never TFO payload.
pub(super) fn unreachable(p: &[u8]) -> Vec<u8> {
    let header = 40 + usize::from(p[52] >> 4) * 4;
    let len = (8 + header) as u16;
    let mut reply = vec![0; 48];
    reply[0] = 0x60;
    reply[4..6].copy_from_slice(&len.to_be_bytes());
    reply[6..8].copy_from_slice(&[58, 64]);
    reply[8..24].copy_from_slice(&p[24..40]);
    reply[24..40].copy_from_slice(&p[8..24]);
    reply[40] = 1;
    reply.extend_from_slice(&p[..header]);
    let pseudo = sum16(&reply[8..40], u64::from(len) + 58);
    let checksum = !fold(sum16(&reply[40..], pseudo));
    reply[42..44].copy_from_slice(&checksum.to_be_bytes());
    reply
}

#[cfg(target_os = "android")]
pub(super) async fn classify(
    packet: Vec<u8>, src: SocketAddr, dst: SocketAddr, epoch: u64,
) -> (Vec<u8>, u64, SocketAddr, Option<String>) {
    let process = tokio::task::spawn_blocking(move || {
        let owner = super::android_owner::read_owner(meow_common::Network::Tcp, src, dst)?;
        owner.inode?;
        if meow_common::minclash_protection::policy().apps.contains_key(&owner.uid) {
            return None;
        }
        super::android_owner::package_name(owner.uid)
    }).await.ok().flatten();
    (packet, epoch, dst, process)
}
