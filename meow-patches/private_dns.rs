//! App-originated DNS only. A system resolver socket cannot identify its caller.
use meow_common::{AdapterType, Metadata, Network, Proxy, TunnelMode};
use meow_dns::{client::DnsClient, server};
use meow_tunnel::Tunnel;
use std::{io, net::SocketAddr, sync::Arc, time::Duration};
use tokio::io::{AsyncRead, AsyncWrite, AsyncWriteExt};

#[path = "dns_scope.rs"]
mod scope;

type Path = Option<Arc<dyn Proxy>>;

pub(super) fn selected_node(tunnel: &Tunnel) -> Path {
    let group = tunnel.proxy(scope::OUTLET)?;
    if !matches!(group.adapter_type(), AdapterType::Selector) { return None; }
    let node = group.unwrap_proxy(&Metadata::default(), false)?;
    if matches!(node.adapter_type(), AdapterType::Direct | AdapterType::Compatible | AdapterType::Dns |
        AdapterType::Pass | AdapterType::PassRule | AdapterType::Rematch)
        || (node.addr().parse::<SocketAddr>().is_err() && !node.addr().rsplit_once(':')
            .is_some_and(|(ip, port)| ip.parse::<std::net::Ipv6Addr>().is_ok() && port.parse::<u16>().is_ok())) { return None; }
    Some(node)
}

// Outer None is the ordinary path. Inner None must fail closed.
pub(super) fn route(tunnel: &Tunnel, uid: Option<u32>) -> Option<Path> {
    let resolver = tunnel.resolver();
    let apps = resolver.private_apps.as_ref()?;
    let protected = &meow_common::minclash_protection::policy().apps;
    let Some(uid) = uid else {
        // Do not guess an outlet when an explicit private UID could own this query.
        return protected.values().any(|target| target == scope::OUTLET).then_some(None);
    };
    let target = protected.get(&uid);
    let package = super::android_owner::package_name(uid);
    scope::selected(target.map(String::as_str), matches!(tunnel.mode(), TunnelMode::Rule),
        package.as_deref(), apps).then(|| selected_node(tunnel))
}

pub(super) async fn answer(tunnel: &Tunnel, path: Path, wire: &[u8]) -> Option<Vec<u8>> {
    let result = async {
        let node = path?;
        let reply = DnsClient::private_wire(node.clone(), wire).await?;
        Arc::ptr_eq(&node, &selected_node(tunnel)?).then_some(reply)
    }.await;
    result.or_else(|| {
        if wire.len() < 12 { return None; }
        let mut fail = wire.to_vec();
        fail[2] = 0x80 | (wire[2] & 1);
        fail[3] = 0x82;
        Some(fail)
    })
}

pub(super) async fn serve_tcp<S: AsyncRead + AsyncWrite + Unpin>(
    mut stream: S, tunnel: &Tunnel, src: SocketAddr, dst: SocketAddr,
    budget: Arc<tokio::sync::Semaphore>,
) -> io::Result<()> {
    loop {
        let exchange = async {
            let Some(query) = server::read_dns_frame(&mut stream, 65535).await? else {
                stream.shutdown().await?;
                return Ok::<bool, io::Error>(false);
            };
            let current = tunnel.resolver();
            let path = if current.private_apps.is_some() {
                route(tunnel, super::android_owner::lookup(Network::Tcp, src, dst).await.map(|o| o.uid))
            } else { None };
            let response = if let Some(path) = path {
                let Ok(_permit) = budget.try_acquire() else { return Ok(false) };
                answer(tunnel, path, &query).await
            } else {
                server::answer_wire(&query, &current, &budget).await?
            };
            let Some(bytes) = response else { return Ok(false) };
            server::write_dns_frame(&mut stream, &bytes).await?;
            Ok(true)
        };
        if !tokio::time::timeout(Duration::from_secs(30), exchange).await?? { return Ok(()) }
    }
}
