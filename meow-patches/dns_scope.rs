pub const OUTLET: &str = "私人出口";

pub fn selected(protected: Option<&str>, rule_mode: bool, package: Option<&str>, apps: &[String]) -> bool {
    match protected {
        Some(target) => target == OUTLET,
        None => rule_mode && package.is_some_and(|name| apps.iter().any(|app| app == name)),
    }
}
