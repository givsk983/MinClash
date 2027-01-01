"""Exercise the Android resolver's actual deadline logic with paused Tokio time."""
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from build_rust_core import source_tree  # noqa: E402


def recovery_code():
    """The pooled DoT/DoH recovery methods the fork inlines into the DNS client."""
    code = (source_tree() / "crates/meow-dns/src/client.rs").read_text(encoding="utf-8")
    start = code.index("    async fn tls_exchange_pooled(\n")
    return code[start:code.index('\n    #[cfg(feature = "encrypted")]\n    async fn minclash_pooled_attempt(\n')]


(ROOT / "build").mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
    project = Path(tmp)
    (project / "Cargo.lock").write_bytes((ROOT / "module-src/protection/Cargo.lock").read_bytes())
    (project / "Cargo.toml").write_text("""
[package]
name = "dns-recovery-check"
version = "0.1.0"
edition = "2024"
[features]
doh-h2 = []
[dependencies]
tokio = { version = "1", features = ["rt", "macros", "sync", "time", "test-util"] }
""", encoding="utf-8")
    (project / "src").mkdir()
    source = """
use std::{cell::Cell, time::Duration};
use tokio::time::{sleep, Instant};
type Message = u8;
type ExpectedResponse = ();
#[allow(dead_code)]
#[derive(Debug, PartialEq)]
enum ClientError { Io(()), Timeout(Duration) }
#[allow(dead_code)]
struct Stream { h2: bool }
#[allow(dead_code)]
struct Ssl(bool);
#[allow(dead_code)]
impl Stream { fn ssl(&self) -> Ssl { Ssl(self.h2) } }
#[allow(dead_code)]
impl Ssl { fn selected_alpn_protocol(&self) -> Option<&'static [u8]> { self.0.then_some(b"h2".as_slice()) } }
#[allow(dead_code)]
enum Transport { Doh {}, Dot }
impl Default for Transport { fn default() -> Self { Transport::Doh {} } }
struct PooledTls { stream: Stream, est_rtt: Duration }
struct PoolEntry { element: PooledTls, generation: u32 }
#[derive(Default)]
struct Pool(Cell<u32>, Cell<u32>);
impl Pool {
    fn generation(&self) -> u32 { 1 + self.1.get() }
    async fn push(&self, entry: PoolEntry) {
        assert_eq!(entry.generation, 1);
        let _ = (entry.element.stream.h2, entry.element.est_rtt);
        self.0.set(self.0.get()+1);
    }
}
#[cfg(feature = "doh-h2")]
use std::sync::Arc;
#[cfg(feature = "doh-h2")]
struct DohH2Conn { generation: u32 }
#[cfg(feature = "doh-h2")]
#[allow(dead_code)]
#[derive(Default)]
enum DohH2Slot { #[default] Empty, Dialing(u32, tokio::sync::watch::Receiver<bool>), Ready(Arc<DohH2Conn>) }
#[cfg(feature = "doh-h2")]
#[derive(Default)]
struct Slot(std::sync::Mutex<DohH2Slot>);
#[cfg(feature = "doh-h2")]
impl Slot { fn lock(&self) -> std::sync::MutexGuard<'_, DohH2Slot> { self.0.lock().unwrap() } }
#[derive(Default)]
#[allow(dead_code)]
struct Client {
    tls_pool: Pool, tls_pool_disabled: bool, transport: Transport, h2: bool, reset_in_dial: bool,
    #[cfg(feature = "doh-h2")] doh_h2: Slot,
    pooled: u64, fresh: u64, calls: Cell<u32>
}
impl Client {
    async fn minclash_pooled_attempt(&self, _: &[u8], _: &()) -> Result<u8, ClientError> {
        sleep(Duration::from_millis(self.pooled)).await;
        Ok(1)
    }
    async fn tls_dial_handshake(&self) -> Result<Stream, ClientError> {
        self.calls.set(self.calls.get()+1);
        if self.fresh == 0 { return Err(ClientError::Io(())) }
        sleep(Duration::from_millis(self.fresh)).await;
        Ok(Stream { h2: self.h2 })
    }
    async fn tls_message_exchange(&self, _: &mut Stream, _: &[u8], _: &()) -> Result<(u8,bool), ClientError> {
        Ok((2,true))
    }
    #[cfg(feature = "doh-h2")]
    async fn doh_h2_connect(&self, stream: Stream, generation: u32) -> Result<Arc<DohH2Conn>, ClientError> {
        assert!(stream.h2);
        if self.reset_in_dial { self.tls_pool.1.set(self.tls_pool.1.get() + 1); }
        Ok(Arc::new(DohH2Conn { generation }))
    }
    #[cfg(feature = "doh-h2")]
    async fn doh_h2_exchange(&self, conn: &Arc<DohH2Conn>, _: &[u8], _: &()) -> Result<u8, ClientError> {
        let _ = conn.generation;
        Ok(3)
    }
    OVERLAY
}
#[tokio::main(flavor="current_thread", start_paused=true)]
async fn main() {
    for (pooled,fresh,budget,answer,elapsed,calls) in [
        (40,20,5000,1,40,0), (4800,100,5000,2,650,1),
        (610,500,5000,1,610,1), (900,0,5000,1,900,1),
        (4800,4500,5000,1,4800,1), (2800,4000,5000,1,2800,1),
        (900,100,300,0,300,0)
    ] {
        let client = Client { pooled, fresh, calls:Cell::new(0), ..Default::default() };
        let t = Instant::now();
        let timeout = Duration::from_millis(budget);
        let result = tokio::time::timeout(timeout,client.tls_exchange_pooled(&[], &())).await
            .unwrap_or(Err(ClientError::Timeout(timeout)));
        let limit = Duration::from_millis(elapsed);
        assert_eq!(result, if answer == 0 { Err(ClientError::Timeout(limit)) } else { Ok(answer) });
        assert!(t.elapsed() >= limit && t.elapsed() <= limit + Duration::from_millis(5));
        assert_eq!(client.calls.get(),calls);
        assert_eq!(client.tls_pool.0.get(), u32::from(answer == 2));
    }
    tokio::task::LocalSet::new().run_until(async {
        let tasks: Vec<_> = (0..8).map(|_| tokio::task::spawn_local(async {
            let c = Client { pooled:4800, fresh:0, calls:Cell::new(0), ..Default::default() };
            assert_eq!(c.tls_exchange_pooled(&[], &()).await, Ok(1));
            assert_eq!(c.calls.get(), 1);
        })).collect();
        sleep(Duration::from_millis(600)).await;
        let c = Client { pooled:1500, fresh:20, calls:Cell::new(0), ..Default::default() };
        let start = Instant::now();
        assert_eq!(c.tls_exchange_pooled(&[], &()).await, Ok(2));
        assert!(start.elapsed() <= Duration::from_millis(575));
        for task in tasks { task.await.unwrap(); }
    }).await;
    #[cfg(feature = "doh-h2")]
    {
        // A fresh h2 dial that beats a stalled shared conn replaces the slot,
        // so the next query uses it at once. A live dial, a pool reset during
        // the dial or a disabled pool leave the slot to their own owners.
        let old = Arc::new(DohH2Conn { generation: 1 });
        let (live_tx, live_rx) = tokio::sync::watch::channel(false);
        let (dead_tx, dead_rx) = tokio::sync::watch::channel(false);
        drop(dead_tx);
        for (slot, reset, disabled, replaced) in [
            (DohH2Slot::Ready(Arc::clone(&old)), false, false, true),
            (DohH2Slot::Empty, false, false, true),
            (DohH2Slot::Dialing(1, dead_rx.clone()), false, false, true),
            (DohH2Slot::Dialing(1, live_rx.clone()), false, false, false),
            (DohH2Slot::Ready(Arc::clone(&old)), true, false, false),
            (DohH2Slot::Ready(Arc::clone(&old)), false, true, false),
        ] {
            let c = Client { pooled: 4800, fresh: 100, h2: true, reset_in_dial: reset,
                             tls_pool_disabled: disabled, calls: Cell::new(0), ..Default::default() };
            *c.doh_h2.lock() = slot;
            let t = Instant::now();
            assert_eq!(c.tls_exchange_pooled(&[], &()).await, Ok(3));
            assert!(t.elapsed() <= Duration::from_millis(655));
            let fresh = matches!(&*c.doh_h2.lock(),
                DohH2Slot::Ready(conn) if !Arc::ptr_eq(conn, &old) && conn.generation == 1);
            assert_eq!(fresh, replaced);
            assert_eq!(c.tls_pool.0.get(), 0);
        }
        drop(live_tx);
        println!("PASS: DoH h2 extra dial replaces a stalled shared conn");
    }
    println!("PASS: DNS recovery, preserved fast path, competing dials, failure and deadlines");
}
"""
    overlay = recovery_code()
    (project / "src/main.rs").write_text(source.replace("OVERLAY", overlay), encoding="utf-8")
    for features in ([], ["--features", "doh-h2"]):
        subprocess.run(["cargo", "run", "--quiet", "--offline", *features], cwd=project, check=True)
