#[tokio::test(start_paused = true)]
async fn baseline() {
    let v6 = "[2400::1]:443".parse().unwrap();
    let v4 = "8.8.8.8:443".parse().unwrap();
    for addresses in [vec![v6], vec![v6, v4]] {
        let start = Instant::now();
        let result = connect_candidates_before(addresses, start + Duration::from_secs(5), |a| async move {
            if a.is_ipv6() { std::future::pending::<()>().await; }
            sleep(Duration::from_millis(40)).await;
            Ok(a)
        }).await;
        println!("baseline {result:?} {:?}",start.elapsed());
        assert_eq!(start.elapsed().as_millis(), if result.is_ok(){290}else{5000});
    }
}
use super::{connect_candidates_before, updated};
use std::future::pending;

fn v6(n: u16) -> IpAddr {
    format!("2400:{n}::1").parse().unwrap()
}
fn v4() -> IpAddr { "8.8.8.8".parse().unwrap() }
fn wifi() -> String { "wifi-1".into() }

async fn blackhole(state: &Mutex<Health>, n: u16) -> u128 {
    let start = Instant::now();
    let attempt = track(state, wifi, v6(n), pending::<io::Result<()>>());
    let outcome = tokio::time::timeout(Duration::from_secs(5), attempt).await;
    if let Ok(error) = outcome {
        assert_eq!(error.unwrap_err().kind(), io::ErrorKind::TimedOut);
    }
    start.elapsed().as_millis()
}

#[tokio::test(start_paused = true)]
async fn hotspot_two_silent_prefixes() {
    let state = Mutex::new(Health::default());
    track(&state, wifi, v4(), async { Ok(()) }).await.unwrap();
    let pair = tokio::join!(blackhole(&state, 1), blackhole(&state, 2));
    assert_eq!(pair, (800, 800));
    let mut h = state.lock().unwrap();
    assert!(h.degraded());
    h.update("another-hotspot".into());
    assert!(!h.degraded());
}

#[tokio::test(start_paused = true)]
async fn shared_blackhole_and_same_network_recovery() {
    let state = Mutex::new(Health::default());
    track(&state, wifi, v4(), async {Ok(())}).await.unwrap();
    let observed = tokio::join!(blackhole(&state, 1), blackhole(&state, 2), blackhole(&state, 3));
    assert_eq!(observed, (800,800,800));
    for _ in 0..7 { assert_eq!(blackhole(&state, 4).await, 350); }
    let start = Instant::now();
    track(&state, wifi, v6(5), async {
        sleep(Duration::from_millis(800)).await;
        Ok(())
    }).await.unwrap();
    assert_eq!(start.elapsed().as_millis(), 800);
    assert!(!state.lock().unwrap().degraded());
    assert_eq!(blackhole(&state, 1).await, 5000);
}

#[tokio::test(start_paused = true)]
async fn isolated_loss_and_explicit_failures() {
    let state = Mutex::new(Health::default());
    track(&state, wifi, v4(), async {Ok(())}).await.unwrap();
    for _ in 0..4 { assert_eq!(blackhole(&state, 1).await, 5000); }
    for kind in [io::ErrorKind::NetworkUnreachable, io::ErrorKind::ConnectionRefused] {
        let start = Instant::now();
        for i in 2..6 {
            let e = track(&state, wifi, v6(i), async { Err::<(),_>(io::Error::from(kind)) }).await;
            assert_eq!(e.unwrap_err().kind(), kind);
        }
        assert_eq!(start.elapsed(), Duration::ZERO);
    }
    assert!(!state.lock().unwrap().degraded());
    assert_eq!(tokio::join!(blackhole(&state, 1), blackhole(&state, 2), blackhole(&state, 3)), (5000,5000,5000));
    for ip in ["::1","fd00::1","fe80::1","198.18.1.1","10.1.1.1","64:ff9b::1"] {
        assert!(!public(ip.parse().unwrap()));
    }
}

#[tokio::test(start_paused = true)]
async fn ipv6_only_and_late_events() {
    let state = Mutex::new(Health::default());
    assert_eq!(tokio::join!(blackhole(&state, 1), blackhole(&state, 2), blackhole(&state, 3)), (5000,5000,5000));
    track(&state, wifi, v4(), async {Ok(())}).await.unwrap();
    assert!(state.lock().unwrap().degraded());
    let start = Instant::now();
    let network = || if start.elapsed().as_millis()<10 {wifi()} else {"wifi-2".into()};
    let (old,new) = tokio::join!(
        track(&state, network, v6(1), async { sleep(Duration::from_millis(450)).await; Ok(()) }),
        async {
            sleep(Duration::from_millis(10)).await;
            track(&state, network, v6(2), async { sleep(Duration::from_millis(30)).await; Ok(()) }).await.unwrap();
            assert_eq!(start.elapsed().as_millis(), 40);
            state.lock().unwrap().v6
        }
    );
    old.unwrap();
    let mut h=state.lock().unwrap();
    assert_eq!(h.v6,new);
    assert!(h.v4.is_none() && h.silent.is_empty());
    h.observe(1, 77, Instant::now());
    assert!(h.silent.is_empty());
}

#[tokio::test(start_paused = true)]
async fn race_and_scope() {
    use std::sync::atomic::{AtomicUsize,Ordering};
    struct Live<'a>(&'a AtomicUsize);
    impl Drop for Live<'_> { fn drop(&mut self){self.0.fetch_sub(1,Ordering::SeqCst);} }
    let v6 = SocketAddr::new(v6(1),443);
    let v4 = SocketAddr::new(v4(),443);
    for (direct, addresses, healthy, expected, winner) in [
        (true,vec![v6,v4],false,140,v4),
        (false,vec![v6,v4],false,290,v4),
        (true,vec![v6,v4],true,40,v6),
        (true,vec![v4],true,40,v4),
        (true,vec![v6],true,40,v6),
    ] {
        let start=Instant::now();
        let live=AtomicUsize::new(0);
        let result=DIRECT.scope(direct, updated(addresses,start+Duration::from_secs(5),|a| {
            let live=&live;
            async move {
                live.fetch_add(1,Ordering::SeqCst);
                let _guard=Live(live);
                if a.is_ipv6() && !healthy { pending::<()>().await; }
                sleep(Duration::from_millis(40)).await;
                Ok(a)
            }
        })).await.unwrap();
        assert_eq!(live.load(Ordering::SeqCst),0);
        assert_eq!(result,winner);
        assert_eq!(start.elapsed().as_millis(),expected);
    }
}

#[tokio::test(start_paused = true)]
async fn bypass_and_expiry() {
    let addr = SocketAddr::new(v6(1), 443);
    let start = Instant::now();
    let result = connect(addr, async { Err::<(),_>(io::ErrorKind::NetworkUnreachable.into()) }).await;
    assert_eq!(result.unwrap_err().kind(), io::ErrorKind::NetworkUnreachable);
    assert_eq!(start.elapsed(), Duration::ZERO);
    let state = Mutex::new(Health::default());
    track(&state, wifi, v4(), async {Ok(())}).await.unwrap();
    let _ = tokio::join!(blackhole(&state, 1), blackhole(&state, 2), blackhole(&state, 3));
    assert!(state.lock().unwrap().degraded());
    sleep(WINDOW).await;
    assert!(!state.lock().unwrap().degraded());
}
#[test]
fn syn_feedback_is_scoped_and_quotes_no_payload() {
    use crate::android_syn::{syn, unreachable};
    let mut p = vec![0u8; 72];
    p[0] = 0x60;
    p[5] = 32;
    p[6] = 6;
    p[8] = 0xfd;
    p[24] = 0x24;
    p[40..44].copy_from_slice(&[0x22, 0x11, 1, 187]);
    p[44..48].copy_from_slice(&[1, 2, 3, 4]);
    p[52] = 0x60;
    p[53] = 0xc2; // SYN with ECN
    p[64..].fill(0xff);
    let (src, dst) = syn(&p).unwrap();
    assert_eq!((src.port(), dst.port()), (8721, 443));
    let reply = unreachable(&p);
    assert_eq!(&reply[40..42], &[1, 0]);
    assert_eq!(&reply[8..24], &p[24..40]);
    assert_eq!(&reply[24..40], &p[8..24]);
    assert_eq!(&reply[48..], &p[..64]);
    assert_eq!(reply[5], 72);
    let mut sum = 58 + 72;
    for word in reply[8..].chunks_exact(2) {
        sum += u32::from(u16::from_be_bytes([word[0], word[1]]));
    }
    while sum > 65535 { sum = (sum >> 16) + (sum & 65535); }
    assert_eq!(sum, 65535);
    for (i, value) in [(53, 0x12), (53, 0x10), (53, 0x04), (6, 44), (52, 0x40),
                        (52, 0xf0), (5, 16), (24, 255), (8, 0)] {
        let mut invalid = p.clone();
        invalid[i] = value;
        assert!(syn(&invalid).is_none());
    }
    for n in 0..p.len() { assert!(syn(&p[..n]).is_none()); }
    p[42..44].copy_from_slice(&53u16.to_be_bytes());
    assert!(syn(&p).is_none());
}

#[tokio::test(start_paused = true)]
async fn syn_rechecks_success_handoff_and_recovery() {
    let mut h = Health::default();
    h.update(wifi());
    let epoch = h.epoch;
    h.success(epoch, false);
    for i in 0..2 {
        assert!(!reject(&mut h, epoch));
        h.observe(epoch, i, Instant::now());
    }
    for _ in 1..=12 { assert!(reject(&mut h, epoch)); }
    assert!(!sample(&mut h, SocketAddr::new(v6(1), 53)));
    let dst = SocketAddr::new(v6(1), 443);
    assert!(sample(&mut h, dst));
    assert!(!sample(&mut h, dst));
    sleep(Duration::from_secs(2)).await;
    assert!(sample(&mut h, dst));
    h.success(epoch, true);
    assert!(!reject(&mut h, epoch));
    h.update("wifi-2".into());
    h.success(h.epoch, false);
    for i in 0..3 { h.observe(h.epoch, i, Instant::now()); }
    assert!(!reject(&mut h, epoch));
    let current = h.epoch;
    assert!(reject(&mut h, current));
    sleep(WINDOW).await;
    assert!(!reject(&mut h, current));
    assert!(syn_epoch(v4()).is_none());

}

#[tokio::test(start_paused = true)]
async fn successful_probe_restores_without_an_application_handshake() {
    let epoch = {
        let mut h = STATE.lock().unwrap();
        h.update(wifi());
        let epoch = h.epoch;
        h.success(epoch, false);
        for i in 0..3 { h.observe(epoch, i, Instant::now()); }
        epoch
    };
    assert_eq!(syn_epoch(v6(1)), Some(epoch));
    let target = SocketAddr::new(v6(1), 443);
    sent(epoch, target);
    tokio::task::yield_now().await;
    assert!(reject_syn(epoch));
    sleep(Duration::from_millis(41)).await;
    assert!(!reject_syn(epoch));
    assert!(syn_epoch(v6(1)).is_none());
}
