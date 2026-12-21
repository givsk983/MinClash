//! Socket ownership on Android Root TUN, using the original packet endpoints.

use std::collections::HashMap;
use std::fs::File;
use std::io::{BufRead, BufReader};
use std::net::SocketAddr;
use std::os::unix::fs::MetadataExt;
use std::sync::{LazyLock, Mutex};

use meow_common::{Metadata, Network};

const PACKAGE_LIST: &str = "/data/system/packages.list";

#[path = "socket_table.rs"]
mod socket_table;
use socket_table::{Evidence, scan_table};

#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub(super) struct Owner {
    pub uid: u32,
    pub inode: Option<u64>,
}

pub(super) async fn lookup(network: Network, src: SocketAddr, dst: SocketAddr) -> Option<Owner> {
    tokio::task::spawn_blocking(move || read_owner(network, src, dst))
        .await
        .ok()
        .flatten()
}

pub(super) async fn lookup_udp(mut endpoints: Vec<(SocketAddr, SocketAddr)>) -> Vec<Option<Owner>> {
    tokio::task::spawn_blocking(move || {
        for (src, dst) in &mut endpoints {
            *src = canonical(*src);
            *dst = canonical(*dst);
        }
        socket_table::udp_owners(File::open("/proc/net/udp")?, File::open("/proc/net/udp6")?, &endpoints)
    })
    .await
    .ok()
    .and_then(Result::ok)
    .unwrap_or_default()
}

pub(super) fn apply(metadata: &mut Metadata, uid: Option<u32>) -> bool {
    let apps = &meow_common::minclash_protection::policy().apps;
    if let Some(uid) = uid {
        metadata.uid = Some(uid);
        metadata.minclash_protected = apps.contains_key(&uid);
        if let Some(package) = package_name(uid) {
            metadata.process = package.into();
        }
        true
    } else {
        apps.is_empty()
    }
}

fn canonical(addr: SocketAddr) -> SocketAddr {
    SocketAddr::new(addr.ip().to_canonical(), addr.port())
}

pub(super) fn read_owner(network: Network, src: SocketAddr, dst: SocketAddr) -> Option<Owner> {
    let (src, dst) = (canonical(src), canonical(dst));
    if src.ip().is_unspecified() || dst.ip().is_unspecified() || src.port() == 0 || dst.port() == 0 {
        return None;
    }
    let (table4, table6) = match network {
        Network::Tcp => ("/proc/net/tcp", "/proc/net/tcp6"),
        Network::Udp => ("/proc/net/udp", "/proc/net/udp6"),
    };
    let mut ownership = Evidence::default();
    if src.is_ipv4() || network == Network::Udp {
        scan_table(File::open(table4).ok()?, network, src, dst, &mut ownership).ok()?;
    }
    scan_table(File::open(table6).ok()?, network, src, dst, &mut ownership).ok()?;
    ownership.verified()
}

type PackageRevision = (u64, i64, i64, u64);
type Packages = HashMap<u32, Option<String>>;
static PACKAGES: LazyLock<Mutex<Option<(PackageRevision, Packages)>>> = LazyLock::new(|| Mutex::new(None));

pub(super) fn package_name(uid: u32) -> Option<String> {
    let app_id = uid % 100_000;
    if !(10_000..20_000).contains(&app_id) {
        return None;
    }
    let mut cached = PACKAGES.lock().ok()?;
    let file = File::open(PACKAGE_LIST).ok()?;
    let stat = file.metadata().ok()?;
    let revision = (stat.ino(), stat.mtime(), stat.mtime_nsec(), stat.len());
    if cached.as_ref().is_none_or(|(current, _)| *current != revision) {
        let mut packages = HashMap::new();
        for line in BufReader::new(file).lines() {
            let line = line.ok()?;
            let mut fields = line.split_ascii_whitespace();
            let (Some(name), Some(Ok(id))) = (fields.next(), fields.next().map(str::parse::<u32>)) else {
                return None;
            };
            packages.entry(id).and_modify(|existing: &mut Option<String>| {
                if existing.as_deref() != Some(name) {
                    *existing = None;
                }
            }).or_insert_with(|| Some(name.to_owned()));
        }
        *cached = Some((revision, packages));
    }
    cached.as_ref()?.1.get(&app_id)?.clone()
}
