//! TUN DIRECT only. The supervisor publishes an opaque generation for a
//! shared default interface. Never infer a destination from another family.
use std::{
    future::Future,
    io,
    net::{IpAddr, SocketAddr},
    sync::{Arc, LazyLock, Mutex},
};
use tokio::{
    sync::Notify,
    time::{Duration, Instant, sleep},
};

tokio::task_local! { pub static DIRECT: bool; }

pub fn active() -> bool {
    DIRECT.try_with(|v| *v).unwrap_or(false)
}

// One optional second chance inside a still-live dual-stack race. A route
// error alone never starts a timer, keeps a request alive or sends traffic.
// Only a later successful DIRECT dial to this exact endpoint can wake it.
type Wins = tokio::sync::broadcast::Sender<SocketAddr>;
static WINS: std::sync::OnceLock<Wins> = std::sync::OnceLock::new();

pub fn connected(addr: SocketAddr) {
    if active() {
        if let Some(tx) = WINS.get().filter(|tx| tx.receiver_count() != 0) {
            let _ = tx.send(addr);
        }
    }
}

#[derive(Default)]
pub struct Recovery {
    waiting: Option<(SocketAddr, tokio::sync::broadcast::Receiver<SocketAddr>)>,
    used: bool,
}

impl Recovery {
    pub fn failed(&mut self, addr: SocketAddr, error: &io::Error) {
        if self.used || !active() || !public(addr.ip())
            || error.kind() != io::ErrorKind::NetworkUnreachable {
            return;
        }
        let tx = WINS.get_or_init(|| tokio::sync::broadcast::channel(64).0);
        self.waiting = Some((addr, tx.subscribe()));
        self.used = true;
    }

    pub async fn next(&mut self) -> SocketAddr {
        if let Some((addr, rx)) = self.waiting.as_mut() {
            use tokio::sync::broadcast::error::RecvError;
            loop {
                match rx.recv().await {
                    Ok(winner) if winner == *addr => {
                        let retry = *addr;
                        self.waiting = None;
                        return retry;
                    }
                    // A burst of unrelated wins must not end the wait.
                    Ok(_) | Err(RecvError::Lagged(_)) => {}
                    Err(RecvError::Closed) => break,
                }
            }
            self.waiting = None;
        }
        std::future::pending().await
    }
}

const WINDOW: Duration = Duration::from_secs(30);
const OBSERVE: Duration = Duration::from_millis(800);
const SHORT: Duration = Duration::from_millis(350);

#[derive(Default)]
struct Health {
    network: String,
    epoch: u64,
    v4: Option<Instant>,
    v6: Option<Instant>,
    silent: Vec<(u32, Instant)>,
    attempts: u32,
    probe: Option<Instant>,
    report: Option<Instant>,
    rejected: u32,
    changed: Arc<Notify>,
}

impl Health {
    fn update(&mut self, key: String) {
        if self.network != key {
            self.changed.notify_waiters();
            *self = Self {
                network: key,
                epoch: self.epoch.wrapping_add(1),
                ..Self::default()
            };
        }
    }

    fn degraded(&mut self) -> bool {
        self.silent.retain(|(_, t)| t.elapsed() < WINDOW);
        // Two unrelated silent prefixes plus a working IPv4 path on this uplink.
        self.silent.len() >= 2
            && self.v4.is_some_and(|t| t.elapsed() < WINDOW)
            && !self.v6.is_some_and(|t| t.elapsed() < WINDOW)
    }

    fn success(&mut self, epoch: u64, ipv6: bool) {
        if self.epoch != epoch {
            return;
        }
        if ipv6 {
            self.silent.clear();
            self.v6 = Some(Instant::now());
            self.attempts = 0;
            self.probe = None;
        } else {
            let was_degraded = self.degraded();
            self.v4 = Some(Instant::now());
            if !was_degraded && self.degraded() {
                self.changed.notify_waiters();
            }
        }
    }

    fn observe(&mut self, epoch: u64, prefix: u32, started: Instant) {
        if self.epoch != epoch || self.v6.is_some_and(|t| t >= started) {
            return;
        }
        let was_degraded = self.degraded();
        self.silent.retain(|(p, _)| *p != prefix);
        if self.silent.len() == 8 {
            self.silent.remove(0);
        }
        self.silent.push((prefix, Instant::now()));
        if !was_degraded && self.degraded() {
            self.changed.notify_waiters();
        }
    }
}

fn public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V6(v) => v.segments()[0] >> 13 == 1
            && !matches!(v.segments(), [0x2001, 0xdb8, ..]),
        IpAddr::V4(v) => !v.is_private() && !v.is_loopback() && !v.is_link_local()
            && !v.is_documentation() && !v.is_multicast()
            && !matches!(v.octets(), [0 | 224..=255, ..] | [100, 64..=127, ..]
                | [198, 18..=19, ..] | [192, 0, 0, _]),
    }
}

static STATE: LazyLock<Mutex<Health>> = LazyLock::new(Default::default);

fn network() -> String {
    std::fs::read_to_string(crate::minclash_instance::current().direct_network).unwrap_or_default()
}

// Capture before asynchronous ownership lookup. Recheck the same generation
// immediately before injecting an error, including intervening IPv6 success.
pub fn syn_epoch(ip: IpAddr) -> Option<u64> {
    if !ip.is_ipv6() || !public(ip) { return None; }
    let mut h = STATE.lock().ok()?;
    if !h.degraded() { return None; }
    h.update(network());
    h.degraded().then_some(h.epoch)
}

fn reject(h: &mut Health, epoch: u64) -> bool {
    h.epoch == epoch && h.degraded()
}

pub fn reject_syn(epoch: u64) -> bool {
    let Ok(mut h) = STATE.lock() else { return false; };
    h.update(network());
    reject(&mut h, epoch)
}

fn sample(h: &mut Health, dst: SocketAddr) -> bool {
    // Never open a new port or introduce a DNS lookup. Only sample a
    // public web destination the app just tried on this DIRECT path.
    if !matches!(dst.port(), 80 | 443) || !dst.is_ipv6() || !public(dst.ip())
        || h.probe.is_some_and(|t| t.elapsed() < Duration::from_secs(2))
    {
        return false;
    }
    h.probe = Some(Instant::now());
    true
}

pub fn sent(epoch: u64, dst: SocketAddr) {
    {
        let Ok(mut h) = STATE.lock() else { return; };
        if !reject(&mut h, epoch) { return; }
        h.rejected = h.rejected.saturating_add(1);
        if h.report.is_none_or(|t| t.elapsed() >= Duration::from_secs(1)) {
            tracing::info!("TUN DIRECT IPv6 SYN unreachable before handshake epoch={epoch} count={}", h.rejected);
            h.report = Some(Instant::now());
        }
        if !sample(&mut h, dst) { return; }
    }
    // Never complete an application handshake as a recovery probe. Use a
    // marked connect only, no application data, no retries or timer loop.
    tokio::spawn(async move {
        if !reject_syn(epoch) { return; }
        // A background sample may outlive the fast application fallback.
        // Its timeout must never extend the original degradation window.
        let result = tokio::time::timeout(Duration::from_secs(2), crate::connect_tcp(dst)).await;
        let Ok(mut h) = STATE.lock() else { return; };
        h.update(network());
        if h.epoch != epoch { return; }
        match result {
            Ok(Ok(_)) => h.success(epoch, true),
            Ok(Err(e)) if e.kind() == io::ErrorKind::ConnectionRefused => h.success(epoch, true),
            _ => {}
        }
    });
}

pub async fn connect<T>(
    addr: SocketAddr,
    dial: impl Future<Output = io::Result<T>>,
) -> io::Result<T> {
    if !active() || !public(addr.ip()) {
        return dial.await;
    }
    track(&STATE, network, addr.ip(), dial).await
}

async fn track<T>(
    state: &Mutex<Health>,
    network: impl Fn() -> String,
    ip: IpAddr,
    dial: impl Future<Output = io::Result<T>>,
) -> io::Result<T> {
    // Serialize reads with epoch changes. A late completion cannot install
    // an earlier snapshot. Missing or ambiguous routes disable learning.
    let current = || {
        let mut h = state.lock().unwrap_or_else(|e| e.into_inner());
        h.update(network());
        h
    };
    let policy = {
        let mut h = current();
        let degraded = ip.is_ipv6() && h.degraded();
        if degraded {
            h.attempts = h.attempts.wrapping_add(1);
        }
        // One full-budget opportunity per eight real dials, no probe traffic.
        let recovery = degraded && h.attempts % 8 == 0;
        (!h.network.is_empty()).then_some((h.epoch, degraded, recovery))
    };
    let Some((epoch, degraded, recovery)) = policy else {
        return dial.await;
    };
    let started = Instant::now();
    tokio::pin!(dial);
    let result = if let IpAddr::V6(v) = ip {
        tokio::select! {
            biased;
            r = &mut dial => r,
            _ = sleep(if degraded && !recovery { SHORT } else { OBSERVE }) => {
                let changed = {
                    let mut h = current();
                    if !degraded || recovery {
                        h.observe(epoch, (u128::from(v) >> 96) as u32, started);
                    }
                    if h.epoch == epoch && !recovery && h.degraded() {
                        return Err(io::ErrorKind::TimedOut.into());
                    }
                    h.changed.clone().notified_owned()
                };
                // Recheck already silent dials when another prefix or the
                // first working IPv4 connection completes the evidence.
                tokio::select! {
                    biased;
                    r = &mut dial => r,
                    _ = changed, if !recovery => {
                        let stop = {
                            let mut h = current();
                            h.epoch == epoch && h.degraded()
                        };
                        if stop { return Err(io::ErrorKind::TimedOut.into()); }
                        dial.await
                    }
                }
            }
        }
    } else {
        dial.await
    };
    // A refusal is not a usable IPv4 baseline. On IPv6 it disproves silence.
    if result.is_ok() || (ip.is_ipv6()
        && matches!(&result, Err(e) if e.kind() == io::ErrorKind::ConnectionRefused))
    {
        current().success(epoch, ip.is_ipv6());
    }
    result
}
