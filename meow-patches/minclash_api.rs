use super::*;

#[derive(Deserialize)]
pub(super) struct OverviewQuery {
    uid: Option<u32>,
    counters: Option<u8>,
}

// Keep notification polls independent of the size of the connections JSON.
// The client only supplies a UID after checking that it has a single owner.
pub(super) async fn overview(
    State(state): State<Arc<AppState>>,
    Query(query): Query<OverviewQuery>,
) -> Response {
    let groups: Vec<_> = {
        let route = state.tunnel.route_snapshot();
        route.proxies.values().filter_map(|proxy| {
            proxy.members()?;
            Some(serde_json::json!({
                "name": proxy.name(),
                "type": proxy.adapter_type().to_string(),
                "now": proxy.current().unwrap_or_default(),
                "hidden": proxy.group_display().is_some_and(|d| d.hidden),
            }))
        }).collect()
    };
    let mut result = serde_json::json!({
        "mode": state.tunnel.mode().to_string(),
        "proxies": groups,
    });
    #[cfg(target_os = "android")]
    if let Some(uid) = query.uid.filter(|id| *id > 0) {
        result["uid"] = uid.into();
        result["outlets"] = serde_json::json!(state.tunnel.statistics().minclash_outlets(uid));
    }
    if query.counters == Some(1) {
        #[cfg(target_os = "android")]
        let device = meow_common::minclash_instance::current().device;
        #[cfg(not(target_os = "android"))]
        let device = "minclash0";
        for field in ["rx", "tx"] {
            let path = format!("/sys/class/net/{device}/statistics/{field}_bytes");
            if let Ok(value) = tokio::fs::read_to_string(path).await {
                if let Ok(bytes) = value.trim().parse::<u64>() {
                    result[field] = bytes.into();
                }
            }
        }
    }
    Json(result).into_response()
}

#[derive(Deserialize)]
pub(super) struct MinClashStatisticsQuery {
    details: Option<String>,
    apps: Option<String>,
}

pub(super) async fn minclash_statistics(
    State(state): State<Arc<AppState>>,
    Query(query): Query<MinClashStatisticsQuery>,
) -> Response {
    static SESSION: std::sync::LazyLock<uuid::Uuid> = std::sync::LazyLock::new(uuid::Uuid::new_v4);
    let stats = state.tunnel.statistics();
    let (upload, download) = stats.snapshot();
    let mut result = serde_json::json!({
        "session": SESSION.to_string(),
        "uploadTotal": upload,
        "downloadTotal": download,
    });
    if query.details.as_deref() == Some("1") {
        result["connections"] = stats.active_connection_count().into();
        let memory = read_rss_bytes().await;
        if memory != 0 {
            result["memory"] = memory.into();
        }
    }
    #[cfg(target_os = "android")]
    if query.apps.as_deref() == Some("1") {
        let apps: Vec<_> = stats.minclash_app_totals().into_iter().map(|(uid, (up, down))| {
            serde_json::json!({"uid": uid, "uploadTotal": up, "downloadTotal": down})
        }).collect();
        result["apps"] = apps.into();
    }
    Json(result).into_response()
}

