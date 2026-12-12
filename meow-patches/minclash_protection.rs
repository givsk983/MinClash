//! Root-owned policy, loaded before configuration or runtime network I/O.

use std::collections::HashMap;
use std::io;
use std::path::Path;
use std::sync::OnceLock;

#[path = "protection_policy.rs"]
mod protection_policy;

static POLICY: OnceLock<Policy> = OnceLock::new();

#[derive(Default)]
pub struct Policy {
    pub apps: HashMap<u32, String>,
    pub strict_dns: Option<DnsPolicy>,
}

pub struct DnsPolicy {
    pub proxy: String,
    pub bootstrap: bool,
}

fn load() -> io::Result<Policy> {
    let Some(path) = std::env::var_os("MINCLASH_PROTECTION_FILE").filter(|p| !p.is_empty()) else {
        return Ok(Policy::default());
    };
    let saved = protection_policy::SavedPolicy::read(Path::new(&path))?;
    let strict_dns = saved.strict_dns.then(|| DnsPolicy { proxy: saved.dns_proxy, bootstrap: saved.bootstrap });
    let apps = saved.apps.unwrap_or_default().into_iter().map(|app| (app.uid, app.target)).collect();
    Ok(Policy { apps, strict_dns })
}

pub fn init() -> io::Result<()> {
    let policy = load()?;
    if (!policy.apps.is_empty() || policy.strict_dns.is_some())
        && std::env::var("MINCLASH_MODULE_TRIAL").as_deref() != Ok("1")
    {
        return Err(io::Error::new(io::ErrorKind::Unsupported,
            "MinClash protection requires the Root module supervisor"));
    }
    POLICY.set(policy).map_err(|_| io::Error::other("MinClash protection already initialized"))
}

pub fn policy() -> &'static Policy {
    static EMPTY: std::sync::LazyLock<Policy> = std::sync::LazyLock::new(Policy::default);
    POLICY.get().unwrap_or(&EMPTY)
}

pub fn system_dns_blocked() -> io::Result<()> {
    if policy().strict_dns.is_some() {
        return Err(io::Error::new(io::ErrorKind::PermissionDenied, "MINCLASH_SYSTEM_DNS_BLOCKED"));
    }
    Ok(())
}

pub fn check_outbound(adapter: crate::AdapterType, metadata: &crate::Metadata) -> crate::Result<()> {
    use crate::AdapterType::*;
    if metadata.minclash_protected
        && matches!(adapter, Direct | Compatible | Dns | Pass | PassRule | Rematch)
    {
        return Err(crate::MeowError::NotSupported("MINCLASH_PROXY_REQUIRED".into()));
    }
    Ok(())
}
