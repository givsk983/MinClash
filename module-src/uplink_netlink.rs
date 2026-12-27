//! Rtnetlink snapshots and dedicated TUN default routes. Each dump must finish before
//! anything is published. Unsupported layouts fall back to system ip as a unit.
#[path = "policy_rule.rs"]
mod policy;
use std::fmt::Write;
use std::net::{Ipv4Addr, Ipv6Addr};

const IPV4: u8 = 2;
const IPV6: u8 = 10;
const NEW_ROUTE: u16 = 24;
const NEW_RULE: u16 = 32;

fn word(bytes: &[u8]) -> Option<u32> {
    Some(u32::from_ne_bytes(bytes.try_into().ok()?))
}

fn half(bytes: &[u8]) -> u16 {
    u16::from_ne_bytes([bytes[0], bytes[1]])
}

fn attributes(mut data: &[u8], mut visit: impl FnMut(u16, &[u8]) -> Option<()>) -> Option<()> {
    while !data.is_empty() {
        let hdr = data.get(..4)?;
        let len = usize::from(half(hdr));
        visit(half(&hdr[2..]), data.get(4..len)?)?;
        data = data.get((len + 3) & !3..)?;
    }
    Some(())
}

fn table_name(id: u32) -> String {
    match id {
        254 => "main".into(),
        255 => "local".into(),
        253 => "default".into(),
        _ => id.to_string(),
    }
}

// Android ip uses netd's aliases. Preserve the same signature across a
// transient dump failure, even when multiple tables share an interface.
fn normalize(dumps: &mut [String; 4], aliases: &str) {
    let mut names = std::collections::HashMap::new();
    for line in aliases.lines() {
        let mut fields = line.split_ascii_whitespace();
        if let (Some(id), Some(name)) = (fields.next(), fields.next()) {
            if id.parse::<u32>().is_ok() && !name.starts_with('#') {
                names.insert(id, name);
            }
        }
    }
    for dump in dumps {
        let mut normalized = String::new();
        for line in dump.lines() {
            let mut previous = "";
            for token in line.split_ascii_whitespace() {
                if !previous.is_empty() { normalized.push(' '); }
                normalized.push_str(if matches!(previous, "table" | "lookup") {
                    names.get(token).copied().unwrap_or(token)
                } else { token });
                previous = token;
            }
            normalized.push('\n');
        }
        *dump = normalized;
    }
}

fn route(data: &[u8], out: &mut String, device: &mut impl FnMut(u32) -> Option<String>) -> Option<()> {
    let hdr = data.get(..12)?;
    // Only unicast defaults. Exclude cloned cache entries and linkdown.
    if hdr[1] != 0 || hdr[7] != 1 || word(&hdr[8..])? & 0x210 != 0 {
        return Some(());
    }
    let mut table = u32::from(hdr[4]);
    let mut index = None;
    let mut gateway = String::new();
    attributes(&data[12..], |kind, value| {
        match kind {
            4 => index = Some(word(value)?), // RTA_OIF
            5 => gateway = match hdr[0] {
                IPV4 => Ipv4Addr::from(<[u8; 4]>::try_from(value).ok()?).to_string(),
                IPV6 => Ipv6Addr::from(<[u8; 16]>::try_from(value).ok()?).to_string(),
                _ => return None,
            },
            15 => table = word(value)?,
            9 | 18 | 30 => return None, // multipath, via, nexthop object
            _ => {}
        }
        Some(())
    })?;
    let dev = device(index?)?;
    if dev.is_empty() || dev.bytes().any(|b| b.is_ascii_whitespace()) { return None; }
    write!(out, "default dev {dev} table {}", table_name(table)).ok()?;
    if !gateway.is_empty() { write!(out, " via {gateway}").ok()?; }
    out.push('\n');
    Some(())
}

// Evidence for the ordinary, non-game capture layout in module-trial.sh.
// An incomplete or ambiguous set never authorizes skipping an active check.
#[derive(Default)]
struct TunRules {
    verified: u8,
    conflict: bool,
}

impl TunRules {
    fn observe(&mut self, priority: u32, valid: bool) {
        let bit = match priority {
            8800 => 1,
            8801 => 2,
            8810 => 4,
            8802..=8809 => 8,
            _ => return,
        };
        self.conflict |= !valid || self.verified & bit != 0;
        self.verified |= bit;
    }

    fn complete(&self) -> bool {
        !self.conflict && self.verified == 7
    }
}

fn rule(data: &[u8], out: &mut String, tun: &mut TunRules) -> Option<()> {
    let hdr = data.get(..12)?;
    let plain = hdr[1..4] == [0; 3] && word(&hdr[8..])? & !1 == 0;
    let mut table = u32::from(hdr[4]);
    let (mut mark, mut mask, mut loopback, mut scoped) = (0, 0, false, false);
    let (mut priority, mut jump, mut has_input) = (0, None, false);
    attributes(&data[12..], |kind, value| {
        match kind {
            3 => { has_input = true; loopback = value == b"lo\0"; }
            4 => jump = Some(word(value)?),
            6 => priority = word(value)?,
            18 | 21 => {} // padding, protocol
            10 => mark = word(value)?,
            13 | 14 if word(value)? == u32::MAX => {} // no suppression
            15 => table = word(value)?,
            16 => mask = word(value)?,
            1 | 2 | 11..=14 | 17 | 19 | 20 | 22..=24 => scoped = true,
            _ => return None,
        }
        Some(())
    })?;
    tun.observe(priority, plain && !scoped && match priority {
        8800 => hdr[7] == 2 && jump == Some(8810) && !has_input &&
            mark == 0x1000000 && mask == 0x1000000,
        8801 => hdr[7] == 1 && loopback && table == 20882 && mask == 0 && mark == 0 && jump.is_none(),
        8810 => hdr[7] == 3 && !has_input && mask == 0 && mark == 0 && jump.is_none(),
        _ => false,
    });
    // Android's per-UID rules never select the system-wide default.
    if !plain || !loopback || scoped || jump.is_some() || mask & 0xffff != 0xffff { return Some(()); }
    let action = match hdr[7] {
        1 => format!("lookup {}", table_name(table)),
        6 => "blackhole".into(),
        7 => "unreachable".into(),
        8 => "prohibit".into(),
        _ => return Some(()),
    };
    writeln!(out, "0: from all fwmark {mark:#x}/{mask:#x} iif lo {action}").ok()
}

fn packet(data: &[u8], seq: u32, kind: u16, family: u8, out: &mut String, tun: &mut TunRules,
          device: &mut impl FnMut(u32) -> Option<String>) -> Option<bool> {
    walk(data, seq, kind, family, |payload| match kind {
        NEW_ROUTE => route(payload, out, device),
        NEW_RULE => rule(payload, out, tun),
        _ => None,
    })
}

fn walk(mut data: &[u8], seq: u32, kind: u16, family: u8,
        mut visit: impl FnMut(&[u8]) -> Option<()>) -> Option<bool> {
    while !data.is_empty() {
        let hdr = data.get(..16)?;
        let len = word(&hdr[..4])? as usize;
        let payload = data.get(16..len)?;
        // NLM_F_DUMP_INTR: the table changed while being dumped.
        if word(&hdr[8..12])? != seq || half(&hdr[6..]) & 0x10 != 0 { return None; }
        data = data.get((len.checked_add(3)?) & !3..)?;
        match half(&hdr[4..]) {
            3 if data.is_empty() && (payload.is_empty() || word(payload.get(..4)?)? == 0) =>
                return Some(true),
            msg if msg == kind && payload.first() == Some(&family) => visit(payload)?,
            _ => return None, // includes NLMSG_ERROR and NLMSG_OVERRUN
        }
    }
    Some(false)
}

// Notifications only invalidate a snapshot. Never derive a route from one.
// A lost or malformed kernel datagram also requires a fresh snapshot.
fn invalidates(mut data: &[u8]) -> bool {
    loop {
        let Some(hdr) = data.get(..16) else { return true };
        let len = word(&hdr[..4]).unwrap() as usize;
        let Some(body) = data.get(16..len) else { return true };
        match half(&hdr[4..]) {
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
pub(super) use socket::{Watch, write_default, write_policy, write_batch, downstreams};

// Match Android's tethering policy against the non-default LAN routes in
// local_network (97). Neither a policy alone nor an upstream default is a LAN.
#[derive(Default)]
struct Downstreams {
    inputs: std::collections::BTreeSet<String>,
    lans: std::collections::BTreeSet<String>,
}

impl Downstreams {
    fn observe(&mut self, kind: u16, data: &[u8], device: &mut impl FnMut(u32) -> Option<String>) -> Option<()> {
        let hdr = data.get(..12)?;
        let flags = word(&hdr[8..])?;
        match kind {
            NEW_RULE => {
                if flags & (2 | 8) != 0 { return Some(()); } // inverted or detached
                let mut priority = 0;
                let mut dev = None;
                attributes(&data[12..], |key, val| {
                    match key {
                        3 => dev = Some(std::str::from_utf8(val.strip_suffix(&[0])?).ok()?.to_owned()),
                        6 => priority = word(val)?,
                        _ => {}
                    }
                    Some(())
                })?;
                if let Some(name) = dev {
                    if priority >= 10000 && super::hotspot::valid_device(&name, "minclash0") {
                        self.inputs.insert(name);
                    }
                }
            }
            NEW_ROUTE => {
                if hdr[1] == 0 || flags & 0x200 != 0 { return Some(()); }
                let mut table = u32::from(hdr[4]);
                let mut index = None;
                let mut indirect = false;
                attributes(&data[12..], |key, val| {
                    match key {
                        4 => index = Some(word(val)?),
                        15 => table = word(val)?,
                        9 | 30 => indirect = true,
                        _ => {}
                    }
                    Some(())
                })?;
                if table == 97 {
                    if indirect { return None; }
                    if let Some(index) = index { self.lans.insert(device(index)?); }
                }
            }
            _ => return None,
        }
        Some(())
    }

    fn list(self) -> String {
        self.inputs.intersection(&self.lans).map(String::as_str).collect::<Vec<_>>().join("\n")
    }
}

// Only create missing defaults. Never replace a conflicting route or
// delete IPv4 when the IPv6 uplink disappears.
fn default_request(family: &str, action: &str, index: u32) -> Option<[u8; 44]> {
    if index == 0 { return None; }
    let (af, kind, flags) = match (family, action) {
        ("-4", "add") => (IPV4, NEW_ROUTE, 0x605u16), // REQUEST | ACK | CREATE | EXCL
        ("-6", "add") => (IPV6, NEW_ROUTE, 0x605),
        ("-6", "del") => (IPV6, NEW_ROUTE + 1, 5),
        _ => return None,
    };
    let mut msg = [0u8; 44];
    msg[..4].copy_from_slice(&44u32.to_ne_bytes());
    msg[4..6].copy_from_slice(&kind.to_ne_bytes());
    msg[6..8].copy_from_slice(&flags.to_ne_bytes());
    msg[8..12].copy_from_slice(&1u32.to_ne_bytes());
    msg[16] = af;
    // RT_TABLE_UNSPEC + RTA_TABLE, RTPROT_BOOT, link scope for IPv4.
    msg[21] = if action == "add" { 3 } else { 0 };
    msg[22] = if af == IPV4 { 253 } else { 0 };
    msg[23] = 1;
    for (attr, (kind, value)) in msg[28..].chunks_exact_mut(8).zip([(15u16, 20882), (4, index)]) {
        attr[..2].copy_from_slice(&8u16.to_ne_bytes());
        attr[2..4].copy_from_slice(&kind.to_ne_bytes());
        attr[4..].copy_from_slice(&value.to_ne_bytes());
    }
    Some(msg)
}

fn acknowledged(packet: &[u8], request: &[u8]) -> bool {
    packet.len() >= 36 && word(&packet[..4]) == Some(packet.len() as u32)
        && half(&packet[4..]) == 2 && packet[8..12] == request[8..12]
        && word(&packet[16..20]) == Some(0) && packet[20..32] == request[..12]
}

#[cfg(any(target_os = "android", target_os = "linux"))]
mod socket {
    use super::*;
    use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
    use std::time::{Duration, Instant};

    // Linux UAPI sockaddr_nl and pollfd, libc on Android ARM64.
    #[repr(C)]
    #[derive(Default)]
    struct Address { family: u16, pad: u16, pid: u32, groups: u32 }
    #[repr(C)]
    struct Poll { fd: i32, events: i16, revents: i16 }
    unsafe extern "C" {
        fn socket(domain: i32, kind: i32, protocol: i32) -> i32;
        fn sendto(fd: i32, data: *const u8, len: usize, flags: i32, to: *const Address, size: u32) -> isize;
        fn recvfrom(fd: i32, data: *mut u8, len: usize, flags: i32, from: *mut Address, size: *mut u32) -> isize;
        fn poll(fds: *mut Poll, n: usize, timeout: i32) -> i32;
        fn if_indextoname(index: u32, name: *mut u8) -> *mut u8;
        fn if_nametoindex(name: *const std::ffi::c_char) -> u32;
    }

    pub(crate) fn write_default(family: &str, action: &str) -> Option<String> {
        let index = unsafe { if_nametoindex(c"minclash0".as_ptr()) };
        let msg = default_request(family, action, index)?;
        submit(&msg)
    }

    pub(crate) fn write_policy(family: &str, op: &str, args: &[&str]) -> Option<String> {
        let rule = policy::Rule::parse(family, args)?;
        let msg = rule.request(op)?;
        if op == "del" {
            let Some(socket) = route_socket() else { return Some("unsupported".into()) };
            let mut found = false;
            dump(socket.as_raw_fd(), &mut vec![0; 65536], Instant::now() + Duration::from_millis(150),
                1, NEW_RULE, msg[16], |data| walk(data, 1, NEW_RULE, msg[16],
                    |body| rule.inspect(&policy::Rule::decode(body)?, &mut found)))?;
            if !found { return Some("absent".into()); }
        }
        submit(&msg)
    }

    pub(crate) fn write_batch(args: &[&str]) -> Option<String> {
        let (op, rules) = policy::batch(args)?;
        if rules.is_empty() { return Some("applied".into()); }
        let Some(socket) = route_socket() else { return Some("unsupported".into()) };
        let fd = socket.as_raw_fd();
        let mut messages = rules.iter().map(|r| r.request(op)).collect::<Option<Vec<_>>>()?;
        let mut present = vec![op == "add"; messages.len()];
        if op == "del" {
            // One complete read per affected family. A failed or ambiguous
            // preflight must not leave half of the exemptions removed.
            let mut buf = vec![0; 65536];
            for (seq, family) in [(1, IPV4), (2, IPV6)] {
                if !messages.iter().any(|msg| msg[16] == family) { continue; }
                dump(fd, &mut buf, Instant::now() + Duration::from_millis(150),
                    seq, NEW_RULE, family, |data| walk(data, seq, NEW_RULE, family, |body| {
                        let seen = policy::Rule::decode(body)?;
                        for (rule, found) in rules.iter().zip(&mut present) {
                            rule.inspect(&seen, found)?;
                        }
                        Some(())
                    }))?;
            }
        }
        // Reuse a single socket but require each ACK before installing the
        // next dependent rule. Never replay a partial batch through ip.
        let mut submitted = false;
        for (i, msg) in messages.iter_mut().enumerate() {
            if !present[i] { continue; }
            msg[8..12].copy_from_slice(&(i as u32 + 3).to_ne_bytes());
            if !send_checked(fd, msg)? {
                return (!submitted).then(|| "unsupported".into());
            }
            submitted = true;
        }
        Some("applied".into())
    }

    fn submit(msg: &[u8]) -> Option<String> {
        let Some(socket) = route_socket() else { return Some("unsupported".into()) };
        Some(if send_checked(socket.as_raw_fd(), msg)? { "applied" } else { "unsupported" }.into())
    }

    fn send_checked(fd: i32, msg: &[u8]) -> Option<bool> {
        let kernel = Address { family: 16, ..Address::default() };
        let size = size_of::<Address>() as u32;
        let sent = unsafe { sendto(fd, msg.as_ptr(), msg.len(), 0, &kernel, size) };
        if sent < 0 { return Some(false); }
        if sent != msg.len() as isize { return None; }
        // Once sent, never replay an uncertain write through another backend.
        let mut ready = Poll { fd, events: 1, revents: 0 };
        if unsafe { poll(&mut ready, 1, 150) } != 1 || ready.revents != 1 { return None; }
        let mut sender = Address::default();
        let mut len = size;
        let mut buf = [0; 512];
        let n = unsafe { recvfrom(fd, buf.as_mut_ptr(), buf.len(), 0x20, &mut sender, &mut len) };
        if n <= 0 || len != size || sender.family != 16 || sender.pid != 0 { return None; }
        acknowledged(buf.get(..n as usize)?, msg).then_some(true)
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
    }

    impl Watch {
        pub(crate) fn network_only() -> Option<Self> {
            Some(Self { network: Some(subscribe()?), core: None, deadline: Instant::now(), dirty: false })
        }

        pub(crate) fn new(pid: u32) -> Self {
            // __NR_pidfd_open on Android arm64. Unsupported kernels still
            // get the normal /proc identity check on each timed pass.
            let raw = unsafe { syscall(434, pid as i32, 0i32) };
            let dirty = raw < 0 && std::io::Error::last_os_error().raw_os_error() == Some(3);
            let core = (raw >= 0).then(|| unsafe { OwnedFd::from_raw_fd(raw as i32) });
            Self { network: None, core, deadline: Instant::now(), dirty }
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
            if fds[1].revents & (1 | 16) != 0 { self.dirty = true; }
            if fds[1].revents != 0 { self.core = None; }
            if fds[0].revents & (1 | 8) != 0 { self.drain(fds[0].fd); }
            if fds[0].revents & (16 | 32) != 0 { self.network = None; }
        }

        pub(crate) fn changed(&mut self) -> bool {
            self.poll_once(0);
            self.dirty
        }

        pub(crate) fn finish(&mut self, recheck: bool) {
            if recheck {
                self.deadline = self.deadline.min(Instant::now() + Duration::from_millis(200));
            }
            while !self.dirty {
                let left = self.deadline.saturating_duration_since(Instant::now());
                if left.is_zero() { break; }
                self.poll_once(left.as_millis().max(1) as i32);
            }
            self.dirty = false;
        }
    }

    fn device(index: u32) -> Option<String> {
        let mut name = [0; 16]; // IF_NAMESIZE
        if unsafe { if_indextoname(index, name.as_mut_ptr()) }.is_null() { return None; }
        let end = name.iter().position(|b| *b == 0)?;
        std::str::from_utf8(&name[..end]).ok().map(str::to_owned)
    }

    fn route_socket() -> Option<OwnedFd> {
        // AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC | SOCK_NONBLOCK, NETLINK_ROUTE
        let raw = unsafe { socket(16, 3 | 0x80000 | 0x800, 0) };
        if raw < 0 { return None; }
        Some(unsafe { OwnedFd::from_raw_fd(raw) })
    }

    pub(crate) fn downstreams() -> Option<String> {
        let mut result = Downstreams::default();
        capture_all(|_, data, seq, kind, family| {
            walk(data, seq, kind, family, |body| result.observe(kind, body, &mut device))
        })?;
        Some(result.list())
    }

    pub(super) fn capture() -> Option<([String; 4], [TunRules; 2])> {
        let mut dumps = <[String; 4]>::default();
        let mut rules = <[TunRules; 2]>::default();
        capture_all(|i, data, seq, kind, family|
            packet(data, seq, kind, family, &mut dumps[i], &mut rules[i % 2], &mut device))?;
        Some((dumps, rules))
    }

    fn capture_all(mut visit: impl FnMut(usize, &[u8], u32, u16, u8) -> Option<bool>) -> Option<()> {
        let socket = route_socket()?;
        let fd = socket.as_raw_fd();
        let mut buf = vec![0u8; 65536];
        let deadline = Instant::now() + Duration::from_millis(150);
        for i in 0..4 {
            let family = if i % 2 == 0 { IPV4 } else { IPV6 };
            let kind = if i < 2 { NEW_ROUTE } else { NEW_RULE };
            let seq = i as u32 + 1;
            dump(fd, &mut buf, deadline, seq, kind, family, |data|
                visit(i, data, seq, kind, family))?;
        }
        Some(())
    }

    fn dump(fd: i32, buf: &mut [u8], deadline: Instant, seq: u32, kind: u16, family: u8,
            mut consume: impl FnMut(&[u8]) -> Option<bool>) -> Option<()> {
        let kernel = Address { family: 16, ..Address::default() };
        let size = size_of::<Address>() as u32;
        let mut request = [0u8; 28];
        request[..4].copy_from_slice(&28u32.to_ne_bytes());
        request[4..6].copy_from_slice(&(kind + 2).to_ne_bytes()); // RTM_GET*
        request[6..8].copy_from_slice(&0x301u16.to_ne_bytes()); // REQUEST | DUMP
        request[8..12].copy_from_slice(&seq.to_ne_bytes());
        request[16] = family;
        if unsafe { sendto(fd, request.as_ptr(), request.len(), 0, &kernel, size) } != 28 {
            return None;
        }
        loop {
            let left = deadline.checked_duration_since(Instant::now())?;
            let mut pfd = Poll { fd, events: 1, revents: 0 };
            if unsafe { poll(&mut pfd, 1, left.as_millis() as i32) } != 1 || pfd.revents != 1 {
                return None;
            }
            let mut sender = Address::default();
            let mut addrlen = size;
            // MSG_TRUNC returns the original length, so a short buffer fails closed.
            let count = unsafe {
                recvfrom(fd, buf.as_mut_ptr(), buf.len(), 0x20, &mut sender, &mut addrlen)
            };
            if count <= 0 || addrlen != size || sender.family != 16 || sender.pid != 0 {
                return None;
            }
            if consume(buf.get(..count as usize)?)? { return Some(()); }
        }
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
pub(super) fn read(tun: &str, table: &str) -> Option<(String, bool)> {
    let (mut dumps, rules) = socket::capture()?;
    let installed = tun == "minclash0" && table == "20882" && rules.iter().all(TunRules::complete)
        && dumps[..2].iter().all(|routes| routes.lines().any(|l| l == "default dev minclash0 table 20882"));
    if let Ok(names) = std::fs::read_to_string("/data/misc/net/rt_tables") {
        normalize(&mut dumps, &names);
    }
    let [a, b, c, d] = dumps;
    let view = super::snapshot(tun, table, [&a, &b, &c, &d]);
    let healthy = installed && view.lines().any(|l| l.starts_with("-6 "))
        && view.lines().any(|l| l.starts_with("-4 "))
        && std::fs::read_to_string("/sys/class/net/minclash0/flags").ok()
            .and_then(|s| u32::from_str_radix(s.trim().strip_prefix("0x")?, 16).ok())
            .is_some_and(|flags| flags & 1 != 0);
    Some((view, healthy))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn downstream_requires_attached_policy_and_lan_on_table_97() {
        let mut policy = vec![0; 12];
        attr(&mut policy, 3, b"ap0\0");
        attr(&mut policy, 6, &21000u32.to_ne_bytes());
        let mut route = vec![0; 12];
        attr(&mut route, 4, &7u32.to_ne_bytes());
        let mut name = |i| (i == 7).then(|| "ap0".to_owned());
        for (flags, prefix, table, expected) in [(0u32, 24, 97, "ap0"), (2, 24, 97, ""),
            (8, 24, 97, ""), (0, 0, 97, ""), (0, 24, 98, "")] {
            let mut view = Downstreams::default();
            policy[8..12].copy_from_slice(&flags.to_ne_bytes());
            route[1] = prefix;
            route[4] = table;
            view.observe(NEW_RULE, &policy, &mut name).unwrap();
            view.observe(NEW_ROUTE, &route, &mut name).unwrap();
            assert_eq!(view.list(), expected);
        }
        attr(&mut route, 15, &97u32.to_ne_bytes());
        let mut view = Downstreams::default();
        view.observe(NEW_RULE, &policy, &mut name).unwrap();
        view.observe(NEW_ROUTE, &route, &mut name).unwrap();
        assert_eq!(view.list(), "ap0");
    }

    #[test]
    fn scoped_default_writes_require_matching_success_ack() {
        assert!(default_request("-4", "del", 7).is_none());
        assert!(default_request("-6", "replace", 7).is_none());
        assert!(default_request("-6", "add", 0).is_none());
        let msg = default_request("-4", "add", 7).unwrap();
        assert_eq!(word(&msg[32..36]), Some(20882));
        assert_eq!(word(&msg[40..]), Some(7));
        assert_eq!(half(&msg[6..]), 0x605);
        let mut ack = message(2, &[&[0; 4][..], &msg[..16]].concat());
        assert!(acknowledged(&ack, &msg));
        assert!(!acknowledged(&ack[..35], &msg));
        ack[16] = 1;
        assert!(!acknowledged(&ack, &msg));
        ack[16] = 0;
        ack[8] = 2;
        assert!(!acknowledged(&ack, &msg));
    }

    #[test]
    fn network_notifications_only_wake_for_relevant_changes() {
        for kind in [4, 16, 17, 20, 21, 32, 33] {
            assert!(invalidates(&message(kind, &[])));
        }
        for family in [IPV4, IPV6] {
            let mut route = [0; 12];
            route[0] = family;
            for kind in [24, 25] {
                route[1] = 0;
                let default = message(kind, &route);
                assert!(invalidates(&default));
                route[1] = 24;
                let mut batch = message(kind, &route);
                assert!(!invalidates(&batch));
                batch.extend_from_slice(&default);
                assert!(invalidates(&batch));
            }
        }
    }

    #[test]
    fn incomplete_notifications_force_resampling() {
        let full = message(24, &[0; 12]);
        for n in 0..full.len() {
            assert!(invalidates(&full[..n]));
        }
        for len in [0u32, 15, u32::MAX] {
            let mut broken = full.clone();
            broken[..4].copy_from_slice(&len.to_ne_bytes());
            assert!(invalidates(&broken));
        }
    }

    fn attr(buf: &mut Vec<u8>, kind: u16, value: &[u8]) {
        buf.extend_from_slice(&(4 + value.len() as u16).to_ne_bytes());
        buf.extend_from_slice(&kind.to_ne_bytes());
        buf.extend_from_slice(value);
        buf.resize(buf.len().next_multiple_of(4), 0);
    }

    fn message(kind: u16, data: &[u8]) -> Vec<u8> {
        let mut v = vec![0; 16];
        v[..4].copy_from_slice(&(data.len() as u32 + 16).to_ne_bytes());
        v[4..6].copy_from_slice(&kind.to_ne_bytes());
        v[8..12].copy_from_slice(&1u32.to_ne_bytes());
        v.extend_from_slice(data);
        v
    }

    fn default_route() -> Vec<u8> {
        let mut data = vec![IPV4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0];
        attr(&mut data, 4, &8u32.to_ne_bytes());
        attr(&mut data, 5, &[192, 0, 2, 1]);
        attr(&mut data, 15, &1016u32.to_ne_bytes());
        data
    }

    fn policy(action: u8) -> Vec<u8> {
        let mut data = vec![IPV4, 0, 0, 0, 0, 0, 0, action, 0, 0, 0, 0];
        attr(&mut data, 3, b"lo\0");
        attr(&mut data, 15, &1016u32.to_ne_bytes());
        attr(&mut data, 16, &65535u32.to_ne_bytes());
        data
    }

    #[test]
    fn multipart_alias_and_policy() {
        let mut output = String::new();
        let mut device = |i| (i == 8).then(|| "wlan0".to_owned());
        let raw = message(NEW_ROUTE, &default_route());
        assert_eq!(packet(&raw, 1, NEW_ROUTE, IPV4, &mut output, &mut TunRules::default(), &mut device), Some(false));
        let done = message(3, &[0; 4]);
        assert_eq!(packet(&done, 1, NEW_ROUTE, IPV4, &mut output, &mut TunRules::default(), &mut device), Some(true));
        let mut rules = String::new();
        let mut uid = policy(7);
        attr(&mut uid, 20, &[1; 8]);
        rule(&uid, &mut rules, &mut TunRules::default()).unwrap();
        assert!(rules.is_empty());
        rule(&policy(1), &mut rules, &mut TunRules::default()).unwrap();
        let mut dumps = [output, String::new(), rules, String::new()];
        normalize(&mut dumps, "# android\n1016 wlan0\n");
        let view = super::super::snapshot("tun", "20882", [&dumps[0], "", &dumps[2], ""]);
        assert_eq!(view, "-4 wlan0 192.0.2.1 wlan0\ndefault-rule -4 0x0/0xffff wlan0\n");
        for action in [6, 7, 8] {
            let mut deny = String::new();
            rule(&policy(action), &mut deny, &mut TunRules::default()).unwrap();
            deny.push_str(&dumps[2]);
            assert!(super::super::snapshot("tun", "20882", [&dumps[0], "", &deny, ""]).is_empty());
        }
    }

    #[test]
    fn no_partial_success() {
        let parse = |data: &[u8]| packet(data, 1, NEW_ROUTE, IPV4,
            &mut String::new(), &mut TunRules::default(), &mut |_| Some("eth0".into()));
        let mut raw = message(NEW_ROUTE, &default_route());
        for end in 1..raw.len() { assert_eq!(parse(&raw[..end]), None); }
        raw[6] = 16;
        assert_eq!(parse(&raw), None);
        raw[6] = 0;
        raw[8] = 2;
        assert_eq!(parse(&raw), None);
        assert_eq!(parse(&message(2, &[0; 4])), None);
        assert_eq!(parse(&message(3, &[255; 4])), None);
        let mut route = default_route();
        attr(&mut route, 9, &[0; 8]);
        assert_eq!(parse(&message(NEW_ROUTE, &route)), None);
        route[12] = 0;
        assert_eq!(parse(&message(NEW_ROUTE, &route)), None);
    }

    #[test]
    fn verified_tun_requires_exact_unambiguous_rules() {
        fn layout(priority: u32) -> Vec<u8> {
            let mut raw = vec![IPV4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
            attr(&mut raw, 6, &priority.to_ne_bytes());
            match priority {
                8800 => {
                    raw[7] = 2;
                    attr(&mut raw, 4, &8810u32.to_ne_bytes());
                    for kind in [10, 16] { attr(&mut raw, kind, &0x1000000u32.to_ne_bytes()); }
                }
                8801 => {
                    raw[7] = 1;
                    attr(&mut raw, 3, b"lo\0");
                    attr(&mut raw, 15, &20882u32.to_ne_bytes());
                }
                _ => raw[7] = 3,
            }
            raw
        }
        for bad in [0, 8800, 8801, 8810] {
            let mut check = TunRules::default();
            for priority in [8800, 8801, 8810] {
                assert!(!check.complete());
                let mut raw = layout(priority);
                if priority == bad { attr(&mut raw, 20, &[1; 8]); }
                rule(&raw, &mut String::new(), &mut check).unwrap();
            }
            assert_eq!(check.complete(), bad == 0);
            rule(&layout(8801), &mut String::new(), &mut check).unwrap();
            assert!(!check.complete());
        }
    }

    #[test]
    fn ipv6_gateway_and_linkdown() {
        let mut data = vec![IPV6, 0, 0, 0, 254, 0, 0, 1, 16, 0, 0, 0];
        attr(&mut data, 4, &3u32.to_ne_bytes());
        attr(&mut data, 5, &"fe80::1".parse::<Ipv6Addr>().unwrap().octets());
        let mut out = String::new();
        let mut dev = |_| Some("eth0".into());
        route(&data, &mut out, &mut dev).unwrap();
        assert_eq!(out, "");
        data[8] = 0;
        route(&data, &mut out, &mut dev).unwrap();
        assert_eq!(out, "default dev eth0 table main via fe80::1\n");
    }
}
