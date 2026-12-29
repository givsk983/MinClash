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

fn eligible(list: &Owners, source: IpAddr, mark: u32, wifi: [bool; 2]) -> bool {
    let source = source.to_canonical();
    mark & MARK != 0 && wifi[source.is_ipv6() as usize] && list.get(&source) == Some(&Link::Cell)
}

#[cfg(any(target_os = "android", target_os = "linux"))]
pub(crate) use native::handoff;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod native {
    use super::*;
    use std::ffi::{CStr, c_char, c_long};
    use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
    use std::net::UdpSocket;
    use std::ptr::null_mut;

    #[repr(C)]
    struct Interface {
        next: *mut Interface, name: *const c_char, flags: u32, address: *const u8,
        mask: *const u8, dest: *const u8, data: *mut u8,
    }
    unsafe extern "C" {
        fn getifaddrs(first: *mut *mut Interface) -> i32;
        fn freeifaddrs(first: *mut Interface);
        fn setsockopt(fd: i32, level: i32, key: i32, val: *const u32, len: u32) -> i32;
        fn getsockopt(fd: i32, level: i32, key: i32, val: *mut u32, len: *mut u32) -> i32;
        fn getsockname(fd: i32, addr: *mut u8, len: *mut u32) -> i32;
        fn getpeername(fd: i32, addr: *mut u8, len: *mut u32) -> i32;
        fn shutdown(fd: i32, how: i32) -> i32;
        fn syscall(number: c_long, ...) -> c_long;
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

    pub(crate) fn handoff(core: &OwnedFd, pid: u32) -> Option<bool> {
        let list = owners()?;
        let wifi = [via_wifi(&list, "0.0.0.0:0", "1.1.1.1:443"),
                    via_wifi(&list, "[::]:0", "[2606:4700:4700::1111]:443")];
        if !wifi.contains(&true) { return Some(false); }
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
        Some(true)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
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
