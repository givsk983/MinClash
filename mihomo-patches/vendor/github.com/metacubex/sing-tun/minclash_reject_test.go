package tun

import (
	"context"
	"net"
	"net/netip"
	"os"
	"sync"
	"testing"
	"time"

	"github.com/metacubex/sing-tun/internal/gtcpip/checksum"
	"github.com/metacubex/sing-tun/internal/gtcpip/header"
	"github.com/metacubex/sing/common/buf"
	"github.com/metacubex/sing/common/control"
	"github.com/metacubex/sing/common/logger"
	M "github.com/metacubex/sing/common/metadata"
	N "github.com/metacubex/sing/common/network"
	"github.com/metacubex/sing/common/x/list"
)

type minclashMemoryTun struct {
	inbound   chan []byte
	outbound  chan []byte
	closed    chan struct{}
	closeOnce sync.Once
}

func newMinClashMemoryTun() *minclashMemoryTun {
	return &minclashMemoryTun{
		inbound:  make(chan []byte, 16),
		outbound: make(chan []byte, 16),
		closed:   make(chan struct{}),
	}
}

func (t *minclashMemoryTun) Read(p []byte) (int, error) {
	select {
	case <-t.closed:
		return 0, os.ErrClosed
	case pkt := <-t.inbound:
		return copy(p, pkt), nil
	}
}

func (t *minclashMemoryTun) Write(p []byte) (int, error) {
	copied := append([]byte(nil), p...)
	select {
	case <-t.closed:
		return 0, os.ErrClosed
	case t.outbound <- copied:
		return len(p), nil
	}
}

func (t *minclashMemoryTun) Close() error {
	t.closeOnce.Do(func() { close(t.closed) })
	return nil
}

func (t *minclashMemoryTun) inject(pkt []byte) {
	t.inbound <- pkt
}

func (t *minclashMemoryTun) readOutbound(timeout time.Duration) ([]byte, bool) {
	select {
	case pkt := <-t.outbound:
		return pkt, true
	case <-time.After(timeout):
		return nil, false
	}
}

type minclashBlockedMonitor struct {
	blocked map[netip.Addr]bool
}

func (m *minclashBlockedMonitor) Start() error                     { return nil }
func (m *minclashBlockedMonitor) Close() error                     { return nil }
func (m *minclashBlockedMonitor) DefaultInterface() *control.Interface { return nil }
func (m *minclashBlockedMonitor) OverrideAndroidVPN() bool         { return false }
func (m *minclashBlockedMonitor) AndroidVPNEnabled() bool          { return false }
func (m *minclashBlockedMonitor) RegisterCallback(DefaultInterfaceUpdateCallback) *list.Element[DefaultInterfaceUpdateCallback] {
	return nil
}
func (m *minclashBlockedMonitor) UnregisterCallback(*list.Element[DefaultInterfaceUpdateCallback]) {}
func (m *minclashBlockedMonitor) DefaultInterfaceForDestination(addr netip.Addr) (*control.Interface, bool) {
	if m.blocked[addr.Unmap()] {
		return nil, true
	}
	return &control.Interface{Name: "wlan0"}, false
}

type minclashRejectTestHandler struct {
	mu          sync.Mutex
	rejectTCP   bool
	hijackDNS   bool
	tcpConns    int
	udpWriters  chan N.PacketWriter
}

func (h *minclashRejectTestHandler) PrepareConnection(string, M.Socksaddr, M.Socksaddr, DirectRouteContext, time.Duration) (DirectRouteDestination, error) {
	return nil, nil
}
func (h *minclashRejectTestHandler) NewConnection(_ context.Context, conn net.Conn, _ M.Metadata) error {
	h.mu.Lock()
	h.tcpConns++
	h.mu.Unlock()
	return conn.Close()
}
func (h *minclashRejectTestHandler) NewPacket(_ context.Context, _ netip.AddrPort, buffer *buf.Buffer, _ M.Metadata, init func(N.PacketConn) N.PacketWriter) {
	buffer.Release()
	h.udpWriters <- init(nil)
}
func (h *minclashRejectTestHandler) NewError(context.Context, error) {}
func (h *minclashRejectTestHandler) ShouldHijackDns(dst netip.AddrPort) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.hijackDNS && dst.Port() == 53
}
func (h *minclashRejectTestHandler) MinClashRejectBlockedTCP(_, dst netip.AddrPort) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.hijackDNS && dst.Port() == 53 {
		return false
	}
	return h.rejectTCP
}

func buildTestIPv6UDP(src, dst netip.AddrPort, payload []byte) []byte {
	total := header.IPv6MinimumSize + header.UDPMinimumSize + len(payload)
	pkt := make([]byte, total)
	ip := header.IPv6(pkt)
	ip.Encode(&header.IPv6Fields{
		PayloadLength:     uint16(header.UDPMinimumSize + len(payload)),
		TransportProtocol: header.UDPProtocolNumber,
		HopLimit:          64,
		SrcAddr:           src.Addr(),
		DstAddr:           dst.Addr(),
	})
	udp := header.UDP(ip.Payload())
	copy(udp.Payload(), payload)
	udp.Encode(&header.UDPFields{
		SrcPort: src.Port(),
		DstPort: dst.Port(),
		Length:  uint16(header.UDPMinimumSize + len(payload)),
	})
	xsum := udp.CalculateChecksum(checksum.Combine(
		header.PseudoHeaderChecksum(header.UDPProtocolNumber, ip.SourceAddressSlice(), ip.DestinationAddressSlice(), uint16(header.UDPMinimumSize+len(payload))),
		checksum.Checksum(udp.Payload(), 0),
	))
	udp.SetChecksum(header.NormalizeUDPChecksum(^xsum))
	return pkt
}

func buildTestIPv6TCPSyn(src, dst netip.AddrPort, seq uint32) []byte {
	total := header.IPv6MinimumSize + header.TCPMinimumSize
	pkt := make([]byte, total)
	ip := header.IPv6(pkt)
	ip.Encode(&header.IPv6Fields{
		PayloadLength:     header.TCPMinimumSize,
		TransportProtocol: header.TCPProtocolNumber,
		HopLimit:          64,
		SrcAddr:           src.Addr(),
		DstAddr:           dst.Addr(),
	})
	tcp := header.TCP(ip.Payload())
	tcp.Encode(&header.TCPFields{
		SrcPort:    src.Port(),
		DstPort:    dst.Port(),
		SeqNum:     seq,
		DataOffset: header.TCPMinimumSize,
		Flags:      header.TCPFlagSyn,
		WindowSize: 65535,
	})
	tcp.SetChecksum(^tcp.CalculateChecksum(header.PseudoHeaderChecksum(
		header.TCPProtocolNumber, ip.SourceAddressSlice(), ip.DestinationAddressSlice(), header.TCPMinimumSize)))
	return pkt
}

func TestMinClashMipstackRejectAndRelease(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	memTun := newMinClashMemoryTun()
	blockedRejectUDP := netip.MustParseAddr("2001:db8::1")
	blockedProxyUDP := netip.MustParseAddr("2001:db8::2")
	blockedDirectTCP := netip.MustParseAddr("2001:db8::3")
	blockedProxyTCP := netip.MustParseAddr("2001:db8::4")
	blockedDNS := netip.MustParseAddr("2001:db8::53")

	monitor := &minclashBlockedMonitor{
		blocked: map[netip.Addr]bool{
			blockedRejectUDP: true,
			blockedProxyUDP:  true,
			blockedDirectTCP: true,
			blockedProxyTCP:  true,
			blockedDNS:       true,
		},
	}
	handler := &minclashRejectTestHandler{
		hijackDNS:  true,
		udpWriters: make(chan N.PacketWriter, 8),
	}

	stack, err := NewMipstack(StackOptions{
		Context: ctx,
		Tun:     memTun,
		TunOptions: Options{
			MTU:              1500,
			Inet4Address:     []netip.Prefix{netip.MustParsePrefix("198.18.0.1/30")},
			Inet6Address:     []netip.Prefix{netip.MustParsePrefix("fdfe:dcba:9876::1/126")},
			InterfaceMonitor: monitor,
		},
		UDPTimeout:  5 * time.Second,
		ICMPTimeout: 5 * time.Second,
		Handler:     handler,
		Logger:      logger.NOP(),
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := stack.Start(); err != nil {
		t.Fatal(err)
	}
	defer func() {
		cancel()
		_ = memTun.Close()
		_ = stack.Close()
	}()

	clientSrc := netip.MustParseAddr("fdfe:dcba:9876::1")

	// 1. Blocked IPv6 UDP rejects with ICMPv6 Port Unreachable.
	memTun.inject(buildTestIPv6UDP(netip.AddrPortFrom(clientSrc, 40000), netip.AddrPortFrom(blockedRejectUDP, 443), []byte("quic")))
	writer := <-handler.udpWriters
	rejecter, ok := writer.(interface{ MinClashRejectPacket() error })
	if !ok {
		t.Fatal("writer does not implement MinClashRejectPacket")
	}
	if err := rejecter.MinClashRejectPacket(); err != nil {
		t.Fatalf("MinClashRejectPacket failed: %v", err)
	}
	raw, got := memTun.readOutbound(2 * time.Second)
	if !got {
		t.Fatal("timed out waiting for ICMPv6 Port Unreachable")
	}
	ipOut := header.IPv6(raw)
	if ipOut.TransportProtocol() != header.ICMPv6ProtocolNumber {
		t.Fatalf("expected ICMPv6 reply, got protocol %d", ipOut.TransportProtocol())
	}
	icmpOut := header.ICMPv6(ipOut.Payload())
	if icmpOut.Type() != header.ICMPv6DstUnreachable || icmpOut.Code() != header.ICMPv6PortUnreachable {
		t.Fatalf("expected ICMPv6 type=1 code=4, got type=%d code=%d", icmpOut.Type(), icmpOut.Code())
	}

	// 2. Released UDP writer remains safe under concurrent Reply + Release (-race).
	memTun.inject(buildTestIPv6UDP(netip.AddrPortFrom(clientSrc, 40001), netip.AddrPortFrom(blockedProxyUDP, 443), []byte("proxy")))
	proxyWriter := <-handler.udpWriters
	releaser := proxyWriter.(interface{ MinClashReleaseReject() })
	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		releaser.MinClashReleaseReject()
	}()
	go func() {
		defer wg.Done()
		replyBuf := buf.NewSize(4)
		_, _ = replyBuf.Write([]byte("pong"))
		if err := proxyWriter.WritePacket(replyBuf, M.SocksaddrFrom(blockedProxyUDP, 443)); err != nil {
			t.Errorf("WritePacket failed: %v", err)
		}
	}()
	wg.Wait()
	raw, got = memTun.readOutbound(2 * time.Second)
	if !got {
		t.Fatal("timed out waiting for UDP reply after release")
	}
	if header.IPv6(raw).TransportProtocol() != header.UDPProtocolNumber {
		t.Fatalf("expected UDP reply after release, got protocol %d", header.IPv6(raw).TransportProtocol())
	}

	// 3. DNS port 53 never detaches for reject.
	if minclashShouldDetachUDP(monitor, handler, netip.AddrPortFrom(blockedDNS, 53)) {
		t.Fatal("DNS port 53 should not detach for rejection")
	}
	memTun.inject(buildTestIPv6UDP(netip.AddrPortFrom(clientSrc, 40002), netip.AddrPortFrom(blockedDNS, 53), []byte("dns")))
	dnsWriter := <-handler.udpWriters
	if err := dnsWriter.(interface{ MinClashRejectPacket() error }).MinClashRejectPacket(); err != nil {
		t.Fatalf("DNS reject no-op failed: %v", err)
	}
	if extra, ok := memTun.readOutbound(50 * time.Millisecond); ok {
		t.Fatalf("DNS packet unexpectedly emitted outbound %v", extra)
	}

	// 4. Pre-handshake TCP reject emits RST without calling NewConnection or SYN-ACK.
	handler.mu.Lock()
	handler.rejectTCP = true
	handler.mu.Unlock()
	memTun.inject(buildTestIPv6TCPSyn(netip.AddrPortFrom(clientSrc, 41000), netip.AddrPortFrom(blockedDirectTCP, 443), 100))
	raw, got = memTun.readOutbound(2 * time.Second)
	if !got {
		t.Fatal("timed out waiting for pre-handshake TCP RST")
	}
	ipRST := header.IPv6(raw)
	if ipRST.TransportProtocol() != header.TCPProtocolNumber {
		t.Fatalf("expected TCP RST, got protocol %d", ipRST.TransportProtocol())
	}
	tcpRST := header.TCP(ipRST.Payload())
	if tcpRST.Flags()&header.TCPFlagRst == 0 || tcpRST.Flags()&header.TCPFlagSyn != 0 {
		t.Fatalf("expected pure RST/RST-ACK, got flags 0x%x", tcpRST.Flags())
	}
	handler.mu.Lock()
	conns := handler.tcpConns
	handler.mu.Unlock()
	if conns != 0 {
		t.Fatalf("NewConnection was called %d times for pre-rejected SYN", conns)
	}

	// 5. Proxied TCP (MinClashRejectBlockedTCP=false) completes SYN-ACK normally.
	handler.mu.Lock()
	handler.rejectTCP = false
	handler.mu.Unlock()
	memTun.inject(buildTestIPv6TCPSyn(netip.AddrPortFrom(clientSrc, 41001), netip.AddrPortFrom(blockedProxyTCP, 443), 200))
	raw, got = memTun.readOutbound(2 * time.Second)
	if !got {
		t.Fatal("timed out waiting for proxied TCP SYN-ACK")
	}
	tcpSYNACK := header.TCP(header.IPv6(raw).Payload())
	if tcpSYNACK.Flags()&(header.TCPFlagSyn|header.TCPFlagAck) != (header.TCPFlagSyn | header.TCPFlagAck) {
		t.Fatalf("expected SYN-ACK for proxied connection, got flags 0x%x", tcpSYNACK.Flags())
	}
}
