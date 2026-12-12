//! Per-app STUN and TURN filtering for Android Root TUN.

use std::collections::HashSet;
use std::sync::LazyLock;

static APPS: LazyLock<HashSet<String>> = LazyLock::new(|| {
    std::env::var("MINCLASH_WEBRTC_APPS")
        .unwrap_or_default()
        .split_ascii_whitespace()
        .map(str::to_owned)
        .collect()
});

pub(super) fn tcp_candidate(port: u16) -> bool {
    !APPS.is_empty() && is_stun_port(port)
}

pub(super) fn udp_candidate(port: u16, datagram: &[u8]) -> bool {
    !APPS.is_empty() && (is_stun_port(port) || is_stun_datagram(datagram))
}

pub(super) fn blocks_package(package: &str) -> bool {
    APPS.contains(package)
}

fn is_stun_port(port: u16) -> bool {
    matches!(port, 3478 | 5349)
}

fn is_stun_datagram(data: &[u8]) -> bool {
    // RFC 8489 framing also covers TURN control and ICE checks on shared ports.
    let Some((header, body)) = data.split_first_chunk::<20>() else {
        return false;
    };
    let length = usize::from(u16::from_be_bytes([header[2], header[3]]));
    header[0] & 0xc0 == 0
        && header[4..8] == [0x21, 0x12, 0xa4, 0x42]
        && length % 4 == 0
        && length == body.len()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stun_requires_an_exact_aligned_frame() {
        let binding = [0, 1, 0, 0, 0x21, 0x12, 0xa4, 0x42, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12];
        assert!(is_stun_datagram(&binding));
        assert!(!is_stun_datagram(&binding[..19]));

        let mut allocate = binding.to_vec();
        allocate[1] = 3;
        allocate[3] = 8;
        allocate.extend([0, 0x19, 0, 4, 17, 0, 0, 0]);
        assert!(is_stun_datagram(&allocate));
        assert!(!is_stun_datagram(&allocate[..24]));
        allocate.push(0);
        assert!(!is_stun_datagram(&allocate));
        allocate[3] = 9;
        assert!(!is_stun_datagram(&allocate));

        let mut other = binding;
        other[0] = 0xc0;
        assert!(!is_stun_datagram(&other));
        other[0] = 0;
        other[4] ^= 1;
        assert!(!is_stun_datagram(&other));
    }
}
