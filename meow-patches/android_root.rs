//! Android Root TUN device ownership. The supervisor owns capture rules.

use std::fs::{File, OpenOptions};
use std::io;
use std::mem::size_of;
use std::net::Ipv4Addr;
use std::os::fd::{AsRawFd, IntoRawFd, RawFd};
use std::process::Command;
use std::sync::Arc;

use super::TunListenerConfig;

// Xiaomi tc_wmm clears 0x60000000 on Wi-Fi and forces a second route lookup.
// Keep this bit in sync with rust_trial_routes in module-trial.sh.
const BYPASS_MARK: libc::c_int = 0x1000000;
const FLAGS: libc::c_short = (libc::IFF_TUN | libc::IFF_NO_PI | libc::IFF_TUN_EXCL) as libc::c_short;

struct RootSocketProtector;

impl meow_common::SocketProtector for RootSocketProtector {
    fn protect(&self, fd: RawFd) -> io::Result<()> {
        let mut mark: libc::c_int = 0;
        let mut len = size_of::<libc::c_int>() as libc::socklen_t;
        // Preserve Android's network ID and permission bits on the socket.
        // SAFETY: the caller owns the live socket and both pointers stay valid for the call.
        if unsafe { libc::getsockopt(fd, libc::SOL_SOCKET, libc::SO_MARK, (&mut mark as *mut libc::c_int).cast(), &mut len) } != 0 {
            return Err(io::Error::last_os_error());
        }
        mark |= BYPASS_MARK;
        // Mobile hotspots can silently drop full-sized TLS ClientHello segments.
        // Set MSS before connect only on direct encrypted DNS sockets.
        if meow_common::socket_protect::MINCLASH_DNS_TCP.try_with(|_| ()).is_ok() {
            let mss: libc::c_int = 1200;
            // SAFETY: fd is live and TCP_MAXSEG takes an integer of this size.
            if unsafe { libc::setsockopt(fd, libc::IPPROTO_TCP, libc::TCP_MAXSEG,
                (&mss as *const libc::c_int).cast(), size_of::<libc::c_int>() as libc::socklen_t) } != 0 {
                tracing::debug!("DNS TCP_MAXSEG unavailable: {}", io::Error::last_os_error());
            }
        }
        // SAFETY: `mark` is the integer-sized option value expected by SO_MARK.
        if unsafe { libc::setsockopt(fd, libc::SOL_SOCKET, libc::SO_MARK, (&mark as *const libc::c_int).cast(), len) } != 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(())
    }
}

pub fn install_socket_protector() -> io::Result<()> {
    // SAFETY: geteuid takes no arguments and does not modify process state.
    if unsafe { libc::geteuid() } != 0 {
        return Err(io::Error::new(io::ErrorKind::PermissionDenied, "Android Root TUN needs root"));
    }
    meow_common::set_socket_protector(Arc::new(RootSocketProtector));
    meow_common::process_lookup::enable_inbound_process_info();
    Ok(())
}

fn ip(args: &[&str]) -> io::Result<()> {
    let result = Command::new("/system/bin/ip").args(args).output()?;
    if result.status.success() {
        Ok(())
    } else {
        Err(io::Error::other(format!("ip {}: {}", args.join(" "), String::from_utf8_lossy(&result.stderr).trim())))
    }
}

fn tun_file() -> io::Result<File> {
    let open = |path| OpenOptions::new().read(true).write(true).open(path);
    match open("/dev/tun") {
        Err(error) if error.kind() == io::ErrorKind::NotFound => open("/dev/net/tun"),
        result => result,
    }
}

pub(super) fn open(cfg: &TunListenerConfig) -> io::Result<(tun_rs::AsyncDevice, String, Ipv4Addr, Option<std::net::Ipv6Addr>, u32)> {
    if cfg.auto_route || meow_common::socket_protector().is_none() {
        return Err(io::Error::new(io::ErrorKind::Unsupported, "Android Root TUN requires a socket protector and supervisor-managed routes"));
    }
    let name = cfg.device.as_deref().unwrap_or(meow_common::minclash_instance::current().device);
    if name.is_empty() || name.len() >= libc::IFNAMSIZ || !name.bytes().all(|c| c.is_ascii_alphanumeric() || b"_-.".contains(&c)) {
        return Err(io::Error::new(io::ErrorKind::InvalidInput, "invalid Android TUN device name"));
    }

    // SAFETY: the kernel ABI permits a zero-initialized ifreq before setting the name and flags.
    let mut request: libc::ifreq = unsafe { std::mem::zeroed() };
    for (field, byte) in request.ifr_name.iter_mut().zip(name.bytes()) {
        *field = byte as libc::c_char;
    }
    request.ifr_ifru.ifru_flags = FLAGS;
    let file = tun_file()?;
    // SAFETY: `request` is the libc ifreq layout and the open TUN fd is ours.
    if unsafe { libc::ioctl(file.as_raw_fd(), libc::TUNSETIFF as _, &mut request) } < 0 {
        return Err(io::Error::last_os_error());
    }

    let c_name = std::ffi::CString::new(name).map_err(io::Error::other)?;
    // SAFETY: the device name is a valid NUL-terminated C string for this call.
    let index = unsafe { libc::if_nametoindex(c_name.as_ptr()) };
    if index == 0 {
        return Err(io::Error::last_os_error());
    }
    meow_common::android_ingress::TUN.publish(index);

    // Until the fd transfers to tun-rs, a failed ip call closes the device and removes its addresses.
    ip(&["-4", "addr", "add", &cfg.inet4_address.to_string(), "dev", name])?;
    if let Some(v6) = cfg.inet6_address {
        ip(&["-6", "addr", "add", &v6.to_string(), "dev", name, "nodad"])?;
    }
    ip(&["link", "set", "dev", name, "mtu", &cfg.mtu.to_string(), "up"])?;
    // SAFETY: exclusive, nonpersistent IFF_TUN|IFF_NO_PI device; transfer its owned fd.
    let device = unsafe { tun_rs::AsyncDevice::from_fd(file.into_raw_fd()) }?;
    // `DeviceImpl` on Android knows only the fd; the kernel name identifies this exclusive device.
    Ok((device, name.to_owned(), cfg.inet4_address.addr(), cfg.inet6_address.map(|addr| addr.addr()), index))
}
