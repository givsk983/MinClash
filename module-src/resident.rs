//! Foreground health loop. The original daemon PID remains the shell that
//! owns the locks and cleanup traps. Its Rust child has only an anonymous
//! control socket, created before taking the daemon lock or launching a core.
use std::io::{self, BufRead, BufReader, Write};
use std::os::fd::{AsFd, AsRawFd, OwnedFd};
use std::os::unix::net::UnixStream;
use std::os::unix::process::CommandExt;
use std::path::Path;
use std::process::{Child, Command, Stdio};
use super::netlink::Watch;

unsafe extern "C" {
    fn dup2(old: i32, new: i32) -> i32;
    fn fcntl(fd: i32, cmd: i32, ...) -> i32;
    fn getppid() -> i32;
    fn prctl(option: i32, ...) -> i32;
}

// Also cover a parent dying between fork and installing PR_SET_PDEATHSIG.
fn follow_parent(cmd: &mut Command) {
    let parent = std::process::id() as i32;
    unsafe {
        cmd.pre_exec(move || {
            if prctl(1, 9usize, 0usize, 0usize, 0usize) != 0 || getppid() != parent {
                return Err(io::Error::from_raw_os_error(1));
            }
            Ok(())
        });
    }
}

fn connect(exe: &Path) -> io::Result<Child> {
    let (shell, worker) = UnixStream::pair()?;
    let mut cmd = Command::new(exe);
    cmd.args(["--supervisor", "resident"])
        .stdin(Stdio::from(OwnedFd::from(worker)))
        .stdout(Stdio::null());
    follow_parent(&mut cmd);
    let mut child = cmd.spawn()?;
    // FD 5 is reserved for the daemon only. dup2 normally clears CLOEXEC,
    // except when the socket already occupied the target descriptor.
    let fd = shell.as_raw_fd();
    let installed = if fd == 5 {
        unsafe { fcntl(fd, 2, 0) == 0 } // F_SETFD
    } else {
        unsafe { dup2(fd, 5) == 5 }
    };
    if !installed {
        let err = io::Error::last_os_error();
        let _ = child.kill();
        let _ = child.wait();
        return Err(err);
    }
    if fd == 5 { std::mem::forget(shell); }
    Ok(child)
}

pub(super) fn launch(bb: &str, script: &str, reason: &str, backend: &str) -> Option<String> {
    let worker = std::env::current_exe().ok().and_then(|exe| connect(&exe).ok());
    let mut cmd = if bb == "/system/bin/toybox" {
        Command::new("/system/bin/sh")
    } else {
        let mut cmd = Command::new(bb);
        cmd.arg("sh");
        cmd
    };
    let entry = if worker.is_some() { "run-resident" } else { "run" };
    let err = cmd.args([script, entry, reason, backend]).exec();
    eprintln!("Cannot start supervisor shell: {err}");
    None
}

// Keep the same suspend-aware clock as runtime_now in the failover path.
fn uptime() -> Option<u64> {
    std::fs::read_to_string("/proc/uptime").ok()?.split_once('.')?.0.parse().ok()
}

// Separate, cancellable child while there is no core to monitor. Subscribe
// before the first snapshot so that the sample-to-sleep gap loses no change.
pub(super) fn await_uplink(dir: &str, until: &str, previous: &str) -> Option<bool> {
    let deadline = if until == "boot" { None } else { Some(until.parse::<u64>().ok()?) };
    let parent = unsafe { getppid() };
    if parent <= 1 { return None; }
    let mut events = Watch::network_only()?;
    let mut last = previous.to_owned();
    let dir = Path::new(dir);
    loop {
        if unsafe { getppid() } != parent || dir.join("disable").try_exists().ok()? ||
            dir.join("remove").try_exists().ok()? { return Some(false); }
        events.arm(1000);
        let (current, _) = super::netlink::read("minclash0", "20882")?;
        if let Some(ready) = super::uplink_decision(&last, &current, deadline, uptime()?) {
            return Some(ready);
        }
        last = current;
        events.finish(false);
    }
}

fn cycle(input: &mut impl BufRead, output: &mut impl Write) -> Option<()> {
    let mut line = String::new();
    let mut phase = "init";
    let mut backoff = 0;
    let mut pending = false;
    let mut watch: Option<Watch> = None;
    let mut session: Option<(u32, super::Health, std::path::PathBuf, String)> = None;
    loop {
        line.clear();
        if input.read_line(&mut line).ok()? == 0 { return Some(()); }
        let words: Vec<_> = line.split_ascii_whitespace().collect();
        match words.as_slice() {
            ["complete", event] => {
                let (next, delay) = super::lifecycle::advance(phase, event, backoff)?;
                if next != "probe" {
                    pending = false;
                    watch = None;
                    session = None;
                }
                phase = next;
                backoff = delay;
                writeln!(output, "{phase} {backoff}").ok()?;
                output.flush().ok()?;
                if phase == "exit" { return Some(()); }
                continue;
            }
            ["begin", core, start, backoff, tun, table, data, boot] if !pending => {
                let pid = core.parse::<u32>().ok().filter(|v| *v > 1 && *v <= i32::MAX as u32)?;
                let record = std::fs::read_to_string(Path::new(data).join("core.pid"));
                let stat = std::fs::read(format!("/proc/{pid}/stat"));
                if !matches!((record, stat), (Ok(ref r), Ok(ref s)) if super::matches_core(r, boot, pid, s)) {
                    writeln!(output, "gone").ok()?;
                    output.flush().ok()?;
                    continue;
                }
                let started = start.parse().ok()?;
                let delay = backoff.parse().ok()?;
                let (current, health, dir, boot_id) = session.get_or_insert_with(|| {
                    (pid, super::Health { started, delay, ..Default::default() },
                        std::path::PathBuf::from(data), boot.to_string())
                });
                if *current != pid || health.started != started || health.delay != delay ||
                    dir.as_path() != Path::new(data) || boot_id != *boot {
                    return None;
                }
                let ms = if health.ready { 3000 } else { 1000 };
                pending = true;
                let events = watch.get_or_insert_with(|| Watch::new(pid));
                events.arm(ms);
                match super::netlink::read(tun, table) {
                    Some((view, healthy)) => {
                        let verified = health.ready && healthy && !events.changed();
                        let header = if verified { "snapshot-ready" } else { "snapshot" };
                        write!(output, "{header}\n{view}end\n").ok()?;
                    }
                    None => writeln!(output, "ip").ok()?,
                }
            }
            ["hotspot", event] if pending => {
                writeln!(output, "{}", super::hotspot::transition(event)?).ok()?;
            }
            ["hotspot-publish", state, reason] if pending => {
                let (_, _, dir, boot) = session.as_ref()?;
                let result = super::hotspot::publish(dir, boot, state, reason);
                writeln!(output, "{}", result.as_deref().unwrap_or("failed")).ok()?;
            }
            ["notification"] if pending => {
                let (_, _, dir, boot) = session.as_ref()?;
                let response = match super::maintenance::should_notify(dir, boot, uptime()?) {
                    Ok(true) => "notify",
                    Ok(false) => "hold",
                    Err(_) => "fallback",
                };
                writeln!(output, "{response}").ok()?;
            }
            ["observe", sample] => {
                let (_, health, dir, _) = session.as_mut()?;
                if !std::mem::take(&mut pending) { return None; }
                let events = watch.as_mut()?;
                let action = health.observe(uptime()?, sample)?;
                backoff = u64::from(health.delay);
                // Acknowledge first so the shell can resume at this exact state
                // even if the worker dies while waiting for the next event.
                writeln!(output, "{}", health.reply(action)).ok()?;
                output.flush().ok()?;
                if !matches!(action, "timeout" | "rebuild") {
                    // Maintenance is best effort. A failed archive keeps the
                    // original log intact and gets another pass next cycle.
                    let _ = super::maintenance::rotate(dir);
                    events.finish(action == "recheck");
                    writeln!(output, "wake").ok()?;
                }
            }
            ["cancel"] => {
                pending = false;
                watch = None;
                session = None;
                writeln!(output, "idle").ok()?;
            }
            _ => return None,
        }
        output.flush().ok()?;
    }
}

pub(super) fn run() -> Option<String> {
    // The launcher passed the socket as stdin. Never assume an arbitrary
    // caller's stdin is a UnixStream. Verify it before using the descriptor.
    let fd = std::io::stdin().as_fd().try_clone_to_owned().ok()?;
    let mut stream = UnixStream::from(fd);
    stream.peer_addr().ok()?;
    let mut reader = BufReader::new(stream.try_clone().ok()?);
    cycle(&mut reader, &mut stream)?;
    Some(String::new())
}
