// python3 build_rust_core.py --source-only && rustc --edition 2024 --test tests/udp_burst.rs
// Tests the fork's copy, extracted to build/meow-source.
mod android_owner {
    #[derive(Clone, Copy, Debug, PartialEq)]
    pub struct Owner { pub uid: u32 }
}
mod udp {
    pub type UdpPkt = (Vec<u8>, std::net::SocketAddr, std::net::SocketAddr);
}
#[path = "../build/meow-source/crates/meow-listener/src/tun/android_udp.rs"]
mod android_udp;
use android_owner::Owner;
use android_udp::Burst;
use std::collections::VecDeque;
use udp::UdpPkt;

#[test]
fn upload_headroom_is_bounded_and_only_for_ready_datagrams() {
    use std::sync::atomic::Ordering::Relaxed;
    use android_udp::{EXTRA, Uplink};

    let mut waiting = Uplink::default();
    assert!(waiting.admit(EXTRA + 1, 1200));
    assert!(!waiting.admit(EXTRA, 1200), "no extra backlog during dial or on a framed relay");
    waiting.direct.store(true, Relaxed);
    assert!(!waiting.admit(0, 1200));
    assert!(!waiting.admit(EXTRA, 1501));
    let mut active: Vec<_> = (0..16).map(|_| {
        let mut session = Uplink::default();
        session.direct.store(true, Relaxed);
        assert!(session.admit(EXTRA, 1500));
        assert!(session.admit(1, 1200), "multiple packets share one grant");
        session
    }).collect();
    assert!(!waiting.admit(EXTRA, 1200), "full budget drops rather than blocking unrelated traffic");
    // No subsequent upload on this session: the receiver alone frees the slot.
    active[0].grant.drained(EXTRA + 1);
    active[0].grant.drained(EXTRA + 1);
    assert!(waiting.admit(EXTRA, 1200));
    assert!(!active[0].admit(EXTRA, 1200));
    drop(waiting);
    assert!(active[0].admit(EXTRA, 1200), "teardown also releases the grant");
}

#[test]
fn only_a_confirmed_new_socket_replaces_the_relay() {
    let mut previous = None;
    assert!(!android_udp::replaced(&mut previous, None));
    assert!(!android_udp::replaced(&mut previous, Some(101)));
    assert!(!android_udp::replaced(&mut previous, Some(101)));
    assert!(!android_udp::replaced(&mut previous, None));
    assert!(android_udp::replaced(&mut previous, Some(102)));
}

fn packet(seq: u8, src: u16, dst: u16) -> UdpPkt {
    (vec![seq], ([10, 0, 0, 1], src).into(), ([192, 0, 2, 1], dst).into())
}

// Mirror the reader's ordering. Resolve only after draining immediately-ready packets.
fn receive(input: &mut VecDeque<UdpPkt>, burst: &mut Burst, lookups: &mut u32) -> Option<(u8, Option<Owner>)> {
    if let Some((packet, owner)) = burst.pop() {
        return Some((packet.0[0], owner));
    }
    let packet = input.pop_front()?;
    let endpoints = burst.drain_ready(packet.1, packet.2, || input.pop_front());
    *lookups += 1;
    let owner = if endpoints.is_empty() {
        burst.checked((*lookups != 2).then_some(Owner { uid: *lookups }))
    } else {
        burst.checked_batch(endpoints.iter().enumerate().map(|(slot, _)| {
            (slot != 1).then_some(Owner { uid: slot as u32 + 1 })
        }).collect())
    };
    Some((packet.0[0], owner))
}

#[test]
fn bounded_bursts_do_not_reuse_failed_or_old_owners() {
    let mut input = (0..96).map(|n| packet(n, 45000, 443)).collect();
    let mut burst = Burst::default();
    let mut lookups = 0;
    for seq in 0..96 {
        let expected = match seq {
            0..32 => Some(Owner { uid: 1 }),
            32..64 => None,
            _ => Some(Owner { uid: 3 }),
        };
        assert_eq!(receive(&mut input, &mut burst, &mut lookups), Some((seq, expected)));
    }
    assert_eq!(lookups, 3);
    assert_eq!(receive(&mut input, &mut burst, &mut lookups), None);
    input.push_back(packet(96, 45000, 443));
    assert_eq!(receive(&mut input, &mut burst, &mut lookups), Some((96, Some(Owner { uid: 4 }))));
}

#[test]
fn interleaved_flows_keep_order_and_do_not_borrow_ownership() {
    let mut burst = Burst::default();
    let mut lookups = 0;
    let mut input = VecDeque::from([
        packet(0, 1234, 443), packet(1, 1234, 443),
        packet(2, 1234, 53), packet(3, 9000, 53), packet(4, 1234, 443),
    ]);
    for (seq, uid) in [Some(1), Some(1), None, Some(3), Some(1)].into_iter().enumerate() {
        assert_eq!(receive(&mut input, &mut burst, &mut lookups), Some((seq as u8, uid.map(|uid| Owner { uid }))));
    }
    assert_eq!(lookups, 1);
}

#[test]
fn interleaved_batches_are_bounded_and_lookup_failure_clears_every_slot() {
    let mut burst = Burst::default();
    let mut input: VecDeque<_> = (0..64).map(|i| packet(i, 1000 + u16::from(i), 443)).collect();
    for start in [0, 32] {
        let first = input.pop_front().unwrap();
        let endpoints = burst.drain_ready(first.1, first.2, || input.pop_front());
        assert_eq!(endpoints.len(), 32);
        let valid = start == 0;
        let owners = if valid { vec![Some(Owner { uid: 7 }); 32] } else { Vec::new() };
        assert_eq!(burst.checked_batch(owners).is_some(), valid);
        for i in 1..32 {
            let (packet, owner) = burst.pop().unwrap();
            assert_eq!(packet.0[0], start + i);
            assert_eq!(owner.is_some(), valid);
        }
        assert!(burst.pop().is_none());
    }
}

#[test]
fn no_wait_or_cached_identity_when_the_queue_is_empty() {
    let mut burst = Burst::default();
    let mut lookups = 0;
    for n in 0..64 {
        let mut input = VecDeque::from([packet(n, 1234, 443)]);
        assert_eq!(receive(&mut input, &mut burst, &mut lookups).unwrap().0, n);
        assert_eq!(lookups, u32::from(n) + 1);
    }
}
