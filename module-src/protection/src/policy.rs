use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::{self, Read};
use std::path::Path;

pub const MAX_BYTES: u64 = 65536;

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct SavedPolicy {
    pub version: u32,
    pub apps: Option<Vec<SavedApp>>,
    #[serde(default, deserialize_with = "default_on_null")]
    pub strict_dns: bool,
    #[serde(default, deserialize_with = "default_on_null")]
    pub dns_proxy: String,
    #[serde(default, deserialize_with = "default_on_null")]
    pub bootstrap: bool,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct SavedApp {
    pub package: String,
    pub uid: u32,
    pub target: String,
}

fn default_on_null<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    D: serde::Deserializer<'de>,
    T: Deserialize<'de> + Default,
{
    Ok(Option::deserialize(deserializer)?.unwrap_or_default())
}

impl Default for SavedPolicy {
    fn default() -> Self {
        Self { version: 1, apps: None, strict_dns: false, dns_proxy: String::new(), bootstrap: false }
    }
}

impl SavedPolicy {
    pub fn apps(&self) -> &[SavedApp] {
        self.apps.as_deref().unwrap_or_default()
    }

    pub fn validate(&self) -> io::Result<()> {
        if self.version != 1 || self.apps().len() > 128 {
            return Err(invalid_policy());
        }
        let mut packages = HashSet::new();
        let mut uids = HashMap::new();
        for app in self.apps() {
            if !valid_package(&app.package) || !packages.insert(&app.package)
                || !valid_uid(app.uid) || !valid_target(&app.target)
                || uids.insert(app.uid, &app.target).is_some_and(|target| target != &app.target)
            {
                return Err(invalid_policy());
            }
        }
        if (self.strict_dns && !valid_target(&self.dns_proxy)) || (!self.strict_dns && self.bootstrap) {
            return Err(invalid_policy());
        }
        Ok(())
    }

    pub fn read(path: &Path) -> io::Result<Self> {
        match fs::symlink_metadata(path) {
            Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(Self::default()),
            Ok(metadata) if metadata.is_file() => (),
            Ok(_) => return Err(invalid_policy()),
            Err(error) => return Err(error),
        }
        let file = File::open(path)?;
        let saved: Self = serde_json::from_slice(&read_bounded(file)?)?;
        saved.validate()?;
        Ok(saved)
    }
}

pub fn read_bounded(input: impl Read) -> io::Result<Vec<u8>> {
    let mut bytes = Vec::new();
    input.take(MAX_BYTES + 1).read_to_end(&mut bytes)?;
    if bytes.len() as u64 > MAX_BYTES {
        return Err(invalid_policy());
    }
    Ok(bytes)
}

pub fn valid_uid(uid: u32) -> bool {
    (10000..20000).contains(&(uid % 100000)) && uid / 100000 <= 999
}

fn valid_target(target: &str) -> bool {
    !target.is_empty()
        && target.len() <= 256
        && !target.contains(['\r', '\n', '\0', '#', '&'])
        && !matches!(target.to_ascii_uppercase().as_str(),
            "DIRECT" | "COMPATIBLE" | "PASS" | "REJECT" | "REJECT-DROP" | "DNS" | "GLOBAL"
                | "MINCLASH-STRICT-DNS")
}

pub fn valid_package(package: &str) -> bool {
    package.contains('.') && package.split('.').all(|part| {
        !part.is_empty() && part.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
    })
}

fn invalid_policy() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "invalid MinClash protection policy")
}
