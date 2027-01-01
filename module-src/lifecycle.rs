//! Rust chooses the next phase and manages the core. The lock-owning shell
//! runs Android hooks and mirrors acknowledgements for worker failover.
//! A new launch is forbidden while a previous process still needs cleanup.
#[cfg(any(test, target_os = "android", target_os = "linux"))]
pub(super) fn exit_event(ready: bool) -> &'static str {
    if ready { "exited" } else { "early-exit" }
}

pub(super) fn advance(phase: &str, event: &str, delay: u64) -> Option<(&'static str, u64)> {
    if delay > 60 { return None; }
    let next = match (phase, event) {
        ("init", "start") => "launch",
        ("launch", "started") => "probe",
        ("launch", "blocked") => "retry",
        ("launch", "unrecorded") | ("probe", "timeout" | "early-exit") => "clean-startup",
        ("probe", "healthy" | "starting" | "recheck") => "probe",
        ("probe", "policy-changed") => "clean-now",
        ("probe", "rebuild" | "exited" | "invalid") => "clean",
        ("clean-now", "cleaned") => "launch",
        ("clean" | "clean-startup", "cleaned") => "retry",
        ("retry", "changed") => return Some(("launch", 1)),
        ("retry", "elapsed") => return Some(("launch", (delay * 2).clamp(1, 60))),
        ("launch" | "probe" | "retry", "disabled") => "exit",
        _ => return None,
    };
    Some((next, delay))
}

pub(super) fn reply(phase: &str, event: &str, delay: &str) -> Option<String> {
    let (next, delay) = advance(phase, event, delay.parse().ok()?)?;
    Some(format!("{next} {delay}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn startup_and_running_exits_both_clean_then_retry() {
        for delay in [0, 1, 60] {
            assert_eq!(advance("probe", exit_event(false), delay), Some(("clean-startup", delay)));
            assert_eq!(advance("probe", exit_event(true), delay), Some(("clean", delay)));
            assert_eq!(advance("clean-startup", "cleaned", delay), Some(("retry", delay)));
            // No other core exists to fall back to.
            assert!(advance("clean-startup", "compatible", delay).is_none());
            assert!(advance("fallback", "switched", delay).is_none());
        }
    }

    #[test]
    fn launch_only_after_cleanup() {
        for (event, cleanup) in [("rebuild", "clean"), ("exited", "clean"),
            ("early-exit", "clean-startup"), ("timeout", "clean-startup"),
            ("policy-changed", "clean-now")] {
            assert_eq!(advance("probe", event, 2), Some((cleanup, 2)));
            assert!(advance(cleanup, "started", 2).is_none());
            assert!(advance(cleanup, "failed", 2).is_none());
        }
        assert_eq!(advance("clean-now", "cleaned", 4), Some(("launch", 4)));
        assert!(advance("clean", "compatible", 0).is_none());
        assert!(advance("probe", "switched", 0).is_none());
    }

    #[test]
    fn bounded_retries_and_immediate_network_change() {
        let mut delay = 0;
        for expected in [1, 2, 4, 8, 16, 32, 60, 60] {
            let next = advance("retry", "elapsed", delay).unwrap();
            assert_eq!(next, ("launch", expected));
            delay = next.1;
        }
        assert_eq!(advance("retry", "changed", 60), Some(("launch", 1)));
        assert_eq!(advance("probe", "disabled", 60), Some(("exit", 60)));
        assert!(advance("retry", "elapsed", 61).is_none());
    }
}
