//! Own process creation and recovery independently of the Android hooks.
//! The executable cannot start until its boot-scoped PID is published.
use std::fs;
use std::io;
use std::path::Path;
use std::time::{Duration, Instant};

pub(super) fn live(dir: &Path, boot: &str) -> Option<Option<u32>> {
    let raw = match fs::read(dir.join("core.pid")) {
        Ok(r) => r,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Some(None),
        Err(_) => return None,
    };
    let Ok(record) = std::str::from_utf8(&raw) else { return Some(None) };
    let fields: Vec<_> = record.split_ascii_whitespace().collect();
    let [id, stamp, saved] = fields.as_slice() else { return Some(None) };
    let Some(pid) = id.parse::<u32>().ok()
        .filter(|p| (2..=i32::MAX as u32).contains(p) && *id == p.to_string()) else {
        return Some(None);
    };
    if !stamp.bytes().all(|b| b.is_ascii_digit()) || stamp.parse::<u64>().is_err() || *saved != boot {
        return Some(None);
    }
    match fs::read(format!("/proc/{pid}/stat")) {
        Ok(stat) => Some(super::matches_core(record, boot, pid, &stat).then_some(pid)),
        Err(e) if e.kind() == io::ErrorKind::NotFound || e.raw_os_error() == Some(3) => Some(None),
        Err(_) => None,
    }
}

fn clean_staged_pids(dir: &Path) {
    let Ok(entries) = fs::read_dir(dir) else { return };
    for entry in entries.flatten() {
        let name = entry.file_name();
        let Some(name) = name.to_str() else { continue };
        let Some(pid) = name.strip_prefix(".core.pid.").and_then(|s| s.strip_suffix(".new")) else {
            continue;
        };
        if !pid.is_empty() && pid.bytes().all(|b| b.is_ascii_digit()) {
            let _ = fs::remove_file(entry.path());
        }
    }
}

fn retry_lock(wait: Duration, mut try_lock: impl FnMut() -> io::Result<bool>) -> bool {
    let deadline = (!wait.is_zero()).then(|| Instant::now() + wait);
    loop {
        match try_lock() {
            Ok(true) => return true,
            Ok(false) => {
                let Some(left) = deadline
                    .map(|end| end.saturating_duration_since(Instant::now()))
                    .filter(|d| !d.is_zero()) else { return false };
                std::thread::sleep(left.min(Duration::from_millis(50)));
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(_) => return false,
        }
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
mod native {
    use super::*;
    use super::super::{core_process, maintenance, resident};
    use std::fs::{File, OpenOptions};
    use std::io::{Read, Write};
    use std::os::fd::AsRawFd;
    use std::os::unix::fs::OpenOptionsExt;
    use std::os::unix::process::CommandExt;
    use std::process::{Child, Command, Stdio};

    const RETIRE_LOCK_WAIT: Duration = Duration::from_secs(10);

    unsafe extern "C" {
        fn flock(fd: i32, operation: i32) -> i32;
        fn kill(pid: i32, signal: i32) -> i32;
    }

    // Serialize a late resident reply with teardown by another process.
    // Start never waits behind a stuck owner; retire allows a bounded wait
    // covering SIGTERM (8s) + SIGKILL (1s) so a concurrent stop can finish.
    fn exclusive(dir: &Path, wait: Duration) -> Option<File> {
        let lock = OpenOptions::new().write(true).create(true).truncate(false)
            .mode(0o600).custom_flags(maintenance::O_NOFOLLOW).open(dir.join("core.lock")).ok()?;
        let fd = lock.as_raw_fd();
        retry_lock(wait, || {
            if unsafe { flock(fd, 2 | 4) } == 0 {
                Ok(true)
            } else {
                let err = io::Error::last_os_error();
                if err.kind() == io::ErrorKind::WouldBlock { Ok(false) } else { Err(err) }
            }
        }).then_some(lock)
    }

    fn remove(dir: &Path, name: &str) -> Option<()> {
        match fs::remove_file(dir.join(name)) {
            Ok(()) => Some(()),
            Err(e) if e.kind() == io::ErrorKind::NotFound => Some(()),
            Err(_) => None,
        }
    }

    fn owner(dir: &Path, boot: &str, backend: &str, daemon: &str) -> Option<()> {
        let record = fs::read_to_string(dir.join("daemon.pid")).ok()?;
        let fields: Vec<_> = record.split_ascii_whitespace().collect();
        let [id, stamp, saved, kind] = fields.as_slice() else { return None };
        if *id != daemon || *kind != backend || *saved != boot { return None; }
        let pid = id.parse::<u32>().ok()?;
        let stat = fs::read(format!("/proc/{pid}/stat")).ok()?;
        super::super::matches_core(&format!("{id} {stamp} {saved}"), boot, pid, &stat).then_some(())
    }

    // On older Android kernels pidfd may be unavailable. Revalidate the
    // complete PID record immediately before each signal and bound both waits.
    fn stop_legacy(dir: &Path, boot: &str, pid: u32) -> Option<String> {
        for (signal, seconds) in [(15, 8), (9, 1)] {
            if live(dir, boot)? != Some(pid) { return Some("gone".into()); }
            if unsafe { kill(pid as i32, signal) } != 0 && io::Error::last_os_error().raw_os_error() != Some(3) {
                return None;
            }
            let deadline = Instant::now() + Duration::from_secs(seconds);
            loop {
                if live(dir, boot)? != Some(pid) {
                    return Some(if signal == 15 { "stopped" } else { "forced" }.into());
                }
                let left = deadline.saturating_duration_since(Instant::now());
                if left.is_zero() { break; }
                std::thread::sleep(left.min(Duration::from_millis(100)));
            }
        }
        None
    }

    pub(in super::super) fn retire(data: &str, boot: &str) -> Option<String> {
        let dir = Path::new(data);
        let _guard = exclusive(dir, RETIRE_LOCK_WAIT)?;
        remove(dir, "controller-ready")?;
        let mut outcome = "gone".to_owned();
        if let Some(pid) = live(dir, boot)? {
            let mut result = core_process::native::run("stop-core", &pid.to_string(), data, boot);
            if result.as_deref() == Some("unsupported") { result = stop_legacy(dir, boot, pid); }
            // Natural exit can race either pidfd_open or the stat read.
            if live(dir, boot)?.is_some() { return None; }
            if let Some(reply) = result { outcome = reply; }
        }
        for name in ["control.sock", "protection-core", "core.pid"] { remove(dir, name)?; }
        clean_staged_pids(dir);
        Some(outcome)
    }

    // The gate is another invocation of this executable, with a private pipe.
    // EOF (parent crash, failed write or failed journal) cannot authorize exec.
    pub(in super::super) fn enter(module: &str, data: &str, boot: &str, backend: &str) -> Option<String> {
        let mut commit = [0];
        io::stdin().read_exact(&mut commit).ok()?;
        let dir = Path::new(data);
        if commit != [1] || live(dir, boot)? != Some(std::process::id()) { return None; }
        let root = Path::new(module);
        enabled(root)?;
        let mut command = match backend {
            "rust" => {
                let home = dir.join("rust-trial");
                let mut cmd = Command::new(root.join("bin/meow"));
                cmd.env_remove("MINCLASH_INSTANCE")
                    .env("LD_LIBRARY_PATH", root.join("bin"))
                    .env("MINCLASH_DNS_DIR", &home)
                    .env("MINCLASH_DNS_HELPER", root.join("rust-trial.sh"))
                    .env("MINCLASH_MODULE_TRIAL", "1")
                    .arg("-d").arg(&home).arg("-f").arg(home.join("profile.yaml"))
                    .arg("--ext-ctl-unix");
                cmd
            }
            // Private resolution and app policies belong to the phone core,
            // which refuses to run as "share" with any of them.
            "share" => {
                super::super::netlink::accept_stop_signals()?;
                let home = dir.join("rust-trial");
                let mut cmd = Command::new(root.join("bin/meow"));
                for key in ["PROTECTION_FILE", "GAME_COMPAT", "WEBRTC_APPS", "DNS_DIR", "DNS_HELPER", "TCP_KEEPALIVE"] {
                    cmd.env_remove(format!("MINCLASH_{key}"));
                }
                cmd.env("LD_LIBRARY_PATH", root.join("bin"))
                    .env("MINCLASH_INSTANCE", "share")
                    .env("MINCLASH_MODULE_TRIAL", "1")
                    .arg("-d").arg(&home).arg("-f").arg(home.join("profile.yaml"))
                    .arg("--ext-ctl-unix");
                cmd
            }
            "go" => {
                let mut cmd = Command::new(root.join("bin/mihomo"));
                cmd.env("SKIP_SYSTEM_IPV6_CHECK", "1")
                    .arg("-d").arg(dir).arg("-f").arg(dir.join("config.yaml"))
                    .arg("-ext-ctl-unix");
                cmd
            }
            _ => return None,
        };
        let err = command.arg(dir.join("control.sock")).stdin(Stdio::null()).exec();
        eprintln!("Could not execute {backend} core: {err}");
        None
    }

    pub(in super::super) fn enabled(module: &Path) -> Option<()> {
        let manager = if module.starts_with("/data/adb/minclash/runtime/versions") {
            Path::new("/data/adb/modules/minclash")
        } else { module };
        (manager.is_dir() && !manager.join("remove").try_exists().ok()?
            && !manager.join("disable").try_exists().ok()?).then_some(())
    }

    pub(in super::super) fn start(args: &[&str]) -> Option<Child> {
        let [module, data, boot, backend @ ("rust" | "go"), daemon, game @ ("0" | "1"),
             keep @ ("off" | "balanced" | "conservative" | "aggressive")] = *args else { return None };
        let dir = Path::new(data);
        let apps = fs::read_to_string(dir.join("webrtc-active-apps")).ok()?;
        spawn(module, dir, boot, backend, daemon, backend, &[
            ("MINCLASH_PROTECTION_FILE", dir.join("protection.json").to_str()?),
            ("MINCLASH_GAME_COMPAT", game),
            ("MINCLASH_TCP_KEEPALIVE", if keep == "off" { "" } else { keep }),
            ("MINCLASH_WEBRTC_APPS", apps.trim_end_matches('\n')),
        ])
    }

    /// `data` is the share directory, never the phone's.
    pub(in super::super) fn start_share(module: &str, data: &str, boot: &str) -> Option<Child> {
        spawn(module, Path::new(data), boot, "rust", &std::process::id().to_string(), "share", &[])
    }

    fn spawn(module: &str, dir: &Path, boot: &str, owned_by: &str, daemon: &str, core: &str,
             envs: &[(&str, &str)]) -> Option<Child> {
        let root = Path::new(module);
        let _guard = exclusive(dir, Duration::ZERO)?;
        owner(dir, boot, owned_by, daemon)?;
        enabled(root)?;
        if dir.join("core.pid").try_exists().ok()? { return None; }
        let log = OpenOptions::new().create(true).append(true).mode(0o600)
            .custom_flags(maintenance::O_NOFOLLOW).open(dir.join("core.log")).ok()?;
        let mut child = Command::new(std::env::current_exe().ok()?)
            .args(["--supervisor", "exec-core", module, dir.to_str()?, boot, core])
            .envs(envs.iter().copied())
            .stdin(Stdio::piped()).stdout(log.try_clone().ok()?).stderr(log)
            .spawn().ok()?;
        let pid = child.id();
        let published = (|| {
            let raw = fs::read(format!("/proc/{pid}/stat")).ok()?;
            let stamp = std::str::from_utf8(super::super::process_stamp(&raw)?).ok()?;
            let record = format!("{pid} {stamp} {boot}\n");
            owner(dir, boot, owned_by, daemon)?;
            enabled(root)?;
            maintenance::publish(dir, "core.pid", record.as_bytes()).ok()?;
            child.stdin.take()?.write_all(&[1]).ok()
        })();
        if published.is_none() {
            drop(child.stdin.take());
            let _ = child.kill();
            let _ = child.wait();
            return None;
        }
        Some(child)
    }

    pub(in super::super) fn retry(module: &str, data: &str, seconds: &str, previous: &str) -> Option<u8> {
        let delay = seconds.parse::<u64>().ok().filter(|v| *v <= 60)?;
        let dir = Path::new(data);
        if dir.join("core.pid").try_exists().ok()? || dir.join("routes-owned").try_exists().ok()? {
            return None;
        }
        let until = resident::uptime()?.checked_add(delay)?;
        super::super::controller::phase(dir, "retrying").ok()?;
        if delay == 0 { return Some(2); }
        eprintln!("TUN inactive. Retrying in {delay}s or on a new uplink.");
        let _ = maintenance::rotate(dir);
        Some(match resident::await_uplink(module, &until.to_string(), previous) {
            Some(true) => 0,
            Some(false) => 2,
            None => 3,
        })
    }
}
#[cfg(any(target_os = "android", target_os = "linux"))]
pub(super) use native::{enabled, enter, retire, retry, start, start_share};

#[cfg(test)]
mod tests {
    use super::*;

    fn sandbox(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("mc-core-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir(&dir).unwrap();
        dir
    }

    #[test]
    fn corrupt_or_stale_core_pid_is_treated_as_absent() {
        let dir = sandbox("live");
        assert_eq!(live(&dir, "boot"), Some(None));
        let pid_file = dir.join("core.pid");
        for bad in [
            b"".as_slice(),
            b"   \n",
            b"123 ",
            b"123 456",
            b"123 456 boot extra\n",
            b"corrupt\n",
            b"abc 456 boot\n",
            b"123 abc boot\n",
            b"0 456 boot\n",
            b"1 456 boot\n",
            b"2147483648 456 boot\n",
            b"+123 456 boot\n",
            b"123 +456 boot\n",
            b"123 456 old-boot\n",
            b"\xff\xfe\x00\n",
        ] {
            fs::write(&pid_file, bad).unwrap();
            assert_eq!(live(&dir, "boot"), Some(None), "unexpected result for {:?}", bad);
        }
        fs::remove_file(&pid_file).unwrap();
        fs::create_dir(&pid_file).unwrap();
        assert_eq!(live(&dir, "boot"), None);
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn clean_staged_pids_removes_only_numeric_core_pid_temps() {
        let dir = sandbox("staged");
        for name in [".core.pid.123.new", ".core.pid.99999.new", ".core.pid.new",
                     ".core.pid.abc.new", ".daemon.pid.123.new", "core.pid"] {
            fs::write(dir.join(name), b"x").unwrap();
        }
        clean_staged_pids(&dir);
        assert!(!dir.join(".core.pid.123.new").exists());
        assert!(!dir.join(".core.pid.99999.new").exists());
        for kept in [".core.pid.new", ".core.pid.abc.new", ".daemon.pid.123.new", "core.pid"] {
            assert!(dir.join(kept).exists(), "should keep {kept}");
        }
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn lock_retry_preserves_nonblocking_start_and_bounded_retire() {
        let mut attempts = 0;
        assert!(!retry_lock(Duration::ZERO, || { attempts += 1; Ok(false) }));
        assert_eq!(attempts, 1);

        let mut step = 0;
        assert!(retry_lock(Duration::from_millis(300), || {
            step += 1;
            match step {
                1 => Err(io::ErrorKind::Interrupted.into()),
                2 => Ok(false),
                _ => Ok(true),
            }
        }));
        assert_eq!(step, 3);

        let mut errs = 0;
        assert!(!retry_lock(Duration::from_millis(300), || {
            errs += 1;
            Err(io::ErrorKind::PermissionDenied.into())
        }));
        assert_eq!(errs, 1);

        let start = Instant::now();
        assert!(!retry_lock(Duration::from_millis(80), || Ok(false)));
        assert!(start.elapsed() >= Duration::from_millis(70));
    }
}
