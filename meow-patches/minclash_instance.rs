//! The two cores the Root module may run side by side. The launcher only names
//! an instance. Every device, table and path comes from this list, so a profile
//! or a mistyped launch cannot make one core use what belongs to the other.

use std::io;
use std::sync::LazyLock;

#[derive(Debug, PartialEq)]
pub struct Instance {
    pub share: bool,
    pub device: &'static str,
    pub table: u64,
    pub rule: u64,
    pub direct_network: &'static str,
    /// Addresses the App may not choose. The local core keeps its own rules.
    pub fixed: Option<Addresses>,
}

#[derive(Debug, PartialEq)]
pub struct Addresses {
    pub fake_ip: &'static str,
    pub inet4: &'static str,
    pub inet6: &'static str,
}

pub static LOCAL: Instance = Instance {
    share: false,
    device: "minclash0",
    table: 20882,
    rule: 8800,
    direct_network: "/data/adb/minclash/rust-trial/direct-network",
    fixed: None,
};

pub static SHARE: Instance = Instance {
    share: true,
    device: "minclash1",
    table: 20883,
    rule: 8796,
    direct_network: "/data/adb/minclash/share/rust-trial/direct-network",
    // Both TUN subnets land in the main table, so they must differ.
    fixed: Some(Addresses {
        fake_ip: "198.19.0.1/16",
        inet4: "198.19.0.1/30",
        inet6: "fdfe:dcba:9877::1/126",
    }),
};

/// Settings that only make sense for apps on the phone itself. The protection
/// policy would also reject every forwarded client, since none has a UID.
const LOCAL_ONLY: [&str; 3] = ["MINCLASH_PROTECTION_FILE", "MINCLASH_GAME_COMPAT", "MINCLASH_WEBRTC_APPS"];

fn select(get: impl Fn(&str) -> Option<String>) -> Result<&'static Instance, String> {
    match get("MINCLASH_INSTANCE").as_deref() {
        None | Some("") | Some("local") => return Ok(&LOCAL),
        Some("share") => {}
        Some(_) => return Err("unknown MinClash instance".into()),
    }
    if get("MINCLASH_MODULE_TRIAL").as_deref() != Some("1") {
        return Err("the MinClash share instance requires the Root module supervisor".into());
    }
    match LOCAL_ONLY.into_iter().find(|key| get(key).is_some_and(|v| !v.is_empty() && v != "0")) {
        Some(key) => Err(format!("the MinClash share instance does not accept {key}")),
        None => Ok(&SHARE),
    }
}

static CURRENT: LazyLock<Result<&'static Instance, String>> =
    LazyLock::new(|| select(|key| std::env::var_os(key).map(|v| v.to_string_lossy().into_owned())));

/// Must succeed before the core reads a profile or opens a socket.
pub fn init() -> io::Result<()> {
    CURRENT.as_ref().map(|_| ()).map_err(|e| io::Error::new(io::ErrorKind::InvalidInput, e.clone()))
}

pub fn current() -> &'static Instance {
    CURRENT.as_ref().copied().unwrap_or(&LOCAL)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn with(vars: &[(&str, &str)]) -> Result<&'static Instance, String> {
        select(|key| vars.iter().find(|(k, _)| *k == key).map(|(_, v)| v.to_string()))
    }

    #[test]
    fn launches_without_a_name_stay_local() {
        for vars in [&[][..], &[("MINCLASH_INSTANCE", "")], &[("MINCLASH_INSTANCE", "local")],
                     &[("MINCLASH_MODULE_TRIAL", "1"), ("MINCLASH_PROTECTION_FILE", "/p"), ("MINCLASH_GAME_COMPAT", "1")]] {
            assert_eq!(with(vars), Ok(&LOCAL));
        }
        assert_eq!((LOCAL.device, LOCAL.table, LOCAL.rule), ("minclash0", 20882, 8800));
        assert_eq!(LOCAL.direct_network, "/data/adb/minclash/rust-trial/direct-network");
    }

    #[test]
    fn unknown_names_never_fall_back_to_local() {
        for name in ["Share", "share ", "share/../", "minclash1", "2", "\u{fffd}"] {
            assert!(with(&[("MINCLASH_INSTANCE", name), ("MINCLASH_MODULE_TRIAL", "1")]).is_err(), "{name}");
        }
    }

    #[test]
    fn share_refuses_settings_of_the_phone() {
        let base = [("MINCLASH_INSTANCE", "share"), ("MINCLASH_MODULE_TRIAL", "1")];
        assert_eq!(with(&base), Ok(&SHARE));
        assert!(with(&base[..1]).is_err());
        for (key, off) in [("MINCLASH_PROTECTION_FILE", ""), ("MINCLASH_GAME_COMPAT", "0"), ("MINCLASH_WEBRTC_APPS", "")] {
            assert_eq!(with(&[base[0], base[1], (key, off)]), Ok(&SHARE));
            assert!(with(&[base[0], base[1], (key, "1")]).unwrap_err().contains(key));
        }
    }

    #[test]
    fn instances_share_nothing() {
        assert_ne!(LOCAL.device, SHARE.device);
        assert_ne!(LOCAL.table, SHARE.table);
        assert_ne!(LOCAL.direct_network, SHARE.direct_network);
        // 8800-8810 belong to the local supervisor.
        assert!(!(8800..=8810).contains(&SHARE.rule));
        assert!(SHARE.device.len() < 16);
    }
}
