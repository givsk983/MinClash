//! Only a change to literal Android app overrides can narrow a cold PUT.
use super::RawConfig;
use std::collections::HashSet;

pub(super) fn affected(old: &RawConfig, new: &RawConfig) -> Option<HashSet<String>> {
    // External provider contents can change without a change to their URL.
    if new.proxy_providers.as_ref().is_some_and(|v| !v.is_empty())
        || new.rule_providers.as_ref().is_some_and(|v| !v.is_empty())
        || new.subscriptions.as_ref().is_some_and(|v| !v.is_empty())
    {
        return None;
    }
    let other_fields = |raw: &RawConfig| {
        let mut value = serde_json::to_value(raw).ok()?;
        value.as_object_mut()?.remove("rules");
        Some(value)
    };
    if other_fields(old)? != other_fields(new)? {
        return None;
    }
    changed_apps(old.rules.as_deref().unwrap_or_default(), new.rules.as_deref().unwrap_or_default())
}

fn changed_apps(old: &[String], new: &[String]) -> Option<HashSet<String>> {
    let prefix = old.iter().zip(new).take_while(|(a,b)| a == b).count();
    let (old, new) = (&old[prefix..], &new[prefix..]);
    let suffix = old.iter().rev().zip(new.iter().rev()).take_while(|(a,b)| a == b).count();
    let mut apps = HashSet::new();
    for line in old[..old.len()-suffix].iter().chain(&new[..new.len()-suffix]) {
        let mut fields = line.split(',');
        if fields.next()? != "PROCESS-NAME" { return None; }
        let name = fields.next()?;
        if name.is_empty() || !name.bytes().all(|c| c.is_ascii_alphanumeric() || b"._".contains(&c))
            || fields.next()?.trim().is_empty() || fields.next().is_some() {
            return None;
        }
        apps.insert(name.to_ascii_lowercase());
    }
    Some(apps)
}
