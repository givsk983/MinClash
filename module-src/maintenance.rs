//! Per-runtime files only. Android service checks and launches stay in the shell.
use std::fs::{self, OpenOptions};
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::path::Path;

// Linux ARM uses the same flag layout for AArch32 and AArch64.
#[cfg(any(target_arch = "arm", target_arch = "aarch64"))]
pub(super) const O_NOFOLLOW: i32 = 1 << 15;
#[cfg(all(any(target_os = "linux", target_os = "android"), not(any(target_arch = "arm", target_arch = "aarch64"))))]
pub(super) const O_NOFOLLOW: i32 = 1 << 17;

pub(super) fn publish(dir: &Path, name: &str, bytes: &[u8]) -> io::Result<()> {
    // App polls and service heartbeats can overlap. Never share a staging file.
    let next = dir.join(format!(".{name}.{}.new", std::process::id()));
    let mut options = OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    let mut file = options.open(&next)?;
    let durable = name == "hotspot-offload";
    let result = file.write_all(bytes).and_then(|_| if durable { file.sync_all() } else { Ok(()) });
    drop(file);
    let result = result.and_then(|_| fs::rename(&next, dir.join(name)));
    #[cfg(unix)]
    if durable && result.is_ok() { fs::File::open(dir)?.sync_all()?; }
    if result.is_err() { let _ = fs::remove_file(next); }
    result
}

pub(super) fn heartbeat(dir: &Path, boot: &str, now: u64) -> io::Result<()> {
    publish(dir, "notification-heartbeat", format!("{boot} {now}\n").as_bytes())
}

#[cfg(any(test, target_os = "android", target_os = "linux"))]
pub(super) fn should_notify(dir: &Path, boot: &str, now: u64) -> io::Result<bool> {
    if !dir.join("notification-on").is_file() { return Ok(false); }
    let state = fs::read_to_string(dir.join("state"))?;
    if !matches!(state.trim_end(), "running" | "waiting_network") { return Ok(false); }
    for name in ["notification-heartbeat", "notification-attempt"] {
        let text = match fs::read_to_string(dir.join(name)) {
            Ok(text) => text,
            Err(e) if e.kind() == io::ErrorKind::NotFound => continue,
            Err(e) => return Err(e),
        };
        let mut words = text.split_ascii_whitespace();
        if words.next() != Some(boot) { continue; }
        let age = words.next().and_then(|s| s.parse::<u64>().ok())
            .and_then(|stamp| now.checked_sub(stamp));
        if age.is_some_and(|seconds| seconds < 60) { return Ok(false); }
    }
    publish(dir, "notification-attempt", format!("{boot} {now}\n").as_bytes())?;
    Ok(true)
}

#[cfg(any(test, target_os = "android", target_os = "linux"))]
pub(super) fn rotate(dir: &Path) -> io::Result<()> {
    const LIMIT: u64 = 524288;
    const KEEP: usize = 131072;
    let path = dir.join("core.log");
    let metadata = fs::symlink_metadata(&path)?;
    if !metadata.is_file() || metadata.len() <= LIMIT { return Ok(()); }
    let mut options = OpenOptions::new();
    options.read(true).write(true);
    #[cfg(any(target_os = "android", target_os = "linux"))]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.custom_flags(O_NOFOLLOW);
    }
    let mut file = options.open(path)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if file.metadata()?.nlink() != 1 { return Ok(()); }
    }
    let size = file.metadata()?.len();
    if size <= LIMIT { return Ok(()); }
    file.seek(SeekFrom::End(-(KEEP as i64)))?;
    let mut bytes = vec![0; KEEP];
    file.read_exact(&mut bytes)?;
    publish(dir, "previous.log", &bytes)?;
    // The running core keeps its append descriptor. Preserve the inode and
    // defer truncation if another write was observed during the copy.
    if file.metadata()?.len() == size { file.set_len(0)?; }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sandbox(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("mc-{name}-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        dir
    }

    #[test]
    fn heartbeat_and_attempt_are_boot_scoped() {
        let dir = sandbox("leases");
        fs::write(dir.join("state"), "running\n").unwrap();
        let due = |now| should_notify(&dir, "boot", now).unwrap();
        assert!(!due(1));
        fs::write(dir.join("notification-on"), "").unwrap();
        assert!(due(2));
        assert!(!due(61));
        assert!(due(62));
        heartbeat(&dir, "boot", 110).unwrap();
        assert!(!due(169));
        assert!(due(170));
        heartbeat(&dir, "old", 229).unwrap();
        assert!(due(230));
        assert!(due(10)); // a future attempt must not suppress the next lease
        fs::write(dir.join("state"), "stopped\n").unwrap();
        assert!(!due(231));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn log_is_only_truncated_after_snapshot_commit() {
        let dir = sandbox("rotate");
        let live = dir.join("core.log");
        let previous = dir.join("previous.log");
        fs::write(&live, vec![1; 524288]).unwrap();
        rotate(&dir).unwrap();
        assert!(!previous.exists());
        let mut writer = OpenOptions::new().append(true).open(&live).unwrap();
        writer.write_all(b"end").unwrap();
        fs::create_dir(&previous).unwrap();
        assert!(rotate(&dir).is_err());
        assert_eq!(fs::metadata(&live).unwrap().len(), 524291);
        fs::remove_dir(&previous).unwrap();
        rotate(&dir).unwrap();
        let tail = fs::read(&previous).unwrap();
        assert_eq!(tail.len(), 131072);
        assert!(tail.ends_with(b"end"));
        writer.write_all(b"next").unwrap();
        drop(writer);
        assert_eq!(fs::read(&live).unwrap(), b"next");
        fs::remove_dir_all(dir).unwrap();
    }
}
