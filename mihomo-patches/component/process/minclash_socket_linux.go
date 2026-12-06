package process

import (
	"bufio"
	"encoding/binary"
	"net/netip"
	"os"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"github.com/mdlayher/netlink"
	C "github.com/metacubex/mihomo/constant"
	"golang.org/x/sys/unix"
)

// MinClashSocketUID accepts only plausible endpoints with a unique UID. It
// does not use the process lookup's port-only fallback.
func MinClashSocketUID(m *C.Metadata) uint32 {
	return minclashCollectSocketOwner(m, (*socketOwner).considerNetlinkSockets, (*socketOwner).considerProcSockets, false).uniqueUID()
}

func init() {
	MinClashVerifiedSocketUID = func(m *C.Metadata) uint32 {
		if m.NetWork == C.TCP {
			if uid := minclashQueryExactTCPUID(m); uid != 0 {
				return uid
			}
		}
		return minclashCollectSocketOwner(m, (*socketOwner).considerCompleteNetlinkDump, (*socketOwner).considerProcSockets, true).verifiedCompleteUID(m.NetWork)
	}
}

type minclashDiagConn struct {
	fd  int
	seq uint32
	buf [32 * 1024]byte
}

var minclashDiagPool sync.Pool

func acquireMinClashDiagConn() (*minclashDiagConn, error) {
	if cached := minclashDiagPool.Get(); cached != nil {
		return cached.(*minclashDiagConn), nil
	}
	fd, err := unix.Socket(unix.AF_NETLINK, unix.SOCK_RAW|unix.SOCK_CLOEXEC, unix.NETLINK_INET_DIAG)
	if err != nil {
		return nil, err
	}
	if err := unix.Bind(fd, &unix.SockaddrNetlink{Family: unix.AF_NETLINK}); err != nil {
		_ = unix.Close(fd)
		return nil, err
	}
	conn := &minclashDiagConn{fd: fd}
	runtime.SetFinalizer(conn, (*minclashDiagConn).close)
	return conn, nil
}

func releaseMinClashDiagConn(conn *minclashDiagConn, healthy bool) {
	if conn == nil {
		return
	}
	if healthy {
		minclashDiagPool.Put(conn)
		return
	}
	runtime.SetFinalizer(conn, nil)
	conn.close()
}

func (c *minclashDiagConn) close() {
	if c.fd >= 0 {
		_ = unix.Close(c.fd)
		c.fd = -1
	}
}

func (c *minclashDiagConn) setTimeouts(remaining time.Duration) error {
	if remaining <= 0 {
		return unix.ETIMEDOUT
	}
	tv := unix.NsecToTimeval(remaining.Nanoseconds())
	if tv.Sec == 0 && tv.Usec == 0 {
		tv.Usec = 1
	}
	if err := unix.SetsockoptTimeval(c.fd, unix.SOL_SOCKET, unix.SO_SNDTIMEO, &tv); err != nil {
		return err
	}
	return unix.SetsockoptTimeval(c.fd, unix.SOL_SOCKET, unix.SO_RCVTIMEO, &tv)
}

func (c *minclashDiagConn) nextSeq() uint32 {
	c.seq++
	if c.seq == 0 {
		c.seq = 1
	}
	return c.seq
}

func minclashQueryExactTCPUID(m *C.Metadata) uint32 {
	src := m.SrcIP.Unmap()
	dst := m.DstIP.Unmap()
	if !src.IsValid() || src.IsUnspecified() || !dst.IsValid() || dst.IsUnspecified() || m.SrcPort == 0 || m.DstPort == 0 {
		return 0
	}
	if src.Is4() && dst.Is4() {
		if uid := queryExactTCPSocket(m, false); uid != 0 {
			return uid
		}
		return queryExactTCPSocket(m, true)
	}
	if src.Is6() && dst.Is6() {
		return queryExactTCPSocket(m, true)
	}
	return 0
}

func queryExactTCPSocket(m *C.Metadata, ipv6 bool) uint32 {
	request := inetDiagRequest{
		Family:   unix.AF_INET,
		Protocol: unix.IPPROTO_TCP,
		States:   0xffffffff,
		Cookie:   [2]uint32{0xffffffff, 0xffffffff},
	}
	src := m.SrcIP.Unmap()
	dst := m.DstIP.Unmap()
	if ipv6 {
		request.Family = unix.AF_INET6
		src16 := src.As16()
		dst16 := dst.As16()
		copy(request.Src[:], src16[:])
		copy(request.Dst[:], dst16[:])
	} else {
		src4 := src.As4()
		dst4 := dst.As4()
		copy(request.Src[:], src4[:])
		copy(request.Dst[:], dst4[:])
	}
	binary.BigEndian.PutUint16(request.SrcPort[:], m.SrcPort)
	binary.BigEndian.PutUint16(request.DstPort[:], m.DstPort)

	conn, err := acquireMinClashDiagConn()
	if err != nil {
		return 0
	}
	healthy := false
	defer func() { releaseMinClashDiagConn(conn, healthy) }()

	deadline := time.Now().Add(250 * time.Millisecond)
	if err := conn.setTimeouts(time.Until(deadline)); err != nil {
		return 0
	}
	seq := conn.nextSeq()
	message := netlink.Message{
		Header: netlink.Header{
			Length:   uint32(unix.NLMSG_HDRLEN + inetDiagRequestSize),
			Type:     SOCK_DIAG_BY_FAMILY,
			Flags:    netlink.Request,
			Sequence: seq,
		},
		Data: (*(*[inetDiagRequestSize]byte)(unsafe.Pointer(&request)))[:],
	}
	encoded, err := message.MarshalBinary()
	if err != nil {
		return 0
	}
	kernelAddr := &unix.SockaddrNetlink{Family: unix.AF_NETLINK}
	if err := unix.Sendto(conn.fd, encoded, 0, kernelAddr); err != nil {
		return 0
	}
	var owner socketOwner
	for {
		if err := conn.setTimeouts(time.Until(deadline)); err != nil {
			return 0
		}
		n, _, flags, from, err := unix.Recvmsg(conn.fd, conn.buf[:], nil, 0)
		if err == unix.EINTR {
			continue
		}
		peer, kernel := from.(*unix.SockaddrNetlink)
		if err != nil || !kernel || peer.Pid != 0 || flags&unix.MSG_TRUNC != 0 {
			return 0
		}
		replies, err := syscall.ParseNetlinkMessage(conn.buf[:n])
		if err != nil || len(replies) == 0 {
			return 0
		}
		for _, reply := range replies {
			if reply.Header.Seq != seq {
				return 0
			}
			switch reply.Header.Type {
			case unix.NLMSG_ERROR:
				// Wait for socket reuse only when the kernel explicitly rejects/misses the lookup.
				if len(reply.Data) >= 4 {
					healthy = true
				}
				return 0
			case SOCK_DIAG_BY_FAMILY:
				if len(reply.Data) == 0 || reply.Data[0] != request.Family || !owner.considerNetlinkRecord(m, reply.Data) {
					return 0
				}
				healthy = true
				return owner.verifiedUID()
			default:
				return 0
			}
		}
	}
}

func (owner *socketOwner) considerNetlinkSockets(m *C.Metadata, ipv6 bool) bool {
	address := m.SrcIP.Unmap()
	if ipv6 {
		address = netip.AddrFrom16(address.As16())
	}
	messages, err := querySocketByNetlink(m.NetWork.String(), address, int(m.SrcPort))
	if err != nil {
		return false
	}
	for _, message := range messages {
		owner.considerNetlinkRecord(m, message.Data)
	}
	return true
}

func (owner *socketOwner) considerNetlinkRecord(m *C.Metadata, data []byte) bool {
	if len(data) < inetDiagResponseSize {
		return false
	}
	response := (*inetDiagResponse)(unsafe.Pointer(&data[0]))
	var src, dst netip.Addr
	switch response.Family {
	case unix.AF_INET:
		src = netip.AddrFrom4([4]byte(response.Src[:4]))
		dst = netip.AddrFrom4([4]byte(response.Dst[:4]))
	case unix.AF_INET6:
		src = netip.AddrFrom16(response.Src)
		dst = netip.AddrFrom16(response.Dst)
	default:
		return false
	}
	owner.consider(m, netip.AddrPortFrom(src, binary.BigEndian.Uint16(response.SrcPort[:])),
		netip.AddrPortFrom(dst, binary.BigEndian.Uint16(response.DstPort[:])), response.UID)
	return true
}

// Read the terminal message ourselves because netlink.Conn.Execute discards it.
// An interrupted or truncated dump is not evidence that other UIDs are absent.
func (owner *socketOwner) considerCompleteNetlinkDump(m *C.Metadata, ipv6 bool) bool {
	request := inetDiagRequest{Family: unix.AF_INET, Protocol: unix.IPPROTO_TCP, States: 0xffffffff,
		Cookie: [2]uint32{0xffffffff, 0xffffffff}}
	if ipv6 {
		request.Family = unix.AF_INET6
	}
	if m.NetWork == C.UDP {
		request.Protocol = unix.IPPROTO_UDP
	}
	// Filter by port and family only, leaving both addresses and the remote port wildcarded.
	binary.BigEndian.PutUint16(request.SrcPort[:], m.SrcPort)
	conn, err := acquireMinClashDiagConn()
	if err != nil {
		return false
	}
	healthy := false
	defer func() { releaseMinClashDiagConn(conn, healthy) }()

	deadline := time.Now().Add(250 * time.Millisecond)
	if err := conn.setTimeouts(time.Until(deadline)); err != nil {
		return false
	}
	sequence := conn.nextSeq()
	message := netlink.Message{Header: netlink.Header{Length: uint32(unix.NLMSG_HDRLEN + inetDiagRequestSize),
		Type:  SOCK_DIAG_BY_FAMILY,
		Flags: netlink.Request | netlink.Dump, Sequence: sequence},
		Data: (*(*[inetDiagRequestSize]byte)(unsafe.Pointer(&request)))[:]}
	encoded, err := message.MarshalBinary()
	if err != nil {
		return false
	}
	if err := unix.Sendto(conn.fd, encoded, 0, &unix.SockaddrNetlink{Family: unix.AF_NETLINK}); err != nil {
		return false
	}
	complete := true
	for {
		if err := conn.setTimeouts(time.Until(deadline)); err != nil {
			return false
		}
		n, _, flags, from, err := unix.Recvmsg(conn.fd, conn.buf[:], nil, 0)
		if err == unix.EINTR {
			continue
		}
		peer, kernel := from.(*unix.SockaddrNetlink)
		if err != nil || !kernel || peer.Pid != 0 || flags&unix.MSG_TRUNC != 0 {
			return false
		}
		replies, err := syscall.ParseNetlinkMessage(conn.buf[:n])
		if err != nil || len(replies) == 0 {
			return false
		}
		for _, reply := range replies {
			if reply.Header.Seq != sequence {
				return false
			}
			if reply.Header.Flags&unix.NLM_F_DUMP_INTR != 0 {
				complete = false
			}
			switch reply.Header.Type {
			case unix.NLMSG_DONE:
				healthy = true
				return complete && (len(reply.Data) == 0 || len(reply.Data) >= 4 && binary.NativeEndian.Uint32(reply.Data) == 0)
			case SOCK_DIAG_BY_FAMILY:
				if len(reply.Data) == 0 || reply.Data[0] != request.Family || !owner.considerNetlinkRecord(m, reply.Data) {
					complete = false
				}
			default:
				return false
			}
		}
	}
}

func (owner *socketOwner) considerProcSockets(m *C.Metadata, ipv6 bool) bool {
	path := "/proc/net/" + m.NetWork.String()
	if ipv6 {
		path += "6"
	}
	file, err := os.Open(path)
	if err != nil {
		return false
	}
	defer file.Close()
	scanner := bufio.NewScanner(file)
	if !scanner.Scan() { // column headings
		return false
	}
	for scanner.Scan() {
		fields := strings.Fields(scanner.Text())
		if len(fields) < 10 {
			return false
		}
		src, srcPort, err := parseHexAddrPort(fields[1], ipv6)
		if err != nil {
			return false
		}
		if srcPort != m.SrcPort {
			continue
		}
		dst, dstPort, err := parseHexAddrPort(fields[2], ipv6)
		if err != nil {
			return false
		}
		uid, err := strconv.ParseUint(fields[7], 10, 32)
		if err != nil {
			return false
		}
		owner.consider(m, netip.AddrPortFrom(src, srcPort), netip.AddrPortFrom(dst, dstPort), uint32(uid))
	}
	return scanner.Err() == nil
}
