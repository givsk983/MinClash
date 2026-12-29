"""Exercise the Android resolver's actual deadline logic with paused Tokio time."""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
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
struct PooledTls { stream: (), est_rtt: Duration }
struct PoolEntry { element: PooledTls, generation: u32 }
#[derive(Default)]
struct Pool(Cell<u32>);
impl Pool {
    fn generation(&self) -> u32 { 1 }
    async fn push(&self, entry: PoolEntry) {
        assert_eq!(entry.generation, 1);
        let _ = (entry.element.stream, entry.element.est_rtt);
        self.0.set(self.0.get()+1);
    }
}
#[derive(Default)]
struct Client {
    tls_pool: Pool, tls_pool_disabled: bool,
    pooled: u64, fresh: u64, calls: Cell<u32>
}
impl Client {
    async fn minclash_pooled_attempt(&self, _: &[u8], _: &()) -> Result<u8, ClientError> {
        sleep(Duration::from_millis(self.pooled)).await;
        Ok(1)
    }
    async fn tls_dial_handshake(&self) -> Result<(), ClientError> {
        self.calls.set(self.calls.get()+1);
        if self.fresh == 0 { return Err(ClientError::Io(())) }
        sleep(Duration::from_millis(self.fresh)).await;
        Ok(())
    }
    async fn tls_message_exchange(&self, _: &mut (), _: &[u8], _: &()) -> Result<(u8,bool), ClientError> {
        Ok((2,true))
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
    println!("PASS: DNS recovery, preserved fast path, competing dials, failure and deadlines");
}
"""
    overlay = (ROOT / "meow-patches/dns_recovery.rs").read_text(encoding="utf-8")
    (project / "src/main.rs").write_text(source.replace("OVERLAY", overlay), encoding="utf-8")
    subprocess.run(["cargo", "run", "--quiet", "--offline"], cwd=project, check=True)
