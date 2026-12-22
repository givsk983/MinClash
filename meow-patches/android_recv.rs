//! Read the ingress interface in the same syscall as the payload. Peer
//! addresses alone cannot distinguish an injected packet from a real reply.
use std::{io, mem::size_of, net::SocketAddr, os::fd::AsRawFd, task::{Context, Poll}};
use tokio::{io::Interest, net::UdpSocket};

pub(super) fn enable(socket: &UdpSocket, v4: bool) -> io::Result<()> {
    let (level, option) = if v4 {
        (libc::IPPROTO_IP, libc::IP_PKTINFO)
    } else {
        (libc::IPPROTO_IPV6, libc::IPV6_RECVPKTINFO)
    };
    let on = 1i32;
    // SAFETY: borrowed live fd and integer option of the indicated length.
    if unsafe { libc::setsockopt(socket.as_raw_fd(), level, option,
        (&on as *const i32).cast(), size_of::<i32>() as _) } != 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

fn receive(socket: &UdpSocket, buf: &mut [u8]) -> io::Result<Option<(usize, SocketAddr)>> {
    // SAFETY: recvmsg fills the socket2 address storage and its actual length.
    // iovec and cmsghdr-aligned ancillary storage remain live throughout.
    let ((n, index), addr) = unsafe {
        socket2::SockAddr::try_init(|name, len| {
            let mut msg: libc::msghdr = std::mem::zeroed();
            let mut control = [0usize; 32];
            let mut iov = libc::iovec { iov_base: buf.as_mut_ptr().cast(), iov_len: buf.len() };
            msg.msg_name = name.cast();
            msg.msg_namelen = *len;
            msg.msg_iov = &mut iov;
            msg.msg_iovlen = 1;
            msg.msg_control = control.as_mut_ptr().cast();
            msg.msg_controllen = std::mem::size_of_val(&control) as _;
            let n = libc::recvmsg(socket.as_raw_fd(), &mut msg, libc::MSG_DONTWAIT);
            if n < 0 { return Err(io::Error::last_os_error()); }
            *len = msg.msg_namelen;
            let mut c = libc::CMSG_FIRSTHDR(&msg);
            while !c.is_null() {
                let bytes = (*c).cmsg_len as usize;
                match ((*c).cmsg_level, (*c).cmsg_type) {
                    (libc::IPPROTO_IP, libc::IP_PKTINFO)
                        if bytes >= libc::CMSG_LEN(size_of::<libc::in_pktinfo>() as _) as usize => {
                        return Ok((n as usize, (*libc::CMSG_DATA(c).cast::<libc::in_pktinfo>()).ipi_ifindex as u32));
                    }
                    (libc::IPPROTO_IPV6, libc::IPV6_PKTINFO)
                        if bytes >= libc::CMSG_LEN(size_of::<libc::in6_pktinfo>() as _) as usize => {
                        return Ok((n as usize, (*libc::CMSG_DATA(c).cast::<libc::in6_pktinfo>()).ipi6_ifindex as u32));
                    }
                    _ => c = libc::CMSG_NXTHDR(&msg, c),
                }
            }
            Err(io::Error::new(io::ErrorKind::InvalidData, "DIRECT UDP missing ingress interface"))
        })?
    };
    if !meow_common::android_ingress::TUN.external(index) {
        return Ok(None);
    }
    Ok(Some((n, addr.as_socket().ok_or_else(|| io::Error::other("invalid UDP sender"))?)))
}

pub(super) fn poll_recv(socket: &UdpSocket, cx: &mut Context<'_>, buf: &mut [u8])
    -> Poll<io::Result<(usize, SocketAddr)>> {
    // Consume rejected packets without reporting WouldBlock to Tokio until
    // the kernel actually says EAGAIN. Yield even on a busy rejected queue.
    for _ in 0..32 {
        std::task::ready!(socket.poll_recv_ready(cx))?;
        match socket.try_io(Interest::READABLE, || receive(socket, buf)) {
            Ok(Some(packet)) => return Poll::Ready(Ok(packet)),
            Ok(None) => continue,
            Err(e) if e.kind() == io::ErrorKind::WouldBlock => continue,
            Err(e) => return Poll::Ready(Err(e)),
        }
    }
    cx.waker().wake_by_ref();
    Poll::Pending
}
