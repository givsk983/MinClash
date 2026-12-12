//! Hand a fresh, nonpersistent Android TUN to the experimental core as fd 3.
#[cfg(all(target_os = "android", any(target_arch = "aarch64", target_arch = "x86_64")))]
fn main() -> std::io::Result<()> {
    use std::ffi::c_int;
    use std::fs::{OpenOptions, read_link};
    use std::io;
    use std::os::fd::AsRawFd;
    use std::os::unix::process::CommandExt;
    use std::process::Command;

    // Android LP64 UAPI on arm64 and x86_64: struct ifreq and _IOW('T', 202, int).
    #[repr(C, align(8))]
    struct IfReq {
        name: [u8; 16],
        flags: u16,
        padding: [u8; 22],
    }
    const TUNSETIFF: c_int = 0x400454ca;
    const IFF_TUN: u16 = 0x0001;
    const IFF_NO_PI: u16 = 0x1000;
    const IFF_TUN_EXCL: u16 = 0x8000;
    const F_SETFD: c_int = 2;
    const CORE_FD: c_int = 3;

    unsafe extern "C" {
        fn ioctl(fd: c_int, request: c_int, ...) -> c_int;
        fn dup2(old: c_int, new: c_int) -> c_int;
        fn fcntl(fd: c_int, op: c_int, ...) -> c_int;
    }
    if read_link("/proc/self/ns/net")? == read_link("/proc/1/ns/net")? {
        return Err(io::Error::other("run the experiment in a private network namespace"));
    }
    let tun = OpenOptions::new().read(true).write(true).open("/dev/net/tun")?;
    let fd = tun.as_raw_fd();
    let mut request = IfReq {
        name: [0; 16],
        flags: IFF_TUN | IFF_NO_PI | IFF_TUN_EXCL,
        padding: [0; 22],
    };
    request.name[..8].copy_from_slice(b"mcrtest0");
    // The kernel reads and writes one aligned LP64 ifreq.
    if unsafe { ioctl(fd, TUNSETIFF, &mut request) } < 0 {
        return Err(io::Error::last_os_error());
    }
    let mut core = Command::new("./core");
    core.args(["-d", ".", "-f", "core.yaml", "-ext-ctl-unix"])
        .arg(std::env::current_dir()?.join("control.sock"));
    // No allocation or locking in pre_exec. The original fd is close-on-exec.
    unsafe {
        core.pre_exec(move || {
            let result = if fd == CORE_FD {
                fcntl(fd, F_SETFD, 0)
            } else {
                dup2(fd, CORE_FD)
            };
            if result < 0 { Err(io::Error::last_os_error()) } else { Ok(()) }
        });
    }
    Err(core.exec())
}

#[cfg(not(all(target_os = "android", any(target_arch = "aarch64", target_arch = "x86_64"))))]
fn main() {
    eprintln!("tun_fd requires Android arm64 or x86_64");
    std::process::exit(2);
}
