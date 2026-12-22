mod firewall;
mod policy;

use firewall::{Firewall, combine};
use policy::{SavedPolicy, read_bounded, valid_uid};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::process::{ExitCode, Stdio};
use std::time::{Duration, Instant};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Change {
    expected: String,
    policy: SavedPolicy,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Status<'a> {
    policy: &'a SavedPolicy,
    firewall: bool,
    binding: bool,
    core_policy: bool,
    digest: &'a str,
    residual: bool,
    #[serde(rename = "privateDNSConflict")]
    private_dns_conflict: bool,
}

// Preserve the Go helper's canonical encoding for policy and firewall stamps.
fn canonical(policy: &SavedPolicy) -> io::Result<String> {
    Ok(serde_json::to_string(policy)?
        .replace('<', "\\u003c")
        .replace('>', "\\u003e")
        .replace('&', "\\u0026")
        .replace('\u{2028}', "\\u2028")
        .replace('\u{2029}', "\\u2029"))
}

fn write_atomic(path: &Path, data: &[u8]) -> io::Result<()> {
    let mut temporary = path.as_os_str().to_owned();
    temporary.push(".new");
    let temporary = PathBuf::from(temporary);
    remove_file(&temporary)?;
    let result = (|| {
        let mut options = OpenOptions::new();
        options.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut file = options.open(&temporary)?;
        file.write_all(data)?;
        file.sync_all()?;
        drop(file);
        fs::rename(&temporary, path)?;
        #[cfg(unix)]
        std::fs::File::open(path.parent().expect("protection file in data directory"))?.sync_all()?;
        Ok(())
    })();
    if result.is_err() {
        let _ = remove_file(&temporary);
    }
    result
}

fn remove_file(path: &Path) -> io::Result<()> {
    match fs::remove_file(path) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        result => result,
    }
}

fn exists(path: &Path) -> io::Result<bool> {
    match fs::symlink_metadata(path) {
        Ok(_) => Ok(true),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(false),
        Err(error) => Err(error),
    }
}

fn enabled(policy: &SavedPolicy) -> bool {
    policy.strict_dns || !policy.apps().is_empty()
}

fn emit_json(output: &mut impl Write, value: &impl Serialize) -> io::Result<()> {
    serde_json::to_writer(&mut *output, value)?;
    writeln!(output)
}

fn check_private_dns(read: impl Fn(&str) -> io::Result<String>) -> bool {
    match read("private_dns_mode") {
        Ok(mode) if mode.trim_end_matches('\n') == "off" => true,
        Ok(mode) if matches!(mode.trim_end_matches('\n'), "" | "null") => {
            read("private_dns_default_mode").is_ok_and(|mode| mode.trim_end_matches('\n') == "off")
        }
        _ => false,
    }
}

type PackageInventory = HashMap<String, Vec<u32>>;

// Resolve only explicit package selections, never UIDs from a subscription,
// a previous install or another Android user.
fn game_uids(policy: &SavedPolicy, installed: &str, selection: &str) -> io::Result<Vec<u32>> {
    if policy.strict_dns {
        return Err(io::Error::other("严格 DNS 已启用，不能使用系统路由。"));
    }
    let packages = parse_inventory(installed, 0);
    let mut ids = Vec::new();
    for name in selection.lines() {
        if name.len() > 255 || !policy::valid_package(name) || name == "io.minclash.app" || ids.len() >= 128 {
            return Err(io::Error::other("应用列表无效，最多选择 128 个应用。"));
        }
        let Some(&[uid]) = packages.get(name).map(Vec::as_slice) else {
            return Err(io::Error::other(format!("请核对主用户是否已安装 {name}。")));
        };
        if !valid_uid(uid) || ids.contains(&uid) || packages.values().flatten().filter(|&&id| id == uid).count() != 1 {
            return Err(io::Error::other(format!("{name} 没有独立的普通应用 UID 或重复选择。")));
        }
        if policy.apps().iter().any(|app| app.uid == uid || app.package == name) {
            return Err(io::Error::other(format!("{name} 已受防泄漏保护，不能使用系统路由。")));
        }
        ids.push(uid);
    }
    if ids.is_empty() {
        return Err(io::Error::other("请先选择游戏和加速服务。"));
    }
    Ok(ids)
}

fn parse_inventory(output: &str, user: u32) -> PackageInventory {
    let mut packages: PackageInventory = HashMap::new();
    for line in output.lines() {
        let Some((package, uid)) = line.trim().strip_prefix("package:")
            .and_then(|record| record.split_once(" uid:")) else {
            continue;
        };
        if let Ok(uid) = uid.parse::<u32>() && uid / 100000 == user {
            packages.entry(package.to_owned()).or_default().push(uid);
        }
    }
    packages
}

fn verify_packages(
    policy: &SavedPolicy,
    list: impl Fn(u32) -> io::Result<String>,
) -> (Vec<u32>, io::Result<()>) {
    let mut inventories = HashMap::new();
    let mut replacements = Vec::new();
    let mut errors = Vec::new();
    for app in policy.apps() {
        let user = app.uid / 100000;
        let inventory = inventories.entry(user)
            .or_insert_with(|| list(user).map(|output| parse_inventory(&output, user)));
        let Ok(packages) = inventory else {
            errors.push(format!("cannot verify installed application: {}", app.package));
            continue;
        };
        let uids = packages.get(&app.package).map(Vec::as_slice).unwrap_or_default();
        if uids != [app.uid] {
            errors.push(format!("application UID changed or application unavailable: {}; reselect it", app.package));
            replacements.extend(uids.iter().copied().filter(|uid| *uid != app.uid && valid_uid(*uid)));
        }
    }
    let status = if errors.is_empty() {
        Ok(())
    } else {
        Err(io::Error::other(errors.join("\n")))
    };
    (replacements, status)
}

fn manage<F, L, D>(
    command: &str,
    data: &Path,
    input: impl io::Read,
    mut output: impl Write,
    firewall: Firewall<F>,
    packages: L,
    private_dns_off: D,
) -> io::Result<()>
where
    F: Fn(&str, &[&str]) -> io::Result<String>,
    L: Fn(u32) -> io::Result<String>,
    D: Fn() -> bool,
{
    let path = data.join("protection.json");
    let ownership = data.join("protection-owned");
    let stamp = data.join("protection-firewall");
    let marker = data.join("protection-core");
    let owned = exists(&ownership)?;
    let remove = || {
        if owned {
            firewall.remove()?;
            remove_file(&ownership)?;
        }
        Ok(())
    };
    if command == "disable" {
        // Save explicit user intent first so a subsequent invocation can retry cleanup.
        write_atomic(&path, canonical(&SavedPolicy::default())?.as_bytes())?;
        return remove();
    }
    if command == "remove" {
        return remove();
    }
    if owned && !exists(&path)? {
        return Err(io::Error::other("protection ownership remains without a saved policy"));
    }

    let policy = SavedPolicy::read(&path)?;
    let digest = format!("{:x}", Sha256::digest(canonical(&policy)?));
    let conflict = |policy: &SavedPolicy| policy.strict_dns && !private_dns_off();
    let validate_dns = |policy: &SavedPolicy| {
        if conflict(policy) {
            Err(io::Error::other("严格 DNS 需要先在系统设置中关闭私人 DNS。"))
        } else {
            Ok(())
        }
    };
    let verified = || {
        enabled(&policy) && owned && fs::read_to_string(&stamp).is_ok_and(|saved| {
            firewall.fingerprint(false).is_ok_and(|actual| saved == format!("{digest} {actual}\n"))
        })
    };
    let core_matches = || fs::read_to_string(&marker).is_ok_and(|saved| saved.trim() == digest);
    let claim = || write_atomic(&ownership, b"1\n");
    let activate = || {
        let fingerprint = firewall.activate(&policy)?;
        write_atomic(&stamp, format!("{digest} {fingerprint}\n").as_bytes())
    };

    match command {
        "policy" => emit_json(&mut output, &serde_json::json!({"policy": &policy})),
        "get" => emit_json(&mut output, &Status {
            policy: &policy,
            firewall: verified(),
            binding: verify_packages(&policy, packages).1.is_ok(),
            core_policy: core_matches(),
            digest: &digest,
            residual: firewall.residual(),
            private_dns_conflict: conflict(&policy),
        }),
        "stage" => {
            let change: Change = serde_json::from_slice(&read_bounded(input)?)?;
            if change.expected != digest {
                return Err(io::Error::other("保护设置已变化，请刷新后重试。"));
            }
            let next = change.policy;
            next.validate()?;
            validate_dns(&next)?;
            verify_packages(&next, packages).1?;
            if enabled(&policy) || enabled(&next) {
                claim()?;
                firewall.hold(&policy, &next, &[])?;
            }
            write_atomic(&path, canonical(&next)?.as_bytes())
        }
        "hold" => {
            if enabled(&policy) {
                claim()?;
                firewall.hold(&policy, &policy, &[])?;
            }
            Ok(())
        }
        "activate" => {
            if !enabled(&policy) {
                return remove();
            }
            let (replacements, binding) = verify_packages(&policy, packages);
            if let Err(error) = combine(binding, validate_dns(&policy)) {
                return combine(Err(error), firewall.hold(&policy, &policy, &replacements));
            }
            activate()
        }
        "status" if verified() => Ok(()),
        "status" => Err(io::Error::other("protection firewall needs recovery")),
        "check" | "repair" | "repair-running" => {
            if !owned {
                return Ok(());
            }
            if !enabled(&policy) {
                return Err(io::Error::other("protection ownership remains without a saved policy"));
            }
            let matching = command != "repair-running" || core_matches();
            let (replacements, binding) = verify_packages(&policy, packages);
            let policy_status = combine(binding, validate_dns(&policy));
            if matching && policy_status.is_ok() && verified() {
                return Ok(());
            }
            if command == "check" {
                return combine(policy_status, Err(io::Error::other("protection firewall needs recovery")));
            }
            if let Err(error) = firewall.hold(&policy, &policy, &replacements) {
                return combine(policy_status, Err(error));
            }
            if policy_status.is_err() {
                writeln!(output, "protection_held=1")?;
                return policy_status;
            }
            if !matching {
                return Err(io::Error::other("running core policy differs; restart required"));
            }
            activate()
        }
        "check-hotspot" if !enabled(&policy) && !owned => Ok(()),
        "check-hotspot" => Err(io::Error::other("请先关闭应用防泄漏保护，再开启热点共享代理。")),
        "mark" => write_atomic(&marker, digest.as_bytes()),
        _ => Err(io::Error::other("unknown protection command")),
    }
}

fn android_command(
    runtime: &tokio::runtime::Runtime,
    binary: &str,
    args: &[&str],
    limit: Duration,
) -> io::Result<String> {
    runtime.block_on(async {
        let mut command = tokio::process::Command::new(Path::new("/system/bin").join(binary));
        command.args(args)
            .kill_on_drop(true)
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());
        let child = command.spawn()?;
        let output = tokio::time::timeout(limit, child.wait_with_output()).await??;
        if !output.status.success() {
            return Err(io::Error::other(format!("{binary}: {}", String::from_utf8_lossy(&output.stderr).trim())));
        }
        String::from_utf8(output.stdout).map_err(io::Error::other)
    })
}

fn run() -> io::Result<()> {
    #[cfg(unix)]
    let root = unsafe { libc::geteuid() == 0 };
    #[cfg(not(unix))]
    let root = false;
    if !root {
        return Err(io::Error::new(io::ErrorKind::PermissionDenied, "protection command requires root"));
    }
    let mut args = std::env::args_os().skip(1);
    let data = args.next().map(PathBuf::from);
    let command = args.next().and_then(|value| value.into_string().ok());
    let (Some(data), Some(command), None) = (data, command, args.next()) else {
        return Err(io::Error::other("usage: protection DATA COMMAND"));
    };
    if !data.is_absolute() {
        return Err(io::Error::other("protection data path must be absolute"));
    }
    let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build()?;
    let firewall = Firewall(|family: &str, args: &[&str]| {
        android_command(&runtime, family, args, Duration::from_secs(8))
    });
    let packages = |user: u32| {
        android_command(&runtime, "cmd",
            &["package", "list", "packages", "-U", "--user", &user.to_string()], Duration::from_secs(5))
    };
    if matches!(command.as_str(), "game-uids" | "game-set") {
        let policy = SavedPolicy::read(&data.join("protection.json"))?;
        if exists(&data.join("protection-owned"))? && !enabled(&policy) {
            return Err(io::Error::other("请先检查防泄漏保护状态。"));
        }
        let path = data.join("game-apps");
        let input = if command == "game-set" {
            read_bounded(io::stdin().lock())?
        } else {
            read_bounded(fs::File::open(&path)?)?
        };
        let selection = std::str::from_utf8(&input).map_err(io::Error::other)?;
        let ids = game_uids(&policy, &packages(0)?, selection)?;
        if command == "game-set" {
            write_atomic(&path, &input)?;
        } else {
            println!("{}", ids.iter().map(u32::to_string).collect::<Vec<_>>().join(" "));
        }
        return Ok(());
    }
    let private_dns_off = || {
        let deadline = Instant::now() + Duration::from_secs(3);
        check_private_dns(|key| {
            android_command(&runtime, "settings", &["get", "global", key],
                deadline.saturating_duration_since(Instant::now()))
        })
    };
    manage(&command, &data, io::stdin().lock(), io::stdout().lock(), firewall, packages, private_dns_off)
}

fn main() -> ExitCode {
    match run() {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            eprintln!("{error}");
            ExitCode::FAILURE
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn game_acceleration_requires_independent_owner_uids_and_respects_policy() {
        let apps = "package:a.game uid:10361\npackage:a.game uid:99910361\npackage:b.game uid:10999\npackage:oem.boost uid:10236\npackage:third.tunnel uid:10555";
        let mut policy = SavedPolicy::default();
        let selected = "a.game\nb.game\noem.boost\nthird.tunnel";
        assert_eq!(game_uids(&policy, apps, selected).unwrap(), [10361, 10999, 10236, 10555]);
        assert_eq!(game_uids(&policy, apps, "b.game").unwrap(), [10999]);
        for invalid in ["", "a.game\na.game", "missing.app", "a.game\n10555", "a.game;ls", "io.minclash.app"] {
            assert!(game_uids(&policy, apps, invalid).is_err());
        }
        for invalid in [apps.replace("10361", "1000"), format!("{apps}\npackage:shared.app uid:10236"),
            apps.replace("10361", "10236"), apps.replace("uid:10361", "uid:99910361")] {
            assert!(game_uids(&policy, &invalid, selected).is_err());
        }
        policy.strict_dns = true;
        assert!(game_uids(&policy, apps, selected).is_err());
        policy.strict_dns = false;
        for (package, uid, allowed) in [("a.game", 10011, false), ("other.app", 10236, false),
            ("oem.boost", 10236, false), ("other.app", 10552, true)] {
            policy.apps = Some(vec![policy::SavedApp { package: package.into(), uid, target: "proxy".into() }]);
            assert_eq!(game_uids(&policy, apps, selected).is_ok(), allowed);
        }
    }

    #[test]
    fn legacy_canonical_policy_keeps_distinct_empty_lists_and_go_escapes() {
        let policy = SavedPolicy::default();
        assert_eq!(canonical(&policy).unwrap(),
            r#"{"version":1,"apps":null,"strictDns":false,"dnsProxy":"","bootstrap":false}"#);
        let policy: SavedPolicy = serde_json::from_str(
            r#"{"version":1,"apps":[],"strictDns":true,"dnsProxy":"测试<><\u2028\u2029"}"#).unwrap();
        policy.validate().unwrap();
        assert_eq!(canonical(&policy).unwrap(),
            r#"{"version":1,"apps":[],"strictDns":true,"dnsProxy":"测试\u003c\u003e\u003c\u2028\u2029","bootstrap":false}"#);
    }

    #[test]
    fn installed_uid_change_retains_replacement_for_hold() {
        let policy: SavedPolicy = serde_json::from_str(r#"{"version":1,"apps":[
            {"package":"com.test.one","uid":110001,"target":"node"},
            {"package":"com.test.two","uid":110002,"target":"node"}
        ]}"#).unwrap();
        let calls = std::cell::Cell::new(0);
        let (replacements, verified) = verify_packages(&policy, |user| {
            assert_eq!(user, 1);
            calls.set(calls.get() + 1);
            Ok("package:com.test.one uid:110003\npackage:com.test.one uid:10001\npackage:com.test.two uid:110002".into())
        });
        assert!(verified.is_err());
        assert_eq!(replacements, [110003]);
        assert_eq!(calls.get(), 1);
    }

    #[test]
    fn private_dns_requires_explicit_off() {
        assert!(check_private_dns(|_| Ok("off\n".into())));
        assert!(check_private_dns(|key| Ok(if key == "private_dns_mode" { "null\n" } else { "off\n" }.into())));
        assert!(!check_private_dns(|_| Ok("null\n".into())));
        assert!(!check_private_dns(|_| Err(io::Error::other("unavailable"))));
    }
}
