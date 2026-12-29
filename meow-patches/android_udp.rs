//! Only share a socket-table lookup with datagrams already queued before it starts.
//! Never wait for another datagram or carry an owner across reads of the live socket.

use super::android_owner::Owner;
use super::udp::UdpPkt;
use std::collections::VecDeque;
use std::net::SocketAddr;

const LIMIT: usize = 32;

// Only a dialled raw socket may borrow extra upload slots. Keep the original
// queue limit for routing, framed transports and large reassembled datagrams.
// A process-wide permit bounds extra queued payload across busy sessions.
pub(super) const EXTRA: usize = 64;
const MAX_BURSTS: usize = 16;
static ACTIVE: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

#[derive(Default)]
pub(super) struct Uplink {
    pub direct: std::sync::Arc<std::sync::atomic::AtomicBool>,
    pub grant: std::sync::Arc<Grant>,
}

#[derive(Default)]
pub(super) struct Grant(std::sync::atomic::AtomicBool);

impl Grant {
    pub(super) fn drained(&self, free: usize) {
        use std::sync::atomic::Ordering::{AcqRel, Acquire};
        if free > EXTRA && self.0.load(Acquire) && self.0.swap(false, AcqRel) {
            ACTIVE.fetch_sub(1, AcqRel);
        }
    }
}

impl Uplink {
    pub(super) fn admit(&mut self, free: usize, bytes: usize) -> bool {
        use std::sync::atomic::Ordering::{AcqRel, Acquire, Release};
        if free > EXTRA {
            self.grant.drained(free);
            return true;
        }
        if free == 0 || bytes > 1500 || !self.direct.load(Acquire) {
            return false;
        }
        // Only the single ingress task acquires grants. Either side can
        // return one as soon as the original queue has headroom again.
        if !self.grant.0.load(Acquire) {
            if ACTIVE.fetch_add(1, AcqRel) >= MAX_BURSTS {
                ACTIVE.fetch_sub(1, AcqRel);
                return false;
            }
            self.grant.0.store(true, Release);
        }
        true
    }
}

impl Drop for Grant {
    fn drop(&mut self) { self.drained(EXTRA + 1); }
}

// The app may close and rebind the same port to retry a failed session.
// Silence, a shared port or missing evidence alone cannot prove a rebind.
pub(super) fn replaced(previous: &mut Option<u64>, current: Option<u64>) -> bool {
    let Some(new) = current else { return false };
    // A shared port can become unambiguous after the flow is established.
    *previous.get_or_insert(new) != new
}

// Only a raw datagram write can safely skip one packet. A framed transport
// may already have written part of a frame and must keep its normal teardown.
#[cfg(target_os = "android")]
pub(super) fn packet_error(raw_udp: bool, error: &meow_common::MeowError) -> bool {
    raw_udp && matches!(error, meow_common::MeowError::Io(e)
        if matches!(e.raw_os_error(), Some(libc::EMSGSIZE | libc::ENOBUFS | libc::EINTR | libc::EAGAIN)))
}

#[derive(Default)]
pub(super) struct Burst {
    ready: VecDeque<(UdpPkt, usize)>,
    owners: Vec<Option<Owner>>,
}

impl Burst {
    pub(super) fn pop(&mut self) -> Option<(UdpPkt, Option<Owner>)> {
        let (packet, slot) = self.ready.pop_front()?;
        let owner = self.owners.get(slot).copied().flatten();
        if self.ready.is_empty() {
            self.owners.clear();
        }
        Some((packet, owner))
    }

    // Slot zero is the current packet. Keep the single-flow fast path free
    // of endpoint allocations, even when a burst fills the receive queue.
    pub(super) fn drain_ready(
        &mut self,
        src: SocketAddr,
        dst: SocketAddr,
        mut poll: impl FnMut() -> Option<UdpPkt>,
    ) -> Vec<(SocketAddr, SocketAddr)> {
        debug_assert!(self.ready.is_empty() && self.owners.is_empty());
        let mut endpoints = Vec::new();
        while self.ready.len() < LIMIT - 1 {
            let Some(packet) = poll() else { break };
            let endpoint = (packet.1, packet.2);
            let slot = if endpoint == (src, dst) {
                0
            } else {
                if endpoints.is_empty() {
                    endpoints.push((src, dst));
                }
                endpoints.iter().position(|&key| key == endpoint).unwrap_or_else(|| {
                    endpoints.push(endpoint);
                    endpoints.len() - 1
                })
            };
            self.ready.push_back((packet, slot));
        }
        endpoints
    }

    pub(super) fn checked(&mut self, owner: Option<Owner>) -> Option<Owner> {
        if !self.ready.is_empty() {
            self.owners.push(owner);
        }
        owner
    }

    pub(super) fn checked_batch(&mut self, owners: Vec<Option<Owner>>) -> Option<Owner> {
        self.owners = owners;
        self.owners.first().copied().flatten()
    }
}

#[cfg(all(test, target_os = "android"))]
#[test]
fn only_local_datagram_errors_preserve_the_socket() {
    let error = |code| meow_common::MeowError::Io(std::io::Error::from_raw_os_error(code));
    for code in [libc::EMSGSIZE, libc::ENOBUFS, libc::EINTR, libc::EAGAIN] {
        assert!(packet_error(true, &error(code)));
        assert!(!packet_error(false, &error(code)));
    }
    for code in [libc::ENETUNREACH, libc::EHOSTUNREACH, libc::EACCES, libc::EBADF] {
        assert!(!packet_error(true, &error(code)));
    }
}
