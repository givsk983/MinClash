//! Local TUN feedback for a direct datagram rejected by the kernel.
//! Keep the client's original tuple, even after a fake-IP rewrite.

use super::direct_udp::{build, fold, sum16};
use std::net::SocketAddr;

pub(super) fn unreachable(src: SocketAddr, dst: SocketAddr, data: &[u8]) -> Option<Vec<u8>> {
    if src.port() == 0 || dst.port() == 0 || [src.ip(), dst.ip()].iter().any(|ip| {
        ip.is_unspecified() || ip.is_multicast() || matches!(ip, std::net::IpAddr::V4(v) if v.is_broadcast())
    }) {
        return None;
    }
    let mut quote = Vec::new();
    if !build(&mut quote, false, data, src, dst, &mut 0) {
        return None;
    }
    // Quote only the original IP and UDP headers, never application data.
    let ip_len = if src.is_ipv4() { 20 } else { 40 };
    let mut packet = vec![0; ip_len + 8];
    packet.extend_from_slice(&quote[..ip_len + 8]);
    let len = packet.len() as u16;
    // As in the Go backend, use Port Unreachable so connected UDP clients
    // receive an actionable socket error instead of a soft routing hint.
    let pseudo = if src.is_ipv4() {
        packet[0] = 0x45;
        packet[2..4].copy_from_slice(&len.to_be_bytes());
        packet[8] = 64;
        packet[9] = 1;
        packet[12..16].copy_from_slice(&quote[16..20]);
        packet[16..20].copy_from_slice(&quote[12..16]);
        let check = !fold(sum16(&packet[..20], 0));
        packet[10..12].copy_from_slice(&check.to_be_bytes());
        packet[20..22].copy_from_slice(&[3, 3]);
        0
    } else {
        packet[0] = 0x60;
        packet[4..6].copy_from_slice(&(len - 40).to_be_bytes());
        packet[6] = 58;
        packet[7] = 64;
        packet[8..24].copy_from_slice(&quote[24..40]);
        packet[24..40].copy_from_slice(&quote[8..24]);
        packet[40..42].copy_from_slice(&[1, 4]);
        sum16(&packet[8..40], u64::from(len - 40) + 58)
    };
    let check = !fold(sum16(&packet[ip_len..], pseudo));
    packet[ip_len + 2..ip_len + 4].copy_from_slice(&check.to_be_bytes());
    Some(packet)
}

pub(super) fn report(
    device: &std::sync::Weak<super::TunDevice>,
    src: SocketAddr,
    dst: SocketAddr,
    data: &[u8],
    error: &meow_common::MeowError,
) {
    let meow_common::MeowError::Io(error) = error else { return };
    if !matches!(error.raw_os_error(), Some(libc::ENETUNREACH | libc::EHOSTUNREACH)) {
        return;
    }
    // Never hold a device open across listener teardown or block a relay.
    if let Some(packet) = unreachable(src, dst, data) {
        if let Some(device) = device.upgrade() {
            if let Err(e) = device.device.try_send(&packet) {
                tracing::debug!("tun UDP: could not report unreachable route: {e}");
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn replies_quote_only_headers_and_reverse_the_original_tuple() {
        for (local, remote, h) in [
            ("198.18.0.1:45000", "198.18.2.3:8443", 20),
            ("[fdfe::1]:45000", "[2001:db8::3]:8443", 40),
        ] {
            let src = local.parse().unwrap();
            let dst = remote.parse().unwrap();
            for data in [&[][..], &[0x5a; 1399][..]] {
                let frame = unreachable(src, dst, data).unwrap();
                assert_eq!(frame.len(), 2 * h + 16);
                let quoted = &frame[h + 8..];
                let mut original = Vec::new();
                assert!(build(&mut original, false, data, src, dst, &mut 0));
                assert_eq!(quoted, &original[..h + 8]);
                let pseudo = if h == 20 {
                    assert_eq!(&frame[12..16], &quoted[16..20]);
                    assert_eq!(&frame[16..20], &quoted[12..16]);
                    assert_eq!(fold(sum16(&frame[..20], 0)), 0xffff);
                    assert_eq!(&frame[h..h + 2], &[3, 3]);
                    0
                } else {
                    assert_eq!(&frame[8..24], &quoted[24..40]);
                    assert_eq!(&frame[24..40], &quoted[8..24]);
                    assert_eq!(&frame[h..h + 2], &[1, 4]);
                    sum16(&frame[8..40], 56 + 58)
                };
                assert_eq!(fold(sum16(&frame[h..], pseudo)), 0xffff);
            }
        }
    }

    #[test]
    fn invalid_or_non_unicast_destinations_get_no_feedback() {
        let src = "198.18.0.1:45000".parse().unwrap();
        for dst in ["0.0.0.0:500", "224.0.0.1:500", "255.255.255.255:500", "[::1]:500", "192.0.2.1:0"] {
            assert!(unreachable(src, dst.parse().unwrap(), &[]).is_none());
        }
    }
}
