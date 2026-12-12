//! Only share a socket-table lookup with datagrams already queued before it starts.
//! Never wait for another datagram or carry an owner across reads of the live socket.

use super::android_owner::Owner;
use super::udp::UdpPkt;
use std::collections::VecDeque;
use std::net::SocketAddr;

const LIMIT: usize = 32;

#[derive(Default)]
pub(super) struct Burst {
    ready: VecDeque<UdpPkt>,
    next_flow: Option<UdpPkt>,
    owner: Option<Owner>,
}

impl Burst {
    pub(super) fn pop(&mut self) -> Option<(UdpPkt, Option<Owner>)> {
        let packet = self.ready.pop_front()?;
        let owner = self.owner;
        if self.ready.is_empty() {
            self.owner = None;
        }
        Some((packet, owner))
    }

    pub(super) fn take_next_flow(&mut self) -> Option<UdpPkt> {
        self.next_flow.take()
    }

    pub(super) fn drain_ready(
        &mut self,
        src: SocketAddr,
        dst: SocketAddr,
        mut poll: impl FnMut() -> Option<UdpPkt>,
    ) {
        debug_assert!(self.ready.is_empty() && self.next_flow.is_none());
        while self.ready.len() < LIMIT - 1 {
            let Some(packet) = poll() else { break };
            if packet.1 != src || packet.2 != dst {
                self.next_flow = Some(packet);
                break;
            }
            self.ready.push_back(packet);
        }
    }

    pub(super) fn checked(&mut self, owner: Option<Owner>) {
        if !self.ready.is_empty() {
            self.owner = owner;
        }
    }
}
