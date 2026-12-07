package sing_tun

import (
	"errors"
	"net"
	"net/netip"
	"testing"
	"time"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/protection"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/listener/sing"
	tun "github.com/metacubex/sing-tun"
	M "github.com/metacubex/sing/common/metadata"
	N "github.com/metacubex/sing/common/network"
)

type minclashUnavailableFinder struct{}

func (minclashUnavailableFinder) FindInterfaceName(netip.Addr) string {
	return dialer.MinClashUnavailableInterface
}

type minclashMockTunnel struct {
	C.Tunnel
	called   bool
	lastMeta *C.Metadata
	reject   bool
}

func (m *minclashMockTunnel) HandleTCPConn(net.Conn, *C.Metadata)        {}
func (m *minclashMockTunnel) HandleUDPPacket(C.UDPPacket, *C.Metadata)   {}
func (m *minclashMockTunnel) NatTable() C.NatTable                       { return nil }
func (m *minclashMockTunnel) MinClashRejectBlockedTUN(meta *C.Metadata) bool {
	m.called = true
	m.lastMeta = meta
	return m.reject
}

func TestMinClashProtectedSessionDropsExternalICMP(t *testing.T) {
	previous := protection.Runtime
	t.Cleanup(func() { protection.Runtime = previous })
	protection.Runtime = protection.Policy{Apps: []protection.App{{UID: 10123, Target: "Safe"}}}
	handler := &ListenerHandler{
		Inet4Address: []netip.Prefix{netip.MustParsePrefix("198.18.0.1/30")},
	}
	for _, target := range []string{"192.0.2.1", "2001:db8::1"} {
		action, err := handler.PrepareConnection(N.NetworkICMP, M.Socksaddr{}, M.SocksaddrFrom(netip.MustParseAddr(target), 0), nil, 0)
		if action != nil || !errors.Is(err, tun.ErrDrop) {
			t.Fatalf("protected ICMP to %s was not dropped: %v", target, err)
		}
	}
	action, err := handler.PrepareConnection(N.NetworkICMP, M.Socksaddr{}, M.SocksaddrFrom(netip.MustParseAddr("198.18.0.2"), 0), nil, 0)
	if action != nil || err != nil {
		t.Fatalf("TUN-local ICMP should stay local: %v", err)
	}
}

func TestMinClashUnavailableICMPResets(t *testing.T) {
	previousPolicy := protection.Runtime
	previousFinder := dialer.DefaultInterfaceFinder.Load()
	protection.Runtime = protection.Policy{}
	dialer.DefaultInterfaceFinder.Store(minclashUnavailableFinder{})
	t.Cleanup(func() {
		protection.Runtime = previousPolicy
		dialer.DefaultInterfaceFinder.Store(previousFinder)
	})

	handler := &ListenerHandler{
		Inet4Address: []netip.Prefix{netip.MustParsePrefix("198.18.0.1/30")},
		Inet6Address: []netip.Prefix{netip.MustParsePrefix("fdfe:dcba:9876::1/126")},
	}
	action, err := handler.PrepareConnection(
		N.NetworkICMP,
		M.SocksaddrFrom(netip.MustParseAddr("fdfe:dcba:9876::1"), 0),
		M.SocksaddrFrom(netip.MustParseAddr("2001:db8::1"), 0),
		nil,
		time.Second,
	)
	if action != nil || !errors.Is(err, tun.ErrReset) {
		t.Fatalf("unavailable IPv6 ICMP returned action=%v err=%v, want ErrReset", action, err)
	}
}

func TestMinClashListenerRejectBlockedTCP(t *testing.T) {
	mockTunnel := &minclashMockTunnel{reject: true}
	handler := &ListenerHandler{
		ListenerHandler: &sing.ListenerHandler{
			ListenerConfig: sing.ListenerConfig{
				Tunnel: mockTunnel,
				Type:   C.TUN,
			},
		},
		DnsAddrPorts: []netip.AddrPort{netip.MustParseAddrPort("0.0.0.0:53")},
	}
	src := netip.MustParseAddrPort("[fdfe:dcba:9876::1]:42000")
	if handler.MinClashRejectBlockedTCP(src, netip.MustParseAddrPort("[2001:db8::1]:53")) {
		t.Fatal("DNS port 53 must not be pre-rejected")
	}
	if mockTunnel.called {
		t.Fatal("DNS port 53 reached tunnel rejection check")
	}
	if !handler.MinClashRejectBlockedTCP(src, netip.MustParseAddrPort("[2001:db8::1]:443")) {
		t.Fatal("expected blocked TCP to delegate and reject")
	}
	if !mockTunnel.called || mockTunnel.lastMeta == nil || mockTunnel.lastMeta.Type != C.TUN || mockTunnel.lastMeta.NetWork != C.TCP {
		t.Fatalf("unexpected delegated metadata: %+v", mockTunnel.lastMeta)
	}
}
