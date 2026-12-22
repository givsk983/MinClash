// Linux/Android companion to udp_ingress.rs. Uses the production recvmsg
// implementation. No TUN privileges required: designate loopback as the TUN.
extern crate self as meow_common;
mod android_ingress;
mod android_recv;

use std::{future::poll_fn, time::Duration};
use tokio::{net::UdpSocket, time::timeout};

#[tokio::test]
async fn rejected_queue_drains_and_next_interface_delivers() {
    #[cfg(windows)]
    let lo = 1u32; // simulated by the host lab
    #[cfg(not(windows))]
    // SAFETY: constant NUL-terminated interface name.
    let lo = unsafe { libc::if_nametoindex(c"lo".as_ptr()) };
    assert_ne!(lo, 0);
    for ip in ["127.0.0.1", "::1", "::ffff:127.0.0.1"] {
        let ip = ip.parse::<std::net::IpAddr>().unwrap().to_canonical();
        let peer = UdpSocket::bind((ip, 0)).await.unwrap();
        let dst = peer.local_addr().unwrap();
        let local = if ip.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" };
        for connected in [false, true] {
            let socket = UdpSocket::bind(local).await.unwrap();
            android_recv::enable(&socket, ip.is_ipv4()).unwrap();
            if connected { socket.connect(dst).await.unwrap(); }
            let target = (ip, socket.local_addr().unwrap().port());
            let mut buf = [0; 32];
            android_ingress::TUN.publish(lo);
            for _ in 0..40 {
                peer.send_to(b"echo", target).await.unwrap();
            }
            let read = poll_fn(|cx| android_recv::poll_recv(&socket, cx, &mut buf));
            assert!(timeout(Duration::from_millis(100), read).await.is_err());
            android_ingress::TUN.publish(lo + 1);
            for _ in 0..2 {
                peer.send_to(b"live", target).await.unwrap();
                let read = poll_fn(|cx| android_recv::poll_recv(&socket, cx, &mut buf));
                let (n, from) = timeout(Duration::from_secs(1), read).await.unwrap().unwrap();
                assert_eq!(from, dst);
                assert_eq!(&buf[..n], b"live");
            }
        }
    }
}
