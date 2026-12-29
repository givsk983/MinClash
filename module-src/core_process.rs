#[path = "wifi_handoff.rs"]
mod wifi_handoff;

fn daemon_identity(record: &str, boot: &str, pid: u32, stat: &[u8]) -> bool {
    let fields: Vec<_> = record.split_ascii_whitespace().collect();
    let [id, stamp, saved, backend @ ..] = fields.as_slice() else { return false };
    matches!(backend, [] | ["go"] | ["rust"]) && *id == pid.to_string()
        && super::matches_core(&format!("{id} {stamp} {saved}"), boot, pid, stat)
}

#[cfg(any(target_os = "android", target_os = "linux"))]
pub(super) mod native {
    use super::*;
    use std::ffi::{c_char, c_long};
    use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
    use std::time::{Duration, Instant};
    use std::path::Path;

    #[repr(C)]
    struct Poll { fd: i32, events: i16, revents: i16 }
    unsafe extern "C" {
        fn syscall(number: c_long, ...) -> c_long;
        fn poll(fds: *mut Poll, n: usize, timeout: i32) -> i32;
        fn inotify_init1(flags: i32) -> i32;
        fn inotify_add_watch(fd: i32, path: *const c_char, mask: u32) -> i32;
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

    // Missing identity alone never authorizes a signal or reports success.
    fn exited(fd: i32) -> Option<String> {
        let mut item = Poll { fd, events: 1, revents: 0 };
        let rc = unsafe { poll(&mut item, 1, 0) };
        (rc == 1 && item.revents & 17 != 0).then(|| "gone".into())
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
                let Ok(stat) = std::fs::read(format!("/proc/{pid}/stat")) else { return exited(fd) };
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
        let Ok(record) = std::fs::read_to_string(Path::new(data).join(name)) else { return exited(fd) };
        let Ok(stat) = std::fs::read(format!("/proc/{pid}/stat")) else { return exited(fd) };
        if daemon {
            if !daemon_identity(&record, boot, pid, &stat) { return None; }
            return stop(fd, 15).map(str::to_owned);
        }
        if !super::super::matches_core(&record, boot, pid, &stat) { return None; }
        match action {
            "stop-core" => stop(fd, 8).map(str::to_owned),
            "wifi-handoff" => { wifi_handoff::handoff(&process, pid)?; Some("checked".into()) }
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
}
