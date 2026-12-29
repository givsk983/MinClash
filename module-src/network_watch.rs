// Notifications only invalidate a snapshot. Never derive a route from one.
// A lost or malformed kernel datagram also requires a fresh snapshot.
pub(crate) fn invalidates(mut data: &[u8]) -> bool {
    loop {
        let Some(hdr) = data.get(..16) else { return true };
        let len = u32::from_ne_bytes(hdr[..4].try_into().unwrap()) as usize;
        let Some(body) = data.get(16..len) else { return true };
        match u16::from_ne_bytes([hdr[4], hdr[5]]) {
            4 | 16 | 17 | 20 | 21 | 32 | 33 => return true, // overrun, link, address, rule
            24 | 25 if body.len() < 12 || body[1] == 0 => return true, // default route
            _ => {}
        }
        let next = len.saturating_add(3) & !3;
        if next >= data.len() { return false; }
        data = &data[next..];
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
pub(crate) use native::*;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod native {
    use super::invalidates;
    use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
    use std::time::{Duration, Instant};

    // Linux UAPI sockaddr_nl and pollfd, libc on Android ARM64.
    #[repr(C)]
    #[derive(Default)]
    pub(crate) struct Address { pub family: u16, pub pad: u16, pub pid: u32, pub groups: u32 }
    #[repr(C)]
    pub(crate) struct Poll { pub fd: i32, pub events: i16, pub revents: i16 }
    unsafe extern "C" {
        fn socket(domain: i32, kind: i32, protocol: i32) -> i32;
        pub(crate) fn recvfrom(fd: i32, data: *mut u8, len: usize, flags: i32, from: *mut Address, size: *mut u32) -> isize;
        pub(crate) fn poll(fds: *mut Poll, n: usize, timeout: i32) -> i32;
    }

    pub(crate) fn route_socket() -> Option<OwnedFd> {
        // AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC | SOCK_NONBLOCK, NETLINK_ROUTE
        let raw = unsafe { socket(16, 3 | 0x80000 | 0x800, 0) };
        if raw < 0 { return None; }
        Some(unsafe { OwnedFd::from_raw_fd(raw) })
    }

    unsafe extern "C" {
        fn bind(fd: i32, addr: *const Address, size: u32) -> i32;
        fn syscall(number: std::ffi::c_long, ...) -> std::ffi::c_long;
    }

    fn subscribe() -> Option<OwnedFd> {
        // LINK, IPv4 and IPv6 IFADDR, ROUTE and RULE (RTNLGRP_IPV6_RULE = 19).
        let groups = 1 | 0x10 | 0x40 | 0x80 | 0x100 | 0x400 | (1 << 18);
        let addr = Address { family: 16, groups, ..Address::default() };
        let fd = route_socket()?;
        (unsafe { bind(fd.as_raw_fd(), &addr, size_of::<Address>() as u32) } == 0).then_some(fd)
    }

    pub(crate) struct Watch {
        network: Option<OwnedFd>,
        core: Option<OwnedFd>,
        deadline: Instant,
        dirty: bool,
        exited: bool,
    }

    impl Watch {
        pub(crate) fn network_only() -> Option<Self> {
            Some(Self { network: Some(subscribe()?), core: None, deadline: Instant::now(), dirty: false, exited: false })
        }

        pub(crate) fn new(pid: u32) -> Self {
            // __NR_pidfd_open on Android arm64. Unsupported kernels still
            // get the normal /proc identity check on each timed pass.
            let raw = if pid == 0 { -1 } else { unsafe { syscall(434, pid as i32, 0i32) } };
            let dirty = pid != 0 && raw < 0 && std::io::Error::last_os_error().raw_os_error() == Some(3);
            let core = (raw >= 0).then(|| unsafe { OwnedFd::from_raw_fd(raw as i32) });
            Self { network: None, core, deadline: Instant::now(), dirty, exited: dirty }
        }

        pub(crate) fn arm(&mut self, ms: u64) {
            if self.network.is_none() { self.network = subscribe(); }
            self.deadline = Instant::now() + Duration::from_millis(ms);
        }

        // Drain bursts together, but bound work even on a noisy interface.
        fn drain(&mut self, fd: i32) {
            let mut buf = [0u8; 16384];
            for _ in 0..64 {
                let mut src = Address::default();
                let mut size = size_of::<Address>() as u32;
                let n = unsafe { recvfrom(fd, buf.as_mut_ptr(), buf.len(), 0x20, &mut src, &mut size) };
                if n < 0 {
                    match std::io::Error::last_os_error().raw_os_error() {
                        Some(11) => return, // EAGAIN
                        Some(4) => continue,
                        Some(105) => self.dirty = true, // ENOBUFS
                        _ => { self.network = None; return; }
                    }
                } else if size == size_of::<Address>() as u32 && src.family == 16 && src.pid == 0 {
                    self.dirty |= n as usize > buf.len() || invalidates(&buf[..n as usize]);
                }
            }
            self.dirty = true;
        }

        fn poll_once(&mut self, timeout: i32) {
            let mut fds = [&self.network, &self.core].map(|fd| Poll {
                fd: fd.as_ref().map_or(-1, AsRawFd::as_raw_fd), events: 1, revents: 0,
            });
            let rc = unsafe { poll(fds.as_mut_ptr(), fds.len(), timeout) };
            if rc < 0 && std::io::Error::last_os_error().kind() != std::io::ErrorKind::Interrupted {
                self.network = None;
                self.core = None;
                std::thread::sleep(Duration::from_millis(timeout as u64));
                return;
            }
            if fds[1].revents & (1 | 16) != 0 { self.dirty = true; self.exited = true; }
            if fds[1].revents != 0 { self.core = None; }
            if fds[0].revents & (1 | 8) != 0 { self.drain(fds[0].fd); }
            if fds[0].revents & (16 | 32) != 0 { self.network = None; }
        }

        pub(crate) fn changed(&mut self) -> bool {
            self.poll_once(0);
            self.dirty
        }

        pub(crate) fn finish(&mut self, recheck: bool) -> u8 {
            if recheck {
                self.deadline = self.deadline.min(Instant::now() + Duration::from_millis(200));
            }
            while !self.dirty {
                let left = self.deadline.saturating_duration_since(Instant::now());
                if left.is_zero() { break; }
                self.poll_once(left.as_millis().max(1) as i32);
            }
            // Historical socket-request exit status: timer, network, process exit.
            let result = if self.exited { 3 } else if self.dirty { 2 } else { 0 };
            self.dirty = false;
            self.exited = false;
            result
        }
    }
}
