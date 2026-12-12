// rustc --edition 2024 --test tests/udp_burst.rs
mod android_owner {
    #[derive(Clone, Copy, Debug, PartialEq)]
    pub struct Owner { pub uid: u32 }
}
mod udp {
    pub type UdpPkt = (Vec<u8>, std::net::SocketAddr, std::net::SocketAddr);
}
#[path = "../meow-patches/android_udp.rs"]
mod android_udp;
use android_owner::Owner;
use android_udp::Burst;
use std::collections::VecDeque;
use udp::UdpPkt;

fn packet(seq: u8, src: u16, dst: u16) -> UdpPkt {
    (vec![seq], ([10, 0, 0, 1], src).into(), ([192, 0, 2, 1], dst).into())
}

// Mirror the reader's ordering. Resolve only after draining immediately-ready packets.
fn receive(input: &mut VecDeque<UdpPkt>, burst: &mut Burst, lookups: &mut u32) -> Option<(u8, Option<Owner>)> {
    if let Some((packet, owner)) = burst.pop() {
        return Some((packet.0[0], owner));
    }
    let packet = burst.take_next_flow().or_else(|| input.pop_front())?;
    burst.drain_ready(packet.1, packet.2, || input.pop_front());
    *lookups += 1;
    let owner = (*lookups != 2).then_some(Owner { uid: *lookups });
    burst.checked(owner);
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
    for (seq, uid) in [Some(1), Some(1), None, Some(3), Some(4)].into_iter().enumerate() {
        assert_eq!(receive(&mut input, &mut burst, &mut lookups), Some((seq as u8, uid.map(|uid| Owner { uid }))));
    }
    assert_eq!(lookups, 4);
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
