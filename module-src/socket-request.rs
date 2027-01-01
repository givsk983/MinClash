//! Stable bin/socket-request CLI for App, bootstrap and non-resident callers.
#[cfg(any(target_os = "android", target_os = "linux"))]
use std::process::ExitCode;

#[cfg(any(test, target_os = "android", target_os = "linux"))]
fn keepalive(mode: &str) -> Option<(u32, u32)> {
    match mode {
        "conservative" => Some((180, 30)),
        "balanced" => Some((120, 20)),
        "aggressive" => Some((60, 15)),
        _ => None,
    }
}

#[cfg(any(test, target_os = "android", target_os = "linux"))]
fn wait_args(ms: &str, pid: &str) -> Option<(u64, u32)> {
    let ms = ms.parse().ok()?;
    let pid = pid.parse().ok()?;
    ((1..=60000).contains(&ms) && pid <= i32::MAX as u32).then_some((ms, pid))
}

#[cfg(any(test, target_os = "android", target_os = "linux"))]
const LIMIT: usize = 16 * 1024 * 1024;
#[cfg(any(test, target_os = "android", target_os = "linux"))]
fn account(total: usize, count: usize) -> Option<usize> {
    total.checked_add(count).filter(|n| *n <= LIMIT)
}

#[cfg(any(test, target_os = "android", target_os = "linux"))]
fn eof_is_broken_pipe(total: usize, rejected: bool, pending: bool) -> bool {
    total == 0 && (rejected || pending)
}

#[cfg(any(target_os = "android", target_os = "linux"))]
#[allow(dead_code)]
mod network_watch;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod unix_socket;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod wifi_handoff;

#[cfg(any(target_os = "android", target_os = "linux"))]
mod native {
    use super::*;
    use network_watch::{poll, Poll, Watch};
    use std::io::{self, Read, Write};
    use std::os::fd::{AsFd, AsRawFd, FromRawFd, OwnedFd};
    use std::path::Path;
    use std::time::{Duration, Instant};

    unsafe extern "C" {
        fn socket(domain: i32, kind: i32, protocol: i32) -> i32;
        fn setsockopt(fd: i32, level: i32, key: i32, val: *const u32, len: u32) -> i32;
        fn getsockopt(fd: i32, level: i32, key: i32, val: *mut u32, len: *mut u32) -> i32;
        fn syscall(number: std::ffi::c_long, ...) -> std::ffi::c_long;
    }

    fn check(mode: &str) -> Option<u8> {
        let (idle, interval) = keepalive(mode)?;
        // AF_INET, SOCK_STREAM | SOCK_CLOEXEC. No traffic or global sysctl changes.
        let raw = unsafe { socket(2, 1 | 0x80000, 0) };
        if raw < 0 { return None; }
        let fd = unsafe { OwnedFd::from_raw_fd(raw) };
        // SO_KEEPALIVE, TCP_KEEPIDLE, TCP_KEEPINTVL, TCP_KEEPCNT.
        for (level, key, value) in [(1, 9, 1), (6, 4, idle), (6, 5, interval), (6, 6, 3)] {
            let (mut actual, mut len) = (0, 4);
            if unsafe { setsockopt(fd.as_raw_fd(), level, key, &value, 4) } != 0 ||
                unsafe { getsockopt(fd.as_raw_fd(), level, key, &mut actual, &mut len) } != 0 ||
                len != 4 || actual != value { return None; }
        }
        Some(0)
    }

    fn transient(e: &io::Error) -> bool {
        matches!(e.kind(), io::ErrorKind::Interrupted | io::ErrorKind::WouldBlock)
    }

    // Poll both directions: a controller may reply before consuming the whole
    // request. EOF on stdin does not half-close the Hyper connection.
    pub(super) fn relay_fds(path: &Path, mut input: std::fs::File, mut output: std::fs::File) -> io::Result<()> {
        let until = Instant::now() + Duration::from_secs(10);
        let mut stream = unix_socket::open(path, None, until)
            .ok_or_else(|| io::Error::other("cannot connect to Unix socket"))?;
        stream.set_nonblocking(true)?;
        let mut request = [0; 8192];
        let mut response = [0; 8192];
        let (mut pending, mut queued) = (0..0, 0..0);
        let (mut eof, mut rejected, mut total) = (false, false, 0);
        const IN: i16 = 1;
        const OUT: i16 = 4;
        const ERR: i16 = 8 | 16;
        loop {
            let ms = unix_socket::remaining(until)?.as_millis().max(1) as i32;
            let events = (if queued.is_empty() { IN } else { 0 }) |
                (if pending.is_empty() { 0 } else { OUT });
            let mut fds = [
                Poll { fd: if events == 0 { -1 } else { stream.as_raw_fd() }, events, revents: 0 },
                Poll { fd: if eof || !pending.is_empty() { -1 } else { input.as_raw_fd() }, events: IN, revents: 0 },
                Poll { fd: if queued.is_empty() { -1 } else { output.as_raw_fd() }, events: OUT, revents: 0 },
            ];
            if unsafe { poll(fds.as_mut_ptr(), fds.len(), ms) } < 0 {
                let error = io::Error::last_os_error();
                if transient(&error) { continue; }
                return Err(error);
            }
            let [sock, stdin, stdout] = fds;
            if (sock.revents | stdout.revents) & 32 != 0 { return Err(io::ErrorKind::BrokenPipe.into()); }
            if stdout.revents & (OUT | ERR) != 0 {
                // Stay within Linux PIPE_BUF after POLLOUT, even for a slow reader.
                let end = queued.end.min(queued.start + 4096);
                match output.write(&response[queued.start..end]) {
                    Ok(0) => return Err(io::ErrorKind::WriteZero.into()),
                    Ok(n) => queued.start += n,
                    Err(e) if transient(&e) => {}
                    Err(e) => return Err(e),
                }
            }
            if sock.revents & (IN | ERR) != 0 && queued.is_empty() {
                match stream.read(&mut response) {
                    Ok(0) if eof_is_broken_pipe(total, rejected, !pending.is_empty()) =>
                        return Err(io::ErrorKind::BrokenPipe.into()),
                    Ok(0) => return Ok(()),
                    Ok(n) => {
                        total = account(total, n).ok_or_else(|| io::Error::other("response limit"))?;
                        queued = 0..n;
                    }
                    Err(e) if transient(&e) => {}
                    Err(e) => return Err(e),
                }
            }
            if sock.revents & (OUT | ERR) != 0 && !pending.is_empty() {
                match stream.write(&request[pending.clone()]) {
                    Ok(0) => rejected = true,
                    Ok(n) => pending.start += n,
                    Err(e) if transient(&e) => {}
                    Err(e) if matches!(e.kind(), io::ErrorKind::BrokenPipe | io::ErrorKind::ConnectionReset) =>
                        rejected = true,
                    Err(e) => return Err(e),
                }
                if rejected { eof = true; pending = 0..0; }
            }
            if stdin.revents & 32 != 0 { eof = true; }
            if stdin.revents & (IN | ERR) != 0 && !eof {
                match input.read(&mut request) {
                    Ok(0) => eof = true,
                    Ok(n) => pending = 0..n,
                    Err(e) if transient(&e) => {}
                    Err(e) => return Err(e),
                }
            }
        }
    }

    pub(super) fn relay(path: &Path) -> io::Result<()> {
        let input = std::fs::File::from(io::stdin().as_fd().try_clone_to_owned()?);
        let output = std::fs::File::from(io::stdout().as_fd().try_clone_to_owned()?);
        relay_fds(path, input, output)
    }

    pub(super) fn run(args: &[&str]) -> Option<u8> {
        match args {
            ["--keepalive-check"] => check("balanced"),
            ["--keepalive-check", mode] => check(mode),
            ["--wait-network", ms, pid] => {
                let (ms, pid) = wait_args(ms, pid)?;
                let mut watch = Watch::new(pid);
                watch.arm(ms);
                Some(watch.finish(false))
            }
            ["--wifi-handoff", id] => {
                let pid = id.parse::<i32>().ok().filter(|p| *p > 1)?;
                let raw = unsafe { syscall(434, pid, 0i32) };
                if raw < 0 { return None; }
                let fd = unsafe { OwnedFd::from_raw_fd(raw as i32) };
                wifi_handoff::handoff(&fd, pid as u32)?.then_some(0)
            }
            [path] if path.starts_with('/') && path.len() < 108 => {
                match relay(Path::new(path)) {
                    Ok(()) => Some(0),
                    Err(e) => { report(format_args!("socket-request: {e}")); None }
                }
            }
            _ => { report(format_args!("Expected an absolute Unix socket path.")); None }
        }
    }

    /// The caller may already have closed stderr (the App ends its su client
    /// on cancel). `eprintln!` would then abort and leave a tombstone (M22).
    fn report(message: std::fmt::Arguments) {
        let _ = writeln!(io::stderr(), "{message}");
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
fn main() -> ExitCode {
    let args: Vec<_> = std::env::args().skip(1).collect();
    let words = args.iter().map(String::as_str).collect::<Vec<_>>();
    ExitCode::from(native::run(&words).unwrap_or(1))
}

#[cfg(not(any(target_os = "android", target_os = "linux")))]
fn main() {}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn modes_and_wait_bounds() {
        assert_eq!(keepalive("conservative"), Some((180,30)));
        assert_eq!(keepalive("balanced"), Some((120,20)));
        assert_eq!(keepalive("aggressive"), Some((60,15)));
        assert!(keepalive("off").is_none());
        assert_eq!(wait_args("1","0"), Some((1,0)));
        assert_eq!(wait_args("60000","2147483647"), Some((60000,2147483647)));
        for (ms, pid) in [("0","0"),("60001","0"),("2","-1"),("1","2147483648"),("1","")] {
            assert!(wait_args(ms,pid).is_none());
        }
    }
    #[test]
    fn exact_limit_and_overflow() {
        assert_eq!(account(LIMIT-1,1),Some(LIMIT));
        assert_eq!(account(LIMIT,1),None);
        assert_eq!(account(usize::MAX,1),None);
    }
    #[test]
    fn eof_broken_pipe_policy() {
        assert!(eof_is_broken_pipe(0, true, false));
        assert!(eof_is_broken_pipe(0, false, true));
        assert!(eof_is_broken_pipe(0, true, true));
        assert!(!eof_is_broken_pipe(0, false, false));
        assert!(!eof_is_broken_pipe(1, true, false));
        assert!(!eof_is_broken_pipe(1, false, true));
    }

    #[cfg(any(target_os = "android", target_os = "linux"))]
    mod native_tests {
        use super::super::native::relay_fds;
        use std::fs::{self, File};
        use std::io::{self, Read, Write};
        use std::os::unix::net::{UnixListener, UnixStream};
        use std::time::Duration;

        fn run_relay_case(
            name: &str,
            payload: &[u8],
            server: impl FnOnce(UnixStream) + Send + 'static,
        ) -> (io::Result<()>, Vec<u8>) {
            let dir = std::env::temp_dir().join(format!("mc-sr-{name}-{}", std::process::id()));
            let _ = fs::remove_dir_all(&dir);
            fs::create_dir(&dir).unwrap();
            let sock = dir.join("s.sock");
            let listener = UnixListener::bind(&sock).unwrap();
            let in_path = dir.join("in");
            let out_path = dir.join("out");
            fs::write(&in_path, payload).unwrap();
            let input = File::open(&in_path).unwrap();
            let output = File::create(&out_path).unwrap();
            let handle = std::thread::spawn(move || {
                let (peer, _) = listener.accept().unwrap();
                server(peer);
            });
            let result = relay_fds(&sock, input, output);
            handle.join().unwrap();
            let written = fs::read(&out_path).unwrap();
            fs::remove_dir_all(&dir).unwrap();
            (result, written)
        }

        // A peer that closes before taking the whole request must not look like
        // success. With unread data Linux resets the socket; after a full drain
        // the relay sees EOF with bytes still pending and reports BrokenPipe.
        fn early_close_fails(result: io::Result<()>, out: Vec<u8>) {
            let kind = result.unwrap_err().kind();
            assert!(matches!(kind, io::ErrorKind::BrokenPipe | io::ErrorKind::ConnectionReset), "{kind:?}");
            assert!(out.is_empty());
        }

        #[test]
        fn peer_closes_after_one_byte_fails() {
            let payload = vec![b'a'; 2 * 1024 * 1024];
            let (result, out) = run_relay_case("early", &payload, |mut peer| {
                let mut byte = [0u8; 1];
                peer.read_exact(&mut byte).unwrap();
                assert_eq!(byte, [b'a']);
                std::thread::sleep(Duration::from_millis(50));
            });
            early_close_fails(result, out);
        }

        #[test]
        fn peer_drains_then_closes_mid_request_fails() {
            use std::sync::{Arc, atomic::{AtomicUsize, Ordering}};
            const LEN: usize = 16 * 1024 * 1024;
            let payload = vec![b'a'; LEN];
            let seen = Arc::new(AtomicUsize::new(0));
            let counter = Arc::clone(&seen);
            let (result, out) = run_relay_case("drained", &payload, move |mut peer| {
                let mut first = [0u8; 1];
                peer.read_exact(&mut first).unwrap();
                std::thread::sleep(Duration::from_millis(50));
                peer.set_nonblocking(true).unwrap();
                let mut buf = vec![0u8; 1 << 20];
                let mut got = 1;
                loop {
                    match peer.read(&mut buf) {
                        Ok(0) => break,
                        Ok(n) => got += n,
                        Err(e) if e.kind() == io::ErrorKind::WouldBlock => break,
                        Err(e) => panic!("{e}"),
                    }
                }
                counter.store(got, Ordering::SeqCst);
            });
            let got = seen.load(Ordering::SeqCst);
            println!("drained {got} of {LEN} bytes before closing");
            // Only a request the peer fully received may end in success.
            if got == LEN { assert!(result.is_ok()); } else { early_close_fails(result, out); }
        }

        #[test]
        fn peer_closes_after_reading_full_request_succeeds() {
            let payload = b"GET /version HTTP/1.0\r\nHost: localhost\r\n\r\n";
            let (result, out) = run_relay_case("eof-after-req", payload, move |mut peer| {
                let mut got = vec![0u8; payload.len()];
                peer.read_exact(&mut got).unwrap();
                assert_eq!(got, payload);
            });
            assert!(result.is_ok());
            assert!(out.is_empty());
        }

        #[test]
        fn peer_closes_before_request_succeeds() {
            let (result, out) = run_relay_case("eof-before-req", b"", |_peer| {});
            assert!(result.is_ok());
            assert!(out.is_empty());
        }

        #[test]
        fn peer_normal_response_succeeds() {
            let payload = b"GET /version HTTP/1.0\r\nHost: localhost\r\n\r\n";
            let expected = b"HTTP/1.0 200 OK\r\nContent-Length: 2\r\n\r\nok";
            let (result, out) = run_relay_case("normal", payload, move |mut peer| {
                let mut got = vec![0u8; payload.len()];
                peer.read_exact(&mut got).unwrap();
                assert_eq!(got, payload);
                peer.write_all(expected).unwrap();
            });
            assert!(result.is_ok());
            assert_eq!(out, expected);
        }
    }
}
