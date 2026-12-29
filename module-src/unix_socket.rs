//! Bounded Linux Unix-domain connections. The supervisor pins the peer PID.
use std::io;
use std::os::fd::{AsRawFd, FromRawFd};
use std::os::unix::{ffi::OsStrExt, net::UnixStream};
use std::path::Path;
use std::time::{Duration, Instant};

#[repr(C)]
struct Address { family: u16, path: [u8; 108] }
unsafe extern "C" {
    fn socket(domain: i32, kind: i32, protocol: i32) -> i32;
    fn connect(fd: i32, address: *const Address, size: u32) -> i32;
    fn getsockopt(fd: i32, level: i32, key: i32, value: *mut u32, len: *mut u32) -> i32;
}

pub(crate) fn remaining(until: Instant) -> io::Result<Duration> {
    until.checked_duration_since(Instant::now()).filter(|d| !d.is_zero())
        .ok_or_else(|| io::ErrorKind::TimedOut.into())
}

// A full AF_UNIX accept queue must not block the resident. Set
// SO_SNDTIMEO before connect, then share one deadline across all I/O.
pub(crate) fn open(path: &Path, pid: Option<u32>, until: Instant) -> Option<UnixStream> {
    let bytes = path.as_os_str().as_bytes();
    let mut address = Address { family: 1, path: [0; 108] };
    if bytes.len() >= address.path.len() || !path.is_absolute() { return None; }
    address.path[..bytes.len()].copy_from_slice(bytes);
    let fd = unsafe { socket(1, 1 | 0x80000, 0) };
    if fd < 0 { return None; }
    let stream = unsafe { UnixStream::from_raw_fd(fd) };
    stream.set_write_timeout(Some(remaining(until).ok()?)).ok()?;
    if unsafe { connect(fd, &address, (bytes.len() + 3) as u32) } != 0 { return None; }
    let Some(pid) = pid else { return Some(stream) };
    let mut credentials = [0u32; 3];
    let mut len = 12;
    // SOL_SOCKET / SO_PEERCRED: PID, UID, GID of the bound listener.
    if unsafe { getsockopt(stream.as_raw_fd(), 1, 17, credentials.as_mut_ptr(), &mut len) } != 0
        || len != 12 || credentials[0] != pid { return None; }
    Some(stream)
}
