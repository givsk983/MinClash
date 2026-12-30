//! Supervisor of the share core. It runs apart from the phone's session, takes
//! none of its locks and keeps every record in its own directory, so stopping
//! either side cannot touch the other. Clients are taken over only while the
//! core works. The blocking rules come first and go last.
//!
//! `run` is a guardian that only waits. It forks the supervisor itself and
//! replaces it after a crash, since nothing outside looks after this side.
use super::target::SHARE;
use std::collections::BTreeSet;

const LEAVE_MS: u64 = 2000;
#[cfg(any(target_os = "android", target_os = "linux"))]
const CHECK_MS: u64 = 15000;
/// Catches clients while the TUN is gone, before the phone's tables could.
const FALLBACK: [&str; 6] = ["unreachable", "default", "metric", "9999", "table", "20883"];

#[derive(Clone, Copy, Debug, PartialEq)]
enum Presence { Idle, Leaving, Serving }

/// Which downstreams are served. Android's forwarding rule needs an upstream,
/// the LAN route does not. The rule admits an interface and the route keeps it,
/// so losing the upstream never looks like closing the hotspot.
#[derive(Default)]
struct Tracker { active: BTreeSet<String>, missing: Option<u64> }

impl Tracker {
    fn observe(&mut self, now: u64, forwarding: &str, lans: &str) -> Presence {
        let lans: BTreeSet<_> = lans.lines().collect();
        let next: BTreeSet<String> = forwarding.lines().map(str::to_owned)
            .chain(self.active.iter().cloned()).filter(|dev| lans.contains(dev.as_str())).collect();
        if next.is_empty() && !self.active.is_empty() {
            if now - *self.missing.get_or_insert(now) < LEAVE_MS { return Presence::Leaving; }
        }
        self.missing = None;
        self.active = next;
        if self.active.is_empty() { Presence::Idle } else { Presence::Serving }
    }

    fn list(&self) -> String { self.active.iter().map(String::as_str).collect::<Vec<_>>().join("\n") }
}

/// The first restart after a crash is immediate. Repeated failures back off.
#[derive(Default)]
struct Retry { failures: u32, until: u64 }

impl Retry {
    fn failed(&mut self, now: u64) {
        self.until = now + match self.failures { 0 => 0, n => 1000 << (n - 1).min(3) };
        self.failures += 1;
    }
    fn healthy(&mut self) { *self = Self::default(); }
}

/// What table 20883 still lacks: the fallback and the TUN default. None means
/// that somebody else uses the table.
fn table_gaps(rows: &str) -> Option<(bool, bool)> {
    let (mut fallback, mut tun) = (true, true);
    for row in rows.lines().filter(|row| !row.trim().is_empty()) {
        let fields: Vec<_> = row.split_ascii_whitespace().collect();
        match fields.as_slice() {
            ["unreachable", "default", rest @ ..] if rest.windows(2).any(|w| w == ["metric", "9999"]) => fallback = false,
            ["default", "dev", dev, ..] if *dev == SHARE.tun => tun = false,
            _ => return None,
        }
    }
    Some((fallback, tun))
}

/// Both TUN subnets are routed by the main table, so nobody else may hold ours.
/// `running` tells whether minclash1 can already belong to our core.
fn conflict(addresses: &str, links: &str, running: bool) -> Option<&'static str> {
    let taken = addresses.lines().any(|row| {
        let fields: Vec<_> = row.split_ascii_whitespace().collect();
        matches!(fields.as_slice(), [_, dev, "inet" | "inet6", address, ..] if *dev != SHARE.tun
            && (address.starts_with("198.19.") || address.starts_with("fdfe:dcba:9877:")))
    });
    if taken { return Some("address"); }
    (!running && !links.trim().is_empty()).then_some("device")
}

fn link_up(row: &str) -> bool {
    row.split_once('<').and_then(|(_, rest)| rest.split_once('>'))
        .is_some_and(|(flags, _)| flags.split(',').any(|flag| flag == "UP"))
}

/// A crash is answered at once, and at most every 30 seconds while it repeats.
fn next_delay(last: u64, alive_ms: u64) -> u64 {
    if alive_ms > 60000 { 0 } else { (last * 2).clamp(1000, 30000) }
}

/// Accelerated traffic never reaches iptables, so it can be neither taken over
/// nor blocked.
fn acceleration(poll: Option<&str>) -> Option<&'static str> {
    match poll {
        Some("false") => None,
        Some("true") => Some("bpf"),
        Some(_) => Some("bpf_unknown"),
        None => Some("offload"),
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
mod native {
    use super::*;
    use super::super::{controller, core_manager, core_process, firewall, maintenance, matches_core, netlink, process_stamp,
                       resident, settings};
    use std::fs::{self, File, OpenOptions};
    use std::io;
    use std::os::fd::AsRawFd;
    use std::os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt};
    use std::os::unix::process::CommandExt;
    use std::path::{Path, PathBuf};
    use std::process::{Child, Command, Stdio};
    use std::time::{Duration, Instant};

    unsafe extern "C" {
        fn flock(fd: i32, operation: i32) -> i32;
        fn setsid() -> i32;
        fn fcntl(fd: i32, cmd: i32, ...) -> i32;
        fn kill(pid: i32, signal: i32) -> i32;
        fn fork() -> i32;
        fn waitpid(pid: i32, status: *mut i32, options: i32) -> i32;
    }

    const BOTH: [&str; 2] = ["-4", "-6"];

    fn remove(path: &Path) -> bool {
        match fs::remove_file(path) {
            Ok(()) => true,
            Err(e) => e.kind() == io::ErrorKind::NotFound,
        }
    }

    fn lock(dir: &Path, wait: Duration) -> Option<File> {
        let file = OpenOptions::new().write(true).create(true).truncate(false).mode(0o600)
            .custom_flags(maintenance::O_NOFOLLOW).open(dir.join("daemon.lock")).ok()?;
        let end = Instant::now() + wait;
        while unsafe { flock(file.as_raw_fd(), 2 | 4) } != 0 {
            if Instant::now() >= end { return None; }
            std::thread::sleep(Duration::from_millis(50));
        }
        Some(file)
    }

    /// The live supervisor of this boot, never a reused PID.
    fn daemon(dir: &Path, boot: &str) -> Option<u32> {
        let record = fs::read_to_string(dir.join("daemon.pid")).ok()?;
        let record = record.trim_end().strip_suffix(" rust")?;
        let pid = record.split(' ').next()?.parse().ok()?;
        matches_core(record, boot, pid, &fs::read(format!("/proc/{pid}/stat")).ok()?).then_some(pid)
    }

    /// Every import replaces the file, so a new one has another identity.
    fn profile(dir: &Path) -> Option<(u64, i64, i64)> {
        let file = fs::metadata(dir.join("rust-trial/profile.yaml")).ok()?;
        Some((file.ino(), file.mtime(), file.mtime_nsec()))
    }

    fn clear_table() -> bool {
        BOTH.iter().all(|family| {
            let Some(rows) = firewall::ip(family, &["route", "show", "table", SHARE.table]) else { return false };
            !matches!(table_gaps(&rows), Some((false, _)))
                || firewall::ip(family, &[&["route", "del"][..], &FALLBACK].concat()).is_some()
        })
    }

    /// Stop serving but keep the blocking rules.
    fn release(dir: &Path, boot: &str) -> bool {
        let rules = firewall::share("clean", dir, boot, "-").is_some();
        let core = dir.to_str().and_then(|data| core_manager::retire(data, boot)).is_some();
        // Rules still pointing at the table need its fallback.
        rules && core && clear_table()
    }

    /// Hardware and BPF acceleration, journalled in the share directory.
    fn offload(dir: &Path, boot: &str, action: &str) -> Option<String> {
        settings::run("hotspot-settings", action, dir.to_str()?, boot, &resident::uptime()?.to_string())
    }

    /// `pause` means that the same switch will be served again soon, so the
    /// acceleration settings stay. Some devices only read them on reboot.
    fn teardown(dir: &Path, boot: &str, pause: bool) -> bool {
        // Unblocking restores native sharing, so do it only after the rest.
        if !release(dir, boot) || firewall::share("unguard", dir, boot, "-").is_none() { return false; }
        if !pause {
            if offload(dir, boot, "restore").is_none() { return false; }
            for name in ["hotspot-offload-applied", "hotspot-offload-checked", "hotspot-bpf-check"] {
                if !remove(&dir.join(name)) { return false; }
            }
        }
        remove(&dir.join("daemon.pid")) && remove(&dir.join("status"))
    }

    fn wanted(dir: &Path, module: &str) -> bool {
        dir.join("on").is_file() && core_manager::enabled(Path::new(module)).is_some()
    }

    fn settle(dir: &Path, module: &str, boot: &str) -> bool {
        for _ in 0..5 {
            if teardown(dir, boot, wanted(dir, module)) { return true; }
            std::thread::sleep(Duration::from_millis(500));
        }
        false
    }

    struct Supervisor<'a> {
        module: &'a str,
        dir: PathBuf,
        boot: &'a str,
        clock: Instant,
        tracker: Tracker,
        presence: Presence,
        retry: Retry,
        child: Option<Child>,
        loaded: Option<(u64, i64, i64)>,
        started: Option<u64>,
        ready: Option<u64>,
        checked: u64,
        bad: u32,
        prepared: bool,
        watch: netlink::Watch,
    }

    impl Supervisor<'_> {
        fn now(&self) -> u64 { self.clock.elapsed().as_millis() as u64 }

        fn publish(&self, state: &str, reason: &str, guard: &str) {
            let devices = self.tracker.list().replace('\n', ",");
            let line = format!("{} {state} {reason} {guard} {}\n", self.boot, if devices.is_empty() { "-" } else { &devices });
            if fs::read_to_string(self.dir.join("status")).is_ok_and(|old| old == line) { return; }
            if maintenance::publish(&self.dir, "status", line.as_bytes()).is_err() {
                eprintln!("Cannot publish the share status.");
            }
        }

        /// Blocking is on unless it was turned off. It must not wait for a core.
        fn guard(&self, input: &str) -> String {
            let action = if self.dir.join("guard-off").exists() { "unguard" } else { "guard" };
            firewall::share(action, &self.dir, self.boot, input).unwrap_or_else(|| "error".into())
        }

        fn reap(&mut self) {
            if let Some(mut child) = self.child.take() {
                let _ = child.kill();
                let _ = child.wait();
            }
        }

        fn drop_core(&mut self, now: u64, why: &str) {
            eprintln!("Share core stopped: {why}.");
            if self.dir.to_str().and_then(|data| core_manager::retire(data, self.boot)).is_none() {
                eprintln!("Cannot confirm that the share core has exited.");
            }
            self.reap();
            (self.started, self.ready, self.bad) = (None, None, 0);
            self.retry.failed(now);
        }

        fn conflict(&self, running: bool) -> Option<&'static str> {
            let Some(addresses) = firewall::ip("-o", &["addr", "show"]) else { return Some("address") };
            // A missing link is an error for ip, and the only expected one.
            let links = firewall::ip("-o", &["link", "show", "dev", SHARE.tun]).unwrap_or_default();
            conflict(&addresses, &links, running)
        }

        fn routes(&self) -> bool {
            BOTH.iter().all(|family| {
                let Some((fallback, tun)) = firewall::ip(family, &["route", "show", "table", SHARE.table])
                    .and_then(|rows| table_gaps(&rows)) else { return false };
                (!fallback || firewall::ip(family, &[&["route", "add"][..], &FALLBACK].concat()).is_some())
                    && (!tun || firewall::ip(family, &["route", "add", "default", "dev", SHARE.tun, "table", SHARE.table]).is_some())
            })
        }

        /// Cached for 15 seconds. Both values are global Android settings.
        fn acceleration(&self) -> Option<&'static str> {
            acceleration(offload(&self.dir, self.boot, "poll").as_deref())
        }

        /// One pass. Returns how long to sleep unless the network changes.
        fn step(&mut self) -> u64 {
            let now = self.now();
            // A failed read is not a closed hotspot.
            if let Some((forwarding, lans)) = netlink::shared_lans() {
                self.presence = self.tracker.observe(now, &forwarding, &lans);
            }
            if self.presence == Presence::Leaving { return 500; }
            if self.presence == Presence::Idle {
                let guard = self.guard("-");
                let done = release(&self.dir, self.boot);
                self.reap();
                (self.started, self.ready) = (None, None);
                self.retry.healthy();
                if !done { self.publish("error", "cleanup", &guard); return 1000; }
                self.publish("waiting", "none", &guard);
                // Android reads these when tethering starts, so set them early.
                if !self.prepared { self.prepared = self.acceleration().is_none(); }
                return CHECK_MS;
            }
            let input = self.tracker.list();
            let guard = self.guard(&input);
            if !self.dir.join("rust-trial/profile.yaml").is_file() {
                let done = release(&self.dir, self.boot);
                self.reap();
                self.publish("error", if done { "profile" } else { "cleanup" }, &guard);
                return 3000;
            }
            let Some(running) = core_manager::live(&self.dir, self.boot) else {
                self.publish("error", "session", &guard);
                return 1000;
            };
            let Some(pid) = running else { return self.start(now, &guard) };
            if self.started.is_none() {
                // Left by a supervisor that died. Keep it if it still answers.
                self.started = Some(now);
                self.loaded = profile(&self.dir);
                self.watch.follow(pid);
            } else if self.loaded != profile(&self.dir) {
                self.drop_core(now, "its profile was replaced");
                self.retry.healthy();
                return 0;
            }
            let answers = || controller::check(&self.dir, self.boot, pid, true) == "ok";
            if self.ready.is_none() {
                let up = firewall::ip("-o", &["link", "show", "dev", SHARE.tun]).is_some_and(|row| link_up(&row));
                if !up || !answers() {
                    if now - self.started.unwrap_or(now) > 20000 { self.drop_core(now, "it did not become ready"); return 0; }
                    self.publish("starting", "none", &guard);
                    return 100;
                }
                (self.ready, self.checked, self.bad) = (Some(now), now, 0);
            } else if now - self.checked >= CHECK_MS || self.bad > 0 {
                self.checked = now;
                let _ = maintenance::rotate(&self.dir);
                if answers() {
                    self.bad = 0;
                    if self.ready.is_some_and(|since| now - since > 30000) { self.retry.healthy(); }
                } else {
                    self.bad += 1;
                    if self.bad > 1 { self.drop_core(now, "its controller did not answer"); return 0; }
                    return 1000;
                }
                if let Some(reason) = self.conflict(true) {
                    let _ = firewall::share("clean", &self.dir, self.boot, "-");
                    self.publish("error", reason, &guard);
                    return 5000;
                }
            }
            if let Some(reason) = self.acceleration() {
                let _ = firewall::share("clean", &self.dir, self.boot, "-");
                self.publish("error", reason, &guard);
                return 3000;
            }
            if !self.routes() {
                self.publish("error", "routes", &guard);
                return 1000;
            }
            let mut mode = firewall::share("ready", &self.dir, self.boot, &input);
            if mode.as_deref() == Some("changed") {
                mode = firewall::share("clean", &self.dir, self.boot, "-")
                    .and_then(|_| firewall::share("install", &self.dir, self.boot, &input));
                // A half-finished install must not look like a takeover.
                if mode.is_none() { let _ = firewall::share("clean", &self.dir, self.boot, "-"); }
            }
            match mode.as_deref() {
                Some("full") => self.publish("active", "none", &guard),
                Some("ipv4") => self.publish("active_ipv4", "none", &guard),
                _ => { self.publish("error", "firewall", &guard); return 1000; }
            }
            CHECK_MS.saturating_sub(self.now() - self.checked).max(100)
        }

        fn start(&mut self, now: u64, guard: &str) -> u64 {
            if self.started.is_some() { self.drop_core(now, "it exited"); }
            // Without blocking, a missing core means native sharing at once.
            if guard == "off" && firewall::share("clean", &self.dir, self.boot, "-").is_none() {
                self.publish("error", "cleanup", guard);
                return 1000;
            }
            let wanted = profile(&self.dir);
            // A new profile must not wait for the failures of the last one.
            if self.loaded != wanted { self.retry.healthy(); }
            if now < self.retry.until {
                self.publish("retrying", "core", guard);
                return self.retry.until - now;
            }
            if let Some(reason) = self.conflict(false) {
                self.publish("error", reason, guard);
                return 3000;
            }
            self.publish("starting", "none", guard);
            self.loaded = wanted;
            let child = self.dir.to_str().and_then(|data| {
                core_manager::retire(data, self.boot)?;
                core_manager::start_share(self.module, data, self.boot)
            });
            let Some(child) = child else {
                eprintln!("Cannot start the share core.");
                self.retry.failed(now);
                return self.retry.until.saturating_sub(now).max(100);
            };
            self.watch.follow(child.id());
            self.child = Some(child);
            self.started = Some(now);
            // Takes a few hundred milliseconds. The core starts meanwhile.
            let _ = self.acceleration();
            100
        }
    }

    fn serve(module: &str, dir: &Path, boot: &str) -> Option<()> {
        let stat = fs::read("/proc/self/stat").ok()?;
        let stamp = std::str::from_utf8(process_stamp(&stat)?).ok()?;
        let mut watch = netlink::Watch::network_only()?;
        // Before the PID is visible, so that a stop request is never fatal.
        watch.stop_on_signals()?;
        maintenance::publish(dir, "daemon.pid", format!("{} {stamp} {boot} rust\n", std::process::id()).as_bytes()).ok()?;
        let mut it = Supervisor {
            module, dir: dir.into(), boot, watch, clock: Instant::now(), tracker: Tracker::default(),
            presence: Presence::Idle, retry: Retry::default(), child: None, loaded: None, started: None, ready: None,
            checked: 0, bad: 0, prepared: false,
        };
        // A restarted supervisor continues with the interfaces it still owns
        // instead of dropping them until the upstream returns.
        if fs::read_to_string(dir.join("hotspot-owned")).is_ok_and(|owner| owner.trim_end() == boot) {
            if let Some(list) = fs::read_to_string(dir.join("hotspot-interfaces")).ok()
                .filter(|text| firewall::devices(text.trim_end()).is_ok()) {
                it.tracker.active = list.lines().map(str::to_owned).collect();
            }
        }
        while wanted(dir, module) {
            // Subscribe before sampling, so no change is lost in between.
            it.watch.arm(0);
            let wait = it.step();
            it.watch.arm(wait);
            if it.watch.finish(false) == 4 { break; }
        }
        let done = settle(dir, module, boot);
        it.reap();
        if !done { it.publish("error", "cleanup", "unknown"); }
        done.then_some(())
    }

    fn run(module: &str, data: &str, boot: &str) -> Option<String> {
        let dir = Path::new(data).join("share");
        // Shared with the forked supervisor, closed in the core. It is free
        // only after both processes are gone.
        let _lock = lock(&dir, Duration::from_secs(1))?;
        let mut delay = 0;
        loop {
            let began = Instant::now();
            // Nothing here has started a thread.
            let pid = unsafe { fork() };
            if pid < 0 { return None; }
            if pid == 0 { std::process::exit(if serve(module, &dir, boot).is_some() { 0 } else { 1 }); }
            let mut status = 1;
            while unsafe { waitpid(pid, &mut status, 0) } < 0 {
                if io::Error::last_os_error().kind() != io::ErrorKind::Interrupted { return None; }
            }
            if status == 0 { return Some("off".into()); }
            eprintln!("The share supervisor ended unexpectedly.");
            if began.elapsed() > Duration::from_secs(60) { delay = 0; }
            let end = Instant::now() + Duration::from_millis(delay);
            // The blocking rules stay in the meantime.
            while wanted(&dir, module) && Instant::now() < end { std::thread::sleep(Duration::from_millis(200)); }
            if !wanted(&dir, module) { return settle(&dir, module, boot).then(|| "off".into()); }
            delay = next_delay(delay, began.elapsed().as_millis() as u64);
        }
    }

    /// Whether the running supervisor belongs to this component version.
    fn same_program(pid: u32) -> bool {
        matches!((fs::read_link(format!("/proc/{pid}/exe")), std::env::current_exe()), (Ok(a), Ok(b)) if a == b)
    }

    fn start(module: &str, data: &str, boot: &str) -> Option<String> {
        let root = Path::new(data);
        // One owner for the shared chains and priorities, and strict DNS on the
        // phone rejects the share core's own lookups. The caller has asked the
        // protection helper, since a saved policy can also be a disabled one.
        for (name, reason) in [("hotspot-on", "hotspot"), ("hotspot-owned", "hotspot"), ("hotspot-guard-state", "hotspot"),
                               ("hotspot-offload", "hotspot"), ("protection-owned", "protection")] {
            if fs::symlink_metadata(root.join(name)).is_ok() { return Some(format!("refused {reason}")); }
        }
        core_manager::enabled(Path::new(module))?;
        let dir = root.join("share");
        fs::DirBuilder::new().recursive(true).mode(0o700).create(dir.join("rust-trial")).ok()?;
        // Only turning it on may fail for the settings. A resumed switch blocks
        // clients first and retries them later.
        if !dir.join("on").is_file() && offload(&dir, boot, "apply").is_none() {
            let _ = offload(&dir, boot, "restore");
            return Some("refused offload".into());
        }
        OpenOptions::new().write(true).create(true).truncate(false).mode(0o600)
            .custom_flags(maintenance::O_NOFOLLOW).open(dir.join("on")).ok()?;
        if let Some(pid) = daemon(&dir, boot) {
            if same_program(pid) { return Some("running".into()); }
            // The component was switched underneath a running share.
            halt(&dir, boot)?;
        }
        let log = OpenOptions::new().create(true).append(true).mode(0o600)
            .custom_flags(maintenance::O_NOFOLLOW).open(dir.join("core.log")).ok()?;
        let mut cmd = Command::new(std::env::current_exe().ok()?);
        cmd.args(["--supervisor", "share", "run", module, data, boot])
            .stdin(Stdio::null()).stdout(Stdio::null()).stderr(log);
        // The caller may hold the phone's locks on inherited descriptors.
        unsafe {
            cmd.pre_exec(|| {
                for fd in 3..1024 { fcntl(fd, 2, 1); }
                if setsid() < 0 { return Err(io::Error::last_os_error()); }
                Ok(())
            });
        }
        cmd.spawn().ok()?;
        // A guardian that is waiting to restart also answers here.
        let end = Instant::now() + Duration::from_secs(3);
        while Instant::now() < end {
            if daemon(&dir, boot).is_some() { return Some("started".into()); }
            std::thread::sleep(Duration::from_millis(20));
        }
        None
    }

    /// End both processes and clean up. The switch decides what is restored.
    fn halt(dir: &Path, boot: &str) -> Option<()> {
        if let Some(pid) = daemon(dir, boot) {
            let reply = core_process::native::run("stop-daemon", &pid.to_string(), dir.to_str()?, boot);
            if reply.as_deref() == Some("unsupported") {
                // Older kernels lack pidfd. Check the identity before signalling.
                if daemon(dir, boot) == Some(pid) { unsafe { kill(pid as i32, 15); } }
                let end = Instant::now() + Duration::from_secs(15);
                while daemon(dir, boot) == Some(pid) && Instant::now() < end { std::thread::sleep(Duration::from_millis(50)); }
            }
        }
        // Repeat the cleanup, which is a no-op after an orderly exit.
        let _lock = lock(dir, Duration::from_secs(10))?;
        teardown(dir, boot, dir.join("on").is_file()).then_some(())
    }

    fn stop(data: &str, boot: &str, pause: bool) -> Option<String> {
        let dir = Path::new(data).join("share");
        if !dir.is_dir() { return Some("off".into()); }
        if !pause && !remove(&dir.join("on")) { return None; }
        halt(&dir, boot)?;
        Some(if pause { "paused" } else { "off" }.into())
    }

    /// Blocking is stored as an opt-out, so a lost file never weakens it.
    fn choose_guard(value: &str, data: &str, boot: &str) -> Option<String> {
        let dir = Path::new(data).join("share");
        fs::DirBuilder::new().recursive(true).mode(0o700).create(&dir).ok()?;
        let file = dir.join("guard-off");
        if value == "on" {
            if !remove(&file) { return None; }
        } else {
            OpenOptions::new().write(true).create(true).truncate(false).mode(0o600)
                .custom_flags(maintenance::O_NOFOLLOW).open(file).ok()?;
        }
        let Some(pid) = daemon(&dir, boot) else { return Some("saved".into()) };
        if unsafe { kill(pid as i32, 1) } != 0 { return Some("saved".into()); }
        let end = Instant::now() + Duration::from_secs(3);
        while Instant::now() < end {
            let record = fs::read_to_string(dir.join("status")).unwrap_or_default();
            if let Some(guard) = record.split_ascii_whitespace().nth(3) {
                if (guard == "off") == (value == "off") { return Some(guard.into()); }
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        None
    }

    /// After an import. Without clients the next core reads the new profile.
    fn reload(data: &str, boot: &str) -> Option<String> {
        let dir = Path::new(data).join("share");
        let Some(pid) = daemon(&dir, boot) else { return Some("saved".into()) };
        let before = core_manager::live(&dir, boot)?;
        if unsafe { kill(pid as i32, 1) } != 0 || before.is_none() { return Some("saved".into()); }
        let end = Instant::now() + Duration::from_secs(8);
        while Instant::now() < end {
            if core_manager::live(&dir, boot).is_some_and(|core| core != before) { return Some("reloaded".into()); }
            std::thread::sleep(Duration::from_millis(20));
        }
        None
    }

    fn status(data: &str, boot: &str) -> Option<String> {
        let dir = Path::new(data).join("share");
        let on = dir.join("on").is_file();
        let record = fs::read_to_string(dir.join("status")).unwrap_or_default();
        let fields: Vec<_> = record.split_ascii_whitespace().collect();
        let [state, reason, guard, devices] = match fields.as_slice() {
            [saved, rest @ ..] if *saved == boot && daemon(&dir, boot).is_some() => rest.try_into().ok()?,
            _ if on => ["stopped", "none", "unknown", "-"],
            _ => ["off", "none", "off", "-"],
        };
        let core = core_manager::live(&dir, boot)?.map_or("-".into(), |pid| pid.to_string());
        // The supervisor may not have noticed yet. Never call a dead core active.
        let state = if core == "-" && state.starts_with("active") { "starting" } else { state };
        Some(format!("share_enabled={}\nshare_state={state}\nshare_reason={reason}\nshare_guard={guard}\n\
                      share_devices={devices}\nshare_core={core}\n", u8::from(on)))
    }

    pub(in super::super) fn command(args: &[&str]) -> Option<String> {
        if args.last().is_none_or(|boot| boot.is_empty() || boot.chars().any(char::is_whitespace)) { return None; }
        match args {
            ["run", module, data, boot] => run(module, data, boot),
            ["start", module, data, boot] => start(module, data, boot),
            ["stop", data, boot] => stop(data, boot, false),
            ["pause", data, boot] => stop(data, boot, true),
            ["guard", value @ ("on" | "off"), data, boot] => choose_guard(value, data, boot),
            ["reload", data, boot] => reload(data, boot),
            ["status", data, boot] => status(data, boot),
            _ => None,
        }
    }
}
#[cfg(any(target_os = "android", target_os = "linux"))]
pub(super) use native::command;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn losing_the_upstream_keeps_a_downstream() {
        let mut t = Tracker::default();
        // A LAN without forwarding is a local-only hotspot or not ready yet.
        assert_eq!(t.observe(0, "", "ap0"), Presence::Idle);
        assert_eq!(t.observe(1, "ap0", ""), Presence::Idle);
        assert_eq!(t.observe(2, "ap0", "ap0"), Presence::Serving);
        assert_eq!(t.observe(3, "", "ap0"), Presence::Serving);
        assert_eq!(t.list(), "ap0");
    }

    #[test]
    fn only_a_confirmed_exit_stops_the_core() {
        let mut t = Tracker::default();
        t.observe(0, "ap0\nrndis0", "ap0\nrndis0");
        assert_eq!(t.observe(10, "rndis0", "rndis0"), Presence::Serving);
        assert_eq!(t.list(), "rndis0");
        assert_eq!(t.observe(20, "", ""), Presence::Leaving);
        assert_eq!(t.list(), "rndis0");
        assert_eq!(t.observe(20 + LEAVE_MS - 1, "", ""), Presence::Leaving);
        assert_eq!(t.observe(2000, "", "rndis0"), Presence::Serving);
        assert_eq!(t.observe(3000, "", ""), Presence::Leaving);
        assert_eq!(t.observe(3000 + LEAVE_MS, "", ""), Presence::Idle);
        assert_eq!(t.list(), "");
    }

    #[test]
    fn first_restart_is_immediate_and_later_ones_are_bounded() {
        let mut r = Retry::default();
        let delays: Vec<_> = (0..7).map(|_| { r.failed(100); r.until - 100 }).collect();
        assert_eq!(delays, [0, 1000, 2000, 4000, 8000, 8000, 8000]);
        r.healthy();
        r.failed(5);
        assert_eq!(r.until, 5);
    }

    #[test]
    fn a_crashing_supervisor_is_replaced_at_once_and_then_less_often() {
        let mut delay = 0;
        let waits: Vec<_> = (0..7).map(|_| { let now = delay; delay = next_delay(delay, 5); now }).collect();
        assert_eq!(waits, [0, 1000, 2000, 4000, 8000, 16000, 30000]);
        assert_eq!(next_delay(30000, 60001), 0);
    }

    #[test]
    fn only_confirmed_software_forwarding_may_be_taken_over() {
        assert_eq!(acceleration(Some("false")), None);
        assert_eq!([Some("true"), Some("unknown"), None].map(acceleration),
                   [Some("bpf"), Some("bpf_unknown"), Some("offload")]);
    }

    #[test]
    fn a_foreign_route_in_the_table_is_never_adopted() {
        assert_eq!(table_gaps(""), Some((true, true)));
        assert_eq!(table_gaps("default dev minclash1 scope link \nunreachable default metric 9999 \n"), Some((false, false)));
        assert_eq!(table_gaps("unreachable default dev lo metric 9999 pref medium\n"), Some((false, true)));
        for foreign in ["default dev minclash0", "default via 10.0.0.1 dev minclash1", "10.0.0.0/8 dev minclash1",
                        "unreachable default", "unreachable default metric 10"] {
            assert_eq!(table_gaps(foreign), None, "{foreign}");
        }
        assert_eq!((FALLBACK[5], SHARE.table_id.to_string().as_str()), (SHARE.table, SHARE.table));
    }

    #[test]
    fn address_and_device_collisions_are_reported() {
        let own = "9: minclash1    inet 198.19.0.1/30 scope global minclash1\\ valid_lft forever\n";
        let phone = "8: minclash0    inet 198.18.0.1/30 scope global minclash0\\ valid_lft forever\n";
        assert_eq!(conflict(phone, "", false), None);
        assert_eq!(conflict(&format!("{phone}{own}"), "9: minclash1: <UP>", true), None);
        assert_eq!(conflict(phone, "9: minclash1: <UP>", false), Some("device"));
        for row in [phone.replace("198.18", "198.19"), "4: tun0    inet6 fdfe:dcba:9877::5/126 scope global".into()] {
            assert_eq!(conflict(&row, "", false), Some("address"));
        }
        assert!(link_up("9: minclash1: <POINTOPOINT,NOARP,UP,LOWER_UP> mtu 1500"));
        assert!(!link_up("9: minclash1: <POINTOPOINT,NOARP,LOWER_UP> mtu 1500"));
        assert!(!link_up(""));
    }
}
