//! MinClash controller requests and state publication for one core session.
use super::maintenance;
use std::{fs, io, path::Path};

fn valid_mode(mode: &str) -> bool {
    matches!(mode, "rule" | "global" | "direct")
}

fn status(header: &[u8]) -> Option<u16> {
    let end = header.windows(4).position(|w| w == b"\r\n\r\n")?;
    let mut fields = header[..end+2].split(|c| *c == b'\n').next()?
        .strip_suffix(b"\r")?.splitn(3, |c| *c == b' ');
    if !matches!(fields.next(), Some(b"HTTP/1.0" | b"HTTP/1.1")) { return None; }
    let code = fields.next()?;
    if code.len() != 3 || !code.iter().all(u8::is_ascii_digit) { return None; }
    if fields.next().is_some_and(|reason| reason.iter().any(|b| matches!(b, 0 | 10 | 13))) { return None; }
    std::str::from_utf8(code).ok()?.parse().ok()
}

fn update(dir: &Path, name: &str, value: &[u8]) -> io::Result<()> {
    if fs::read(dir.join(name)).is_ok_and(|v| v == value) { return Ok(()); }
    maintenance::publish(dir, name, value)
}

pub(super) fn valid_state(state: &str) -> bool {
    matches!(state, "starting" | "running" | "waiting_network" | "retrying" | "stopped" | "orphaned")
}

pub(super) fn phase(dir: &Path, state: &str) -> io::Result<()> {
    if !valid_state(state) || state == "running" {
        return Err(io::ErrorKind::InvalidInput.into());
    }
    match fs::remove_file(dir.join("controller-ready")) {
        Err(e) if e.kind() != io::ErrorKind::NotFound => return Err(e),
        _ => {}
    }
    update(dir, "state", format!("{state}\n").as_bytes())
}

// Startup waits for an uplink without a controller. An already healthy
// core can stay controllable offline, with the same waiting_network state.
fn publish(dir: &Path, session: &str, online: bool) -> io::Result<()> {
    let state = if online { "running\n" } else { "waiting_network\n" };
    update(dir, "state", state.as_bytes())?;
    update(dir, "controller-ready", session.as_bytes())
}

fn restore(dir: &Path, mut apply: impl FnMut(&str) -> bool) -> &'static str {
    let text = match fs::read_to_string(dir.join("mode")) {
        Ok(text) => text,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return "ok",
        Err(_) => return "mode",
    };
    let saved = text.trim_end_matches(['\r', '\n']).to_ascii_lowercase();
    let mode = saved.as_str();
    if mode.is_empty() { return "ok"; }
    if !valid_mode(mode) { return "ignored"; }
    if apply(mode) { "ok" } else { "mode" }
}

// The action lock serializes manual changes. Stage before PATCH so a
// rejected request never replaces the last acknowledged preference.
fn save(dir: &Path, mode: &str, apply: impl FnOnce() -> bool) -> io::Result<()> {
    if !valid_mode(mode) { return Err(io::ErrorKind::InvalidInput.into()); }
    let name = ".mode-pending";
    let path = dir.join(name);
    maintenance::publish(dir, name, format!("{mode}\n").as_bytes())?;
    let result = if apply() {
        fs::rename(&path, dir.join("mode"))
    } else {
        Err(io::ErrorKind::ConnectionAborted.into())
    };
    if result.is_err() { let _ = fs::remove_file(path); }
    result
}

#[cfg(any(target_os = "android", target_os = "linux"))]
#[path = "unix_socket.rs"]
mod unix_socket;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod native {
    use super::*;
    use std::io::{Read, Write};
    use std::os::unix::{fs::FileTypeExt, net::UnixStream};
    use std::time::{Instant, Duration};

    use super::unix_socket::{open, remaining};

    pub(crate) fn exchange(mut stream: UnixStream, header: &[u8], body: &[u8], until: Instant) -> io::Result<u16> {
        for mut bytes in [header, body] {
            while !bytes.is_empty() {
                stream.set_write_timeout(Some(remaining(until)?))?;
                match stream.write(bytes) {
                    Ok(0) => return Err(io::ErrorKind::WriteZero.into()),
                    Ok(n) => bytes = &bytes[n..],
                    Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                    Err(e) => return Err(e),
                }
            }
        }
        let mut reply = [0; 8192];
        let mut used = 0;
        while used < reply.len() {
            stream.set_read_timeout(Some(remaining(until)?))?;
            match stream.read(&mut reply[used..]) {
                Ok(0) => break,
                Ok(n) => used += n,
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                Err(e) => return Err(e),
            }
            if reply[..used].windows(4).any(|w| w == b"\r\n\r\n") {
                return status(&reply[..used]).ok_or_else(|| io::ErrorKind::InvalidData.into());
            }
        }
        Err(io::ErrorKind::InvalidData.into())
    }

    fn request(dir: &Path, pid: u32, mode: Option<&str>) -> bool {
        let until = Instant::now() + Duration::from_secs(2);
        let Some(stream) = open(&dir.join("control.sock"), Some(pid), until) else { return false; };
        if let Some(mode) = mode {
            if !valid_mode(mode) { return false; }
            let body = format!(r#"{{"mode":"{mode}"}}"#);
            let header = format!("PATCH /configs HTTP/1.0\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len());
            matches!(exchange(stream, header.as_bytes(), body.as_bytes(), until), Ok(204))
        } else {
            matches!(exchange(stream, b"GET /version HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n", &[], until), Ok(200))
        }
    }

    fn identity(dir: &Path, boot: &str, pid: u32) -> Option<String> {
        let record = fs::read_to_string(dir.join("core.pid")).ok()?;
        let stat = fs::read(format!("/proc/{pid}/stat")).ok()?;
        if !super::super::matches_core(&record, boot, pid, &stat) { return None; }
        let stamp = super::super::process_stamp(&stat)?;
        Some(format!("{boot}:{pid}:{}", std::str::from_utf8(stamp).ok()?))
    }

    pub(crate) fn ready(dir: &Path, session: &str) -> bool {
        session != "-" && fs::read_to_string(dir.join("controller-ready")).is_ok_and(|s| s == session)
            && fs::symlink_metadata(dir.join("control.sock")).is_ok_and(|m| m.file_type().is_socket())
    }

    pub(crate) fn check(dir: &Path, boot: &str, pid: u32, restored: bool) -> &'static str {
        let Some(session) = identity(dir, boot, pid) else { return "controller" };
        if !request(dir, pid, None) { return "controller"; }
        if restored { return "ok"; }
        restore(dir, |mode| identity(dir, boot, pid).as_ref() == Some(&session) && request(dir, pid, Some(mode)))
    }

    pub(crate) fn report(dir: &Path, boot: &str, pid: u32, sample: &str, network: &str) -> Option<()> {
        let session = identity(dir, boot, pid)?;
        match (sample, network) {
            ("ok", "online" | "offline") => publish(dir, &session, network == "online").ok(),
            ("controller" | "mode" | "route", _) => phase(dir, "starting").ok(),
            _ => None,
        }
    }

    pub(crate) fn switch(dir: &Path, boot: &str, mode: &str) -> Option<String> {
        let pid = super::super::core_manager::live(dir, boot)??;
        let session = identity(dir, boot, pid)?;
        if !ready(dir, &session) { return None; }
        save(dir, mode, || request(dir, pid, Some(mode)) && identity(dir, boot, pid).as_ref() == Some(&session)).ok()?;
        Some("applied".into())
    }
}
#[cfg(any(target_os = "android", target_os = "linux"))]
pub(crate) use native::{check, ready, report, switch};
#[cfg(any(target_os = "android", target_os = "linux"))]
#[allow(unused_imports)]
pub(crate) use native::exchange;

#[cfg(test)]
mod tests {
    use super::*;

    fn sandbox(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("minclash-{name}-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        dir
    }

    #[test]
    fn require_complete_controller_response() {
        assert_eq!(status(b"HTTP/1.0 200 OK\r\nContent-Length: 0\r\n\r\n"), Some(200));
        assert_eq!(status(b"HTTP/1.1 204 No Content\r\n\r\n"), Some(204));
        assert_eq!(status(b"HTTP/1.1 400 Bad Request\r\n\r\nHTTP/1.1 204 OK"), Some(400));
        for bad in ["HTTP/1.0 200 OK\r\n", "HTTP/1.0 2040 OK\r\n\r\n", "HTTP/1.0 +20 OK\r\n\r\n",
                    "HTTP/1.1 204 OK\nX: foo\r\n\r\n", "HTTP/2 200 OK\r\n\r\n"] {
            assert_eq!(status(bad.as_bytes()), None);
        }
    }

    #[test]
    fn failed_patch_preserves_the_previous_preference() {
        let dir = sandbox("preference");
        save(&dir, "rule", || true).unwrap();
        assert!(save(&dir, "global", || false).is_err());
        assert!(save(&dir, "bad", || panic!("invalid mode sent")).is_err());
        assert_eq!(fs::read_to_string(dir.join("mode")).unwrap(), "rule\n");
        assert!(!dir.join(".mode-pending").exists());
        save(&dir, "direct", || true).unwrap();
        assert_eq!(restore(&dir, |mode| mode == "direct"), "ok");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn only_restore_known_modes_and_retry_rejections() {
        let dir = sandbox("restore");
        assert_eq!(restore(&dir, |_| panic!()), "ok");
        for invalid in ["invalid", "global\nrule", "direct\"}"] {
            fs::write(dir.join("mode"), invalid).unwrap();
            assert_eq!(restore(&dir, |_| panic!()), "ignored");
        }
        fs::write(dir.join("mode"), "Global\r\n").unwrap();
        assert_eq!(restore(&dir, |mode| mode == "global"), "ok");
        fs::write(dir.join("mode"), "global\n").unwrap();
        assert_eq!(restore(&dir, |_| false), "mode");
        assert_eq!(restore(&dir, |mode| mode == "global"), "ok");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn distinguish_offline_controller_from_boot_wait() {
        let dir = sandbox("phase");
        let marker = dir.join("controller-ready");
        let state = || fs::read_to_string(dir.join("state")).unwrap();
        assert!(phase(&dir, "running").is_err());
        assert!(phase(&dir, "unknown").is_err());
        phase(&dir, "waiting_network").unwrap();
        assert!(!marker.exists());
        publish(&dir, "boot:42:10", false).unwrap();
        assert_eq!(state(), "waiting_network\n");
        assert_eq!(fs::read_to_string(&marker).unwrap(), "boot:42:10");
        for next in ["starting", "retrying", "orphaned", "stopped"] {
            publish(&dir, "boot:43:11", true).unwrap();
            assert_eq!(state(), "running\n");
            assert_eq!(fs::read_to_string(&marker).unwrap(), "boot:43:11");
            phase(&dir, next).unwrap();
            assert!(!marker.exists());
            assert_eq!(state().trim(), next);
        }
        fs::remove_dir_all(dir).unwrap();
    }
}
