//! Serialized by hotspot.lock. Never pass Binder a root-only log descriptor.
use std::{fs, path::Path, process::{Command, Stdio}};

struct Settings<'a> {
    dir: &'a Path,
    boot: &'a str,
    now: u64,
    replay: bool,
}

fn command(binary: &str, args: &[&str]) -> Option<String> {
    let mut cmd = if Path::new("/system/bin/timeout").exists() {
        Command::new("/system/bin/timeout")
    } else {
        let applet = std::env::var_os("MINCLASH_TIMEOUT_APPLET")
            .filter(|path| Path::new(path).is_absolute()).unwrap_or_else(|| "/system/bin/toybox".into());
        let mut cmd = Command::new(applet);
        cmd.arg("timeout");
        cmd
    };
    let output = cmd.args(["-s", "KILL", "5", binary]).args(args)
        .stdin(Stdio::null()).stderr(Stdio::piped()).output().ok()?;
    if !output.status.success() { return None; }
    if binary == "/system/bin/dumpsys" {
        return Some(String::from_utf8_lossy(&output.stdout).trim_end().to_owned());
    }
    Some(String::from_utf8(output.stdout).ok()?.trim_end().to_owned())
}

const KEYS: [(&str, &str, &str, &str); 2] = [
    ("/system/bin/settings", "global", "tether_offload_disabled", "1"),
    ("/system/bin/device_config", "connectivity", "override_tether_enable_bpf_offload", "false"),
];

fn valid(value: &str) -> bool {
    !value.is_empty() && value.len() <= 64 && value.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
}

impl Settings<'_> {
    fn save(&self, name: &str, data: &str) -> Option<()> {
        super::maintenance::publish(self.dir, name, data.as_bytes()).ok()
    }

    fn load(&self, name: &str) -> Option<String> {
        fs::read_to_string(self.dir.join(name)).ok()
    }

    fn count(&self) -> usize {
        if self.replay {
            if self.dir.join("bpf").exists() { 2 } else { 1 }
        } else {
            #[cfg(unix)]
            use std::os::unix::fs::PermissionsExt;
            #[cfg(not(unix))]
            return 1;
            #[cfg(unix)]
            if fs::metadata(KEYS[1].0).is_ok_and(|m| m.permissions().mode() & 0o111 != 0) { 2 } else { 1 }
        }
    }

    fn get(&self, i: usize) -> Option<String> {
        let (bin, ns, key, _) = KEYS[i];
        let value = if self.replay {
            self.load(["hardware", "bpf"][i])?.trim_end().to_owned()
        } else {
            command(bin, &["get", ns, key])?
        };
        valid(&value).then_some(value)
    }

    fn set(&self, i: usize, value: &str) -> Option<()> {
        let (bin, ns, key, _) = KEYS[i];
        if !valid(value) { return None; }
        if self.replay {
            if self.load("blocked").is_some_and(|v| v.trim() == value) { return None; }
            self.save(["hardware", "bpf"][i], &format!("{value}\n"))?;
        } else if value == "null" {
            command(bin, &["delete", ns, key])?;
        } else {
            command(bin, &["put", ns, key, value])?;
        }
        (self.get(i)? == value).then_some(())
    }

    fn apply(&self, force: bool) -> Option<()> {
        let applied = self.load("hotspot-offload-applied").is_some_and(|v| v.trim_end() == self.boot);
        let saved = self.dir.join("hotspot-offload").try_exists().ok()?;
        if !force && saved && applied && self.recent("hotspot-offload-checked", 15).as_deref() == Some("ok") {
            return Some(());
        }
        let count = self.count();
        let mut current = [self.get(0)?, "null".into()];
        if count == 2 { current[1] = self.get(1)?; }
        let mut original = current.clone();
        let backup = if saved { Some(self.load("hotspot-offload")?) } else { None };
        if let Some(backup) = &backup {
            let mut lines = backup.lines();
            original = [lines.next()?.into(), lines.next().unwrap_or("null").into()];
            if lines.next().is_some() || original.iter().any(|v| !v.is_empty() && !valid(v)) {
                return None;
            }
            // Preserve a later system/user choice even if the next periodic
            // check has to disable acceleration again before sharing stops.
            for i in 0..count {
                if applied && current[i] != KEYS[i].3 { original[i] = current[i].clone(); }
            }
            if count == 1 && !matches!(original[1].as_str(), "" | "null" | "false") { return None; }
        }
        let snapshot = format!("{}\n{}\n", original[0], original[1]);
        if backup.as_ref() != Some(&snapshot) {
            self.save("hotspot-offload", &snapshot)?;
        }
        for i in 0..count {
            let target = KEYS[i].3;
            if force || current[i] != target { self.set(i, target)?; }
        }
        if !applied { self.save("hotspot-offload-applied", &format!("{}\n", self.boot))?; }
        self.save("hotspot-offload-checked", &format!("{} ok {}\n", self.boot, self.now))
    }

    fn restore(&self) -> Option<()> {
        let path = self.dir.join("hotspot-offload");
        if !path.try_exists().ok()? { return Some(()); }
        let saved = self.load("hotspot-offload")?;
        let mut lines = saved.lines();
        let originals = [lines.next()?, lines.next().unwrap_or("null")];
        if lines.next().is_some() { return None; }
        let count = self.count();
        for i in 0..count {
            let value = if originals[i].is_empty() { "null" } else { originals[i] };
            if self.get(i)? == KEYS[i].3 && value != KEYS[i].3 { self.set(i, value)?; }
        }
        if count == 1 && !matches!(originals[1], "" | "null" | "false") { return None; }
        fs::remove_file(path).ok()
    }

    fn recent(&self, name: &str, ttl: u64) -> Option<String> {
        let text = self.load(name)?;
        let mut words = text.split_ascii_whitespace();
        if words.next()? != self.boot { return None; }
        let value = words.next()?;
        let when = words.next()?.parse().ok()?;
        (words.next().is_none() && self.now.checked_sub(when)? < ttl).then(|| value.to_owned())
    }

    fn bpf(&self) -> Option<String> {
        if let Some(state) = self.recent("hotspot-bpf-check", 30) {
            if matches!(state.as_str(), "true" | "false") { return Some(state); }
        }
        let dump = if self.replay { self.load("bpf-live") }
            else { command("/system/bin/dumpsys", &["tethering"]) };
        let live = dump.as_deref().unwrap_or("").lines().find_map(|line| {
            let mut words = line.split_ascii_whitespace();
            if words.next()? != "mIsBpfEnabled:" { return None; }
            words.next()
        });
        let state = match live {
            Some(v @ ("true" | "false")) => v,
            _ if self.replay || Path::new("/sys/fs/bpf/tethering").is_dir() => "unknown",
            _ => "false",
        };
        self.save("hotspot-bpf-check", &format!("{}\n{state}\n{}\n", self.boot, self.now))?;
        Some(state.into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserve_external_choice_across_poll_and_retry() {
        let dir = std::env::temp_dir().join(format!("mc-settings-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        let mut s = Settings { dir: &dir, boot: "fixture", now: 50, replay: true };
        s.save("hardware", "0").unwrap();
        s.save("bpf", "true").unwrap();
        s.apply(true).unwrap();
        s.save("hardware", "2").unwrap();
        s.now += 14;
        s.apply(false).unwrap();
        assert_eq!(s.get(0).unwrap(), "2");
        s.now += 1;
        s.apply(false).unwrap();
        assert_eq!(s.get(0).unwrap(), "1");
        s.save("blocked", "true").unwrap();
        assert!(s.restore().is_none());
        assert_eq!(s.get(0).unwrap(), "2");
        s.save("blocked", "").unwrap();
        s.restore().unwrap();
        assert_eq!(s.get(1).unwrap(), "true");
        assert!(s.load("hotspot-offload").is_none());
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn bpf_cache_expires_on_reboot_or_clock_regression() {
        let dir = std::env::temp_dir().join(format!("mc-bpf-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        let mut s = Settings { dir: &dir, boot: "a", now: 100, replay: true };
        assert_eq!(s.bpf().unwrap(), "unknown");
        s.save("bpf-live", "  mIsBpfEnabled: false\n").unwrap();
        s.now = 101;
        assert_eq!(s.bpf().unwrap(), "false");
        s.now = 99;
        assert_eq!(s.bpf().unwrap(), "false");
        s.save("bpf-live", "mIsBpfEnabled: true").unwrap();
        s.boot = "b";
        assert_eq!(s.bpf().unwrap(), "true");
        fs::remove_dir_all(dir).unwrap();
    }
}

pub(super) fn run(kind: &str, action: &str, data: &str, boot: &str, now: &str) -> Option<String> {
    if boot.is_empty() || boot.chars().any(char::is_whitespace) { return None; }
    let s = Settings { dir: Path::new(data), boot, now: now.parse().ok()?, replay: kind == "hotspot-settings-replay" };
    match action {
        "apply" => s.apply(true)?,
        "restore" => s.restore()?,
        "poll" => { s.apply(false)?; return s.bpf(); }
        "bpf" => return s.bpf(),
        _ => return None,
    }
    Some("done".into())
}
