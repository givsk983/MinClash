//! Own process creation and recovery independently of the Android hooks.
//! The executable cannot start until its boot-scoped PID is published.
use super::{core_process, maintenance, resident};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::os::fd::AsRawFd;
use std::os::unix::fs::OpenOptionsExt;
use std::os::unix::process::CommandExt;
use std::path::Path;
use std::process::{Child, Command, Stdio};

unsafe extern "C" {
    fn flock(fd: i32, operation: i32) -> i32;
    fn kill(pid: i32, signal: i32) -> i32;
}

// Serialize a late resident reply with teardown by another process. Never
// wait behind a stuck owner and never start through a second backend.
fn exclusive(dir: &Path) -> Option<File> {
    let lock = OpenOptions::new().write(true).create(true).truncate(false)
        .mode(0o600).custom_flags(maintenance::O_NOFOLLOW).open(dir.join("core.lock")).ok()?;
    (unsafe { flock(lock.as_raw_fd(), 2 | 4) } == 0).then_some(lock)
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
    super::matches_core(&format!("{id} {stamp} {saved}"), boot, pid, &stat).then_some(())
}

pub(super) fn live(dir: &Path, boot: &str) -> Option<Option<u32>> {
    let record = match fs::read_to_string(dir.join("core.pid")) {
        Ok(r) => r,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Some(None),
        Err(_) => return None,
    };
    let fields: Vec<_> = record.split_ascii_whitespace().collect();
    let [id, stamp, saved] = fields.as_slice() else { return None };
    let pid = id.parse::<u32>().ok().filter(|p| (2..=i32::MAX as u32).contains(p))?;
    stamp.parse::<u64>().ok()?;
    if *saved != boot { return Some(None); }
    match fs::read(format!("/proc/{pid}/stat")) {
        Ok(stat) => Some(super::matches_core(&record, boot, pid, &stat).then_some(pid)),
        Err(e) if e.kind() == io::ErrorKind::NotFound || e.raw_os_error() == Some(3) => Some(None),
        Err(_) => None,
    }
}

// On older Android kernels pidfd may be unavailable. Revalidate the
// complete PID record immediately before each signal and bound both waits.
fn stop_legacy(dir: &Path, boot: &str, pid: u32) -> Option<String> {
    use std::time::{Duration, Instant};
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

pub(super) fn retire(data: &str, boot: &str) -> Option<String> {
    let dir = Path::new(data);
    let _guard = exclusive(dir)?;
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
    Some(outcome)
}

// The gate is another invocation of this executable, with a private pipe.
// EOF (parent crash, failed write or failed journal) cannot authorize exec.
pub(super) fn enter(module: &str, data: &str, boot: &str, backend: &str) -> Option<String> {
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
            cmd.env("LD_LIBRARY_PATH", root.join("bin"))
                .env("MINCLASH_DNS_DIR", &home)
                .env("MINCLASH_DNS_HELPER", root.join("rust-trial.sh"))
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

fn enabled(module: &Path) -> Option<()> {
    let manager = if module.starts_with("/data/adb/minclash/runtime/versions") {
        Path::new("/data/adb/modules/minclash")
    } else { module };
    (manager.is_dir() && !manager.join("remove").try_exists().ok()?
        && !manager.join("disable").try_exists().ok()?).then_some(())
}

pub(super) fn start(args: &[&str]) -> Option<Child> {
    let [module, data, boot, backend @ ("rust" | "go"), daemon, game @ ("0" | "1"),
         keep @ ("off" | "balanced" | "conservative" | "aggressive")] = *args else { return None };
    let dir = Path::new(data);
    let root = Path::new(module);
    let _guard = exclusive(dir)?;
    owner(dir, boot, backend, daemon)?;
    enabled(root)?;
    if dir.join("core.pid").try_exists().ok()? { return None; }
    let apps = fs::read_to_string(dir.join("webrtc-active-apps")).ok()?;
    let log = OpenOptions::new().create(true).append(true).mode(0o600)
        .custom_flags(maintenance::O_NOFOLLOW).open(dir.join("core.log")).ok()?;
    let mut child = Command::new(std::env::current_exe().ok()?)
        .args(["--supervisor", "exec-core", module, data, boot, backend])
        .env("MINCLASH_PROTECTION_FILE", dir.join("protection.json"))
        .env("MINCLASH_GAME_COMPAT", game)
        .env("MINCLASH_TCP_KEEPALIVE", if keep == "off" { "" } else { keep })
        .env("MINCLASH_WEBRTC_APPS", apps.trim_end_matches('\n'))
        .stdin(Stdio::piped()).stdout(log.try_clone().ok()?).stderr(log)
        .spawn().ok()?;
    let pid = child.id();
    let published = (|| {
        let raw = fs::read(format!("/proc/{pid}/stat")).ok()?;
        let stamp = std::str::from_utf8(super::process_stamp(&raw)?).ok()?;
        let record = format!("{pid} {stamp} {boot}\n");
        owner(dir, boot, backend, daemon)?;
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

pub(super) fn retry(module: &str, data: &str, seconds: &str, previous: &str) -> Option<u8> {
    let delay = seconds.parse::<u64>().ok().filter(|v| *v <= 60)?;
    let dir = Path::new(data);
    if dir.join("core.pid").try_exists().ok()? || dir.join("routes-owned").try_exists().ok()? {
        return None;
    }
    let until = resident::uptime()?.checked_add(delay)?;
    super::controller::phase(dir, "retrying").ok()?;
    if delay == 0 { return Some(2); }
    eprintln!("TUN inactive. Retrying in {delay}s or on a new uplink.");
    let _ = maintenance::rotate(dir);
    Some(match resident::await_uplink(module, &until.to_string(), previous) {
        Some(true) => 0,
        Some(false) => 2,
        None => 3,
    })
}
