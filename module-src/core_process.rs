//! A handoff is per address family and requires unambiguous source ownership.
use std::net::IpAddr;
use std::collections::HashMap;

#[derive(PartialEq, Eq, Clone, Copy, Debug)]
enum Link { Wifi, Cell, Other }
type Owners = HashMap<IpAddr, Link>;

fn register(list: &mut Owners, addr: IpAddr, name: &[u8]) {
    let link = if name.starts_with(b"wlan") {
        Link::Wifi
    } else if ["rmnet", "ccmni", "pdp", "wwan"].iter().any(|s| name.starts_with(s.as_bytes())) {
        Link::Cell
    } else { Link::Other };
    list.entry(addr.to_canonical()).and_modify(|old| {
        if *old != link { *old = Link::Other; }
    }).or_insert(link);
}

const MARK: u32 = 0x1000000;

fn daemon_identity(record: &str, boot: &str, pid: u32, stat: &[u8]) -> bool {
    let fields: Vec<_> = record.split_ascii_whitespace().collect();
    let [id, stamp, saved, backend @ ..] = fields.as_slice() else { return false };
    matches!(backend, [] | ["go"] | ["rust"]) && *id == pid.to_string()
        && super::matches_core(&format!("{id} {stamp} {saved}"), boot, pid, stat)
}

fn eligible(list: &Owners, source: IpAddr, mark: u32, wifi: [bool; 2]) -> bool {
    let source = source.to_canonical();
    mark & MARK != 0 && wifi[source.is_ipv6() as usize] && list.get(&source) == Some(&Link::Cell)
}

#[cfg(any(target_os = "android", target_os = "linux"))]
pub(super) mod native {
    use super::*;
    use std::ffi::{CStr, c_char, c_long};
    use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
    use std::net::UdpSocket;
    use std::time::{Duration, Instant};
    use std::path::Path;
    use std::ptr::null_mut;

    #[repr(C)]
    struct Interface {
        next: *mut Interface, name: *const c_char, flags: u32, address: *const u8,
        mask: *const u8, dest: *const u8, data: *mut u8,
    }
    #[repr(C)]
    struct Poll { fd: i32, events: i16, revents: i16 }
    unsafe extern "C" {
        fn getifaddrs(first: *mut *mut Interface) -> i32;
        fn freeifaddrs(first: *mut Interface);
        fn setsockopt(fd: i32, level: i32, key: i32, val: *const u32, len: u32) -> i32;
        fn getsockopt(fd: i32, level: i32, key: i32, val: *mut u32, len: *mut u32) -> i32;
        fn getsockname(fd: i32, addr: *mut u8, len: *mut u32) -> i32;
        fn getpeername(fd: i32, addr: *mut u8, len: *mut u32) -> i32;
        fn shutdown(fd: i32, how: i32) -> i32;
        fn syscall(number: c_long, ...) -> c_long;
        fn poll(fds: *mut Poll, n: usize, timeout: i32) -> i32;
        fn inotify_init1(flags: i32) -> i32;
        fn inotify_add_watch(fd: i32, path: *const c_char, mask: u32) -> i32;
    }

    // The caller supplies a libc sockaddr for the indicated family.
    unsafe fn address(ptr: *const u8, len: u32) -> Option<IpAddr> {
        if ptr.is_null() || len < 2 { return None; }
        unsafe {
            match ptr.cast::<u16>().read_unaligned() {
                2 if len >= 16 => Some(ptr.add(4).cast::<[u8; 4]>().read_unaligned().into()),
                10 if len >= 28 => Some(ptr.add(8).cast::<[u8; 16]>().read_unaligned().into()),
                _ => None,
            }
        }
    }

    fn owners() -> Option<Owners> {
        let mut list = Owners::new();
        let mut head = null_mut();
        unsafe {
            if getifaddrs(&mut head) != 0 { return None; }
            let mut item = head;
            while !item.is_null() {
                let entry = &*item;
                if !entry.name.is_null() {
                    if let Some(ip) = address(entry.address, u32::MAX) {
                        register(&mut list, ip, CStr::from_ptr(entry.name).to_bytes());
                    }
                }
                item = entry.next;
            }
            freeifaddrs(head);
        }
        Some(list)
    }

    // UDP connect asks the kernel to choose a source without sending data.
    fn via_wifi(list: &Owners, bind: &str, target: &str) -> bool {
        let Ok(sock) = UdpSocket::bind(bind) else { return false };
        (unsafe { setsockopt(sock.as_raw_fd(), 1, 36, &MARK, 4) == 0 })
            && sock.connect(target).is_ok()
            && sock.local_addr().is_ok_and(|a| list.get(&a.ip()) == Some(&Link::Wifi))
    }

    fn marked_cell(fd: i32, list: &Owners, wifi: [bool; 2]) -> bool {
        let mut mark = 0;
        let mut len = 4;
        let mut addr = [0u8; 128];
        unsafe {
            if getsockopt(fd, 1, 36, &mut mark, &mut len) != 0 || len != 4 || mark & MARK == 0 {
                return false;
            }
            len = 128;
            if getpeername(fd, addr.as_mut_ptr(), &mut len) != 0 { return false; }
            len = 128;
            getsockname(fd, addr.as_mut_ptr(), &mut len) == 0 &&
                address(addr.as_ptr(), len).is_some_and(|ip| eligible(list, ip, mark, wifi))
        }
    }

    fn handoff(core: &OwnedFd, pid: u32) -> Option<()> {
        let list = owners()?;
        let wifi = [via_wifi(&list, "0.0.0.0:0", "1.1.1.1:443"),
                    via_wifi(&list, "[::]:0", "[2606:4700:4700::1111]:443")];
        if !wifi.contains(&true) { return Some(()); }
        for entry in std::fs::read_dir(format!("/proc/{pid}/fd")).ok()? {
            let n = entry.ok()?.file_name().to_str()?.parse::<i32>().ok()?;
            // Pin the descriptor before testing it, even if the core reuses n.
            let raw = unsafe { syscall(438, core.as_raw_fd(), n, 0i32) }; // pidfd_getfd
            if raw < 0 {
                if std::io::Error::last_os_error().raw_os_error() == Some(9) { continue; }
                return None;
            }
            let copy = unsafe { OwnedFd::from_raw_fd(raw as i32) };
            let fd = copy.as_raw_fd();
            if marked_cell(fd, &list, wifi) && unsafe { shutdown(fd, 2) } != 0 &&
                std::io::Error::last_os_error().raw_os_error() != Some(107) { return None; }
        }
        Some(())
    }

    fn wait_exit(fd: i32, seconds: u64) -> Option<bool> {
        let end = Instant::now() + Duration::from_secs(seconds);
        let mut item = Poll { fd, events: 1, revents: 0 };
        loop {
            let left = end.saturating_duration_since(Instant::now());
            if left.is_zero() { return Some(false); }
            let rc = unsafe { poll(&mut item, 1, left.as_millis().max(1) as i32) };
            if rc > 0 { return (item.revents & 17 != 0).then_some(true); }
            if rc < 0 && std::io::Error::last_os_error().kind() != std::io::ErrorKind::Interrupted {
                return None;
            }
        }
    }

    // save_pid renames a temporary file after acquiring daemon.lock. Watch
    // before reading to cover both already-published and concurrent renames.
    fn await_daemon(fd: i32, pid: u32, data: &str, boot: &str) -> Option<String> {
        use std::io::Read;
        let path = std::ffi::CString::new(data).ok()?;
        let raw = unsafe { inotify_init1(0x80000 | 0x800) }; // CLOEXEC | NONBLOCK
        if raw < 0 { return Some("unsupported".into()); }
        let mut events = unsafe { std::fs::File::from_raw_fd(raw) };
        if unsafe { inotify_add_watch(raw, path.as_ptr(), 0x80) } < 0 { // IN_MOVED_TO
            return Some("unsupported".into());
        }
        let end = Instant::now() + Duration::from_secs(2);
        let file = Path::new(data).join("daemon.pid");
        let mut buf = [0; 4096];
        loop {
            if let Ok(record) = std::fs::read_to_string(&file) {
                let stat = std::fs::read(format!("/proc/{pid}/stat")).ok()?;
                if daemon_identity(&record, boot, pid, &stat) { return Some("ready".into()); }
            }
            let left = end.saturating_duration_since(Instant::now());
            if left.is_zero() { return Some("timeout".into()); }
            let mut fds = [fd, raw].map(|fd| Poll { fd, events: 1, revents: 0 });
            let rc = unsafe { poll(fds.as_mut_ptr(), 2, left.as_millis().max(1) as i32) };
            if rc < 0 {
                if std::io::Error::last_os_error().kind() == std::io::ErrorKind::Interrupted { continue; }
                return Some("unsupported".into());
            }
            if fds[0].revents != 0 { return Some("gone".into()); }
            if fds[1].revents != 0 && !matches!(events.read(&mut buf), Ok(1..)) {
                return Some("unsupported".into());
            }
        }
    }

    fn stop(fd: i32, grace: u64) -> Option<&'static str> {
        for (signal, seconds) in [(15i32, grace), (9, 1)] {
            // pidfd_send_signal targets only the process validated at open.
            if unsafe { syscall(424, fd, signal, 0usize, 0i32) } != 0 {
                return match std::io::Error::last_os_error().raw_os_error() {
                    Some(3) => Some("gone"),
                    Some(38) if signal == 15 => Some("unsupported"),
                    _ => None,
                };
            }
            if wait_exit(fd, seconds)? { return Some(if signal == 15 { "stopped" } else { "forced" }); }
        }
        None
    }

    pub(crate) fn run(action: &str, id: &str, data: &str, boot: &str) -> Option<String> {
        let pid = id.parse::<u32>().ok().filter(|p| (2..=i32::MAX as u32).contains(p))?;
        let raw = unsafe { syscall(434, pid as i32, 0i32) };
        if raw < 0 {
            return match std::io::Error::last_os_error().raw_os_error() {
                Some(3) => Some("gone".into()),
                Some(38 | 1 | 13) => Some("unsupported".into()),
                _ => None,
            };
        }
        let process = unsafe { OwnedFd::from_raw_fd(raw as i32) };
        let fd = process.as_raw_fd();
        if action == "await-daemon" { return await_daemon(fd, pid, data, boot); }
        let daemon = action == "stop-daemon";
        let name = if daemon { "daemon.pid" } else { "core.pid" };
        let record = std::fs::read_to_string(Path::new(data).join(name)).ok()?;
        let stat = std::fs::read(format!("/proc/{pid}/stat")).ok()?;
        if daemon {
            if !daemon_identity(&record, boot, pid, &stat) { return None; }
            return stop(fd, 15).map(str::to_owned);
        }
        if !super::super::matches_core(&record, boot, pid, &stat) { return None; }
        match action {
            "stop-core" => stop(fd, 8).map(str::to_owned),
            "wifi-handoff" => { handoff(&process, pid)?; Some("checked".into()) }
            _ => None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn daemon_requires_matching_session_and_known_backend() {
        let stat = format!("42 (sh) S {} 77 0", "0 ".repeat(18));
        for record in ["42 77 boot", "42 77 boot go", "42 77 boot rust"] {
            assert!(daemon_identity(record, "boot", 42, stat.as_bytes()));
        }
        for record in ["42 77 boot other", "42 77 boot rust go", "42 78 boot rust",
                       "42 77 old rust", "43 77 boot rust"] {
            assert!(!daemon_identity(record, "boot", 42, stat.as_bytes()));
        }
    }
    #[test]
    fn wifi_must_work_for_the_same_family() {
        let mut list = Owners::new();
        let v4 = "10.0.0.7".parse().unwrap();
        let v6 = "2001:db8::7".parse().unwrap();
        register(&mut list, v4, b"rmnet_data0");
        register(&mut list, v6, b"ccmni0");
        assert!(eligible(&list, v4, MARK, [true, false]));
        assert!(!eligible(&list, v6, MARK, [true, false]));
        assert!(eligible(&list, v6, MARK, [false, true]));
        assert!(!eligible(&list, v4, MARK, [false, true]));
        assert!(!eligible(&list, v4, 0, [true, true]));
        let mapped = "::ffff:10.0.0.7".parse().unwrap();
        assert!(eligible(&list, mapped, MARK, [true, false]));
        register(&mut list, mapped, b"wlan0");
        assert!(!eligible(&list, v4, MARK, [true, true]));
    }
}
