//! The supervisor owns one TUN. Publish each new index before bringing it up.
//! Snapshot at receive time, never pin a socket to the current physical network.
use std::sync::atomic::{AtomicU32, Ordering};

#[derive(Default)]
pub struct Ingress(AtomicU32);

pub static TUN: Ingress = Ingress(AtomicU32::new(0));

impl Ingress {
    pub fn publish(&self, index: u32) {
        assert_ne!(index, 0);
        self.0.store(index, Ordering::Release);
    }

    pub fn external(&self, index: u32) -> bool {
        index != 0 && index != self.0.load(Ordering::Acquire)
    }
}
