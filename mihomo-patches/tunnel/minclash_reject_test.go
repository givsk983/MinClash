package tunnel

import (
	"context"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/protection"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/component/sniffer"
	"github.com/metacubex/mihomo/component/trie"
	C "github.com/metacubex/mihomo/constant"
	CS "github.com/metacubex/mihomo/constant/sniffer"
	R "github.com/metacubex/mihomo/rules"
)

type minclashRejectStubProxy struct {
	name string
	typ  C.AdapterType
	next C.Proxy
	pc   func(context.Context, *C.Metadata) (C.PacketConn, error)
}

func (p *minclashRejectStubProxy) Name() string                      { return p.name }
func (p *minclashRejectStubProxy) Type() C.AdapterType               { return p.typ }
func (p *minclashRejectStubProxy) Addr() string                      { return "" }
func (p *minclashRejectStubProxy) SupportUDP() bool                  { return true }
func (p *minclashRejectStubProxy) SupportUOT() bool                  { return false }
func (p *minclashRejectStubProxy) ProxyInfo() C.ProxyInfo            { return C.ProxyInfo{} }
func (p *minclashRejectStubProxy) MarshalJSON() ([]byte, error)      { return []byte(`{}`), nil }
func (p *minclashRejectStubProxy) DialContext(context.Context, *C.Metadata) (C.Conn, error) {
	return nil, nil
}
func (p *minclashRejectStubProxy) ListenPacketContext(ctx context.Context, m *C.Metadata) (C.PacketConn, error) {
	if p.pc != nil {
		return p.pc(ctx, m)
	}
	return nil, nil
}
func (p *minclashRejectStubProxy) IsL3Protocol(*C.Metadata) bool             { return false }
func (p *minclashRejectStubProxy) Unwrap(*C.Metadata, bool) C.Proxy          { return p.next }
func (p *minclashRejectStubProxy) Close() error                              { return nil }
func (p *minclashRejectStubProxy) Adapter() C.ProxyAdapter                   { return p }
func (p *minclashRejectStubProxy) AliveForTestUrl(string) bool               { return true }
func (p *minclashRejectStubProxy) DelayHistory() []C.DelayHistory            { return nil }
func (p *minclashRejectStubProxy) ExtraDelayHistories() map[string]C.ProxyState { return nil }
func (p *minclashRejectStubProxy) LastDelayForTestUrl(string) uint16         { return 0 }
func (p *minclashRejectStubProxy) URLTest(context.Context, string, utils.IntRanges[uint16]) (uint16, error) {
	return 0, nil
}

type minclashRejectTestUDPPacket struct {
	mu       sync.Mutex
	order    []string
	rejected atomic.Bool
	dropped  atomic.Bool
	done     chan struct{}
	once     sync.Once
}

func (p *minclashRejectTestUDPPacket) Data() []byte { return []byte("payload") }
func (p *minclashRejectTestUDPPacket) WriteBack([]byte, net.Addr) (int, error) { return 0, nil }
func (p *minclashRejectTestUDPPacket) LocalAddr() net.Addr {
	return &net.UDPAddr{IP: net.ParseIP("fdfe:dcba:9876::1"), Port: 49999}
}
func (p *minclashRejectTestUDPPacket) Drop() {
	p.mu.Lock()
	p.order = append(p.order, "drop")
	p.mu.Unlock()
	p.dropped.Store(true)
	p.once.Do(func() { close(p.done) })
}
func (p *minclashRejectTestUDPPacket) MinClashRejectPacket() error {
	p.mu.Lock()
	p.order = append(p.order, "reject")
	p.mu.Unlock()
	p.rejected.Store(true)
	return nil
}

type minclashRejectUnavailableFinder struct{}

func (minclashRejectUnavailableFinder) FindInterfaceName(netip.Addr) string {
	return dialer.MinClashUnavailableInterface
}

type minclashRejectStubPacketConn struct {
	written   chan struct{}
	writeOnce sync.Once
	closed    chan struct{}
	closeOnce sync.Once
	net.PacketConn
}

func newMinClashRejectStubPacketConn(pc net.PacketConn) *minclashRejectStubPacketConn {
	return &minclashRejectStubPacketConn{
		written:    make(chan struct{}),
		closed:     make(chan struct{}),
		PacketConn: pc,
	}
}

func (c *minclashRejectStubPacketConn) WriteTo(b []byte, _ net.Addr) (int, error) {
	c.writeOnce.Do(func() {
		if c.written != nil {
			close(c.written)
		}
	})
	return len(b), nil
}
func (c *minclashRejectStubPacketConn) WaitReadFrom() ([]byte, func(), net.Addr, error) {
	if c.closed != nil {
		<-c.closed
	}
	return nil, nil, nil, net.ErrClosed
}
func (c *minclashRejectStubPacketConn) Close() error {
	c.closeOnce.Do(func() {
		if c.closed != nil {
			close(c.closed)
		}
	})
	return nil
}
func (c *minclashRejectStubPacketConn) SetReadDeadline(time.Time) error    { return nil }
func (c *minclashRejectStubPacketConn) Chains() C.Chain                    { return nil }
func (c *minclashRejectStubPacketConn) ProviderChains() C.Chain            { return nil }
func (c *minclashRejectStubPacketConn) AppendToChains(C.ProxyAdapter)      {}
func (c *minclashRejectStubPacketConn) RemoteDestination() string          { return "" }
func (c *minclashRejectStubPacketConn) LocalAddr() net.Addr                { return &net.UDPAddr{} }
func (c *minclashRejectStubPacketConn) SetDeadline(time.Time) error        { return nil }
func (c *minclashRejectStubPacketConn) SetWriteDeadline(time.Time) error   { return nil }
func (c *minclashRejectStubPacketConn) ReadFrom([]byte) (int, net.Addr, error) { return 0, nil, net.ErrClosed }
func (c *minclashRejectStubPacketConn) ResolveUDP(context.Context, *C.Metadata) error { return nil }

type minclashFakeIPMapper struct {
	target netip.Addr
}

func (m minclashFakeIPMapper) FakeIPEnabled() bool                    { return true }
func (m minclashFakeIPMapper) MappingEnabled() bool                   { return true }
func (m minclashFakeIPMapper) IsFakeIP(ip netip.Addr) bool            { return ip == m.target }
func (m minclashFakeIPMapper) IsFakeBroadcastIP(netip.Addr) bool      { return false }
func (m minclashFakeIPMapper) IsExistFakeIP(ip netip.Addr) bool       { return ip == m.target }
func (m minclashFakeIPMapper) FindHostByIP(netip.Addr) (string, bool) { return "", false }
func (m minclashFakeIPMapper) FlushFakeIP() error                     { return nil }
func (m minclashFakeIPMapper) InsertHostByIP(netip.Addr, string)      {}
func (m minclashFakeIPMapper) StoreFakePoolState()                    {}

func TestMinClashRejectBlockedTUN(t *testing.T) {
	savedStatus := status.Load()
	savedMode := Mode()
	savedProxies := proxies
	savedRules := rules
	savedPolicy := protection.Runtime
	savedVerify := minclashVerifySocketUID
	savedSniffer := snifferDispatcher
	savedSniffEnable := sniffingEnable
	savedHosts := resolver.DefaultHosts
	savedIface := dialer.DefaultInterface.Load()
	savedMark := dialer.DefaultRoutingMark.Load()
	savedHostMapper := resolver.DefaultHostMapper
	t.Cleanup(func() {
		status.Store(savedStatus)
		SetMode(savedMode)
		proxies = savedProxies
		rules = savedRules
		protection.Runtime = savedPolicy
		minclashVerifySocketUID = savedVerify
		snifferDispatcher = savedSniffer
		sniffingEnable = savedSniffEnable
		resolver.DefaultHosts = savedHosts
		dialer.DefaultInterface.Store(savedIface)
		dialer.DefaultRoutingMark.Store(savedMark)
		resolver.DefaultHostMapper = savedHostMapper
	})

	OnRunning()
	protection.Runtime = protection.Policy{}
	snifferDispatcher = nil
	sniffingEnable = false
	dialer.DefaultInterface.Store("")
	dialer.DefaultRoutingMark.Store(0)
	hosts := trie.New[resolver.HostValue]()
	_ = hosts.Insert("mapped.example", resolver.HostValue{IsDomain: false})
	resolver.DefaultHosts = resolver.NewHosts(hosts)

	directProxy := &minclashRejectStubProxy{name: "DIRECT", typ: C.Direct}
	remoteProxy := &minclashRejectStubProxy{name: "Proxy", typ: C.Socks5}
	selectorDirect := &minclashRejectStubProxy{name: "Group", typ: C.Selector, next: directProxy}
	selectorRemote := &minclashRejectStubProxy{name: "Group", typ: C.Selector, next: remoteProxy}
	proxies = map[string]C.Proxy{
		"DIRECT": directProxy,
		"Proxy":  remoteProxy,
		"Group":  selectorDirect,
	}
	matchGroup, err := R.ParseRule("MATCH", "", "Group", nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	rules = []C.Rule{matchGroup}
	SetMode(Rule)

	globalV6 := func() *C.Metadata {
		return &C.Metadata{
			Type:    C.TUN,
			NetWork: C.TCP,
			DstIP:   netip.MustParseAddr("2001:db8::1"),
			DstPort: 443,
		}
	}

	if !Tunnel.MinClashRejectBlockedTUN(globalV6()) {
		t.Fatal("expected selector->DIRECT in Rule mode to pre-reject")
	}

	proxies["Group"] = selectorRemote
	if Tunnel.MinClashRejectBlockedTUN(globalV6()) {
		t.Fatal("proxied selector target must not pre-reject")
	}

	SetMode(Direct)
	if !Tunnel.MinClashRejectBlockedTUN(globalV6()) {
		t.Fatal("expected Direct mode to pre-reject")
	}
	SetMode(Rule)
	proxies["Group"] = selectorDirect

	// Hosts-mapped target must not pre-reject.
	hostsMeta := globalV6()
	hostsMeta.Host = "mapped.example"
	if Tunnel.MinClashRejectBlockedTUN(hostsMeta) {
		t.Fatal("hosts-mapped destination must not pre-reject")
	}

	// Non-global unicast must not pre-reject.
	linkLocal := globalV6()
	linkLocal.DstIP = netip.MustParseAddr("fe80::1")
	if Tunnel.MinClashRejectBlockedTUN(linkLocal) {
		t.Fatal("link-local destination must not pre-reject")
	}

	// Fake-IP destination must not pre-reject.
	resolver.DefaultHostMapper = minclashFakeIPMapper{target: netip.MustParseAddr("2001:db8::1")}
	if Tunnel.MinClashRejectBlockedTUN(globalV6()) {
		t.Fatal("Fake-IP destination must not pre-reject")
	}
	resolver.DefaultHostMapper = nil

	// Custom DefaultInterface must not pre-reject.
	dialer.DefaultInterface.Store("eth0")
	if Tunnel.MinClashRejectBlockedTUN(globalV6()) {
		t.Fatal("custom DefaultInterface must not pre-reject")
	}
	dialer.DefaultInterface.Store("")

	// Protection policy: protected apps go to proxy (false), unknown origin fails closed (true).
	protection.Runtime = protection.Policy{Apps: []protection.App{{Package: "app.safe", UID: 10123, Target: "Proxy"}}}
	minclashVerifySocketUID = func(*C.Metadata) uint32 { return 10123 }
	if Tunnel.MinClashRejectBlockedTUN(globalV6()) {
		t.Fatal("protected app must route to proxy instead of pre-rejecting")
	}
	minclashVerifySocketUID = func(*C.Metadata) uint32 { return 0 }
	if !Tunnel.MinClashRejectBlockedTUN(globalV6()) {
		t.Fatal("unknown origin under protection must fail closed")
	}
	protection.Runtime = protection.Policy{}

	// Sniffer check: only skip pre-reject in non-Direct mode when TCPSniff could inspect this flow.
	ports443, err := utils.NewUnsignedRanges[uint16]("443")
	if err != nil {
		t.Fatal(err)
	}
	globalV6Port := func(port uint16, dnsMode C.DNSMode) *C.Metadata {
		return &C.Metadata{
			Type:    C.TUN,
			NetWork: C.TCP,
			DstIP:   netip.MustParseAddr("2001:db8::1"),
			DstPort: port,
			DNSMode: dnsMode,
		}
	}

	// 1) ParsePureIp=false, ForceDnsMapping=true, TLS:443 (matches production config):
	// pure IPv6 :443 and :80 still pre-reject; DNSMapping :443 does not; DNSMapping :80 still pre-rejects.
	ruleSniffer, err := sniffer.NewDispatcher(&sniffer.Config{
		Enable:          true,
		ParsePureIp:     false,
		ForceDnsMapping: true,
		Sniffers: map[CS.Type]sniffer.SnifferConfig{
			CS.TLS: {OverrideDest: true, Ports: ports443},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	snifferDispatcher = ruleSniffer
	sniffingEnable = true
	SetMode(Rule)
	if !Tunnel.MinClashRejectBlockedTUN(globalV6Port(443, C.DNSNormal)) {
		t.Fatal("pure IPv6 :443 with ParsePureIp=false should still pre-reject")
	}
	if !Tunnel.MinClashRejectBlockedTUN(globalV6Port(80, C.DNSNormal)) {
		t.Fatal("pure IPv6 :80 with ParsePureIp=false should still pre-reject")
	}
	if Tunnel.MinClashRejectBlockedTUN(globalV6Port(443, C.DNSMapping)) {
		t.Fatal("DNSMapping :443 under ForceDnsMapping+TLS:443 must not pre-reject")
	}
	if !Tunnel.MinClashRejectBlockedTUN(globalV6Port(80, C.DNSMapping)) {
		t.Fatal("DNSMapping :80 outside sniffer port range should still pre-reject")
	}

	// 2) ParsePureIp=true, TLS:443: Rule mode skips pre-reject only on sniffed port (:443),
	// non-sniffed port (:80) still pre-rejects, and Direct mode keeps pre-reject for all ports.
	pureIPSniffer, err := sniffer.NewDispatcher(&sniffer.Config{
		Enable:      true,
		ParsePureIp: true,
		Sniffers: map[CS.Type]sniffer.SnifferConfig{
			CS.TLS: {OverrideDest: true, Ports: ports443},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	snifferDispatcher = pureIPSniffer
	SetMode(Rule)
	if Tunnel.MinClashRejectBlockedTUN(globalV6Port(443, C.DNSNormal)) {
		t.Fatal("pure IPv6 :443 under ParsePureIp=true in Rule mode must not pre-reject")
	}
	if !Tunnel.MinClashRejectBlockedTUN(globalV6Port(80, C.DNSNormal)) {
		t.Fatal("pure IPv6 :80 outside sniffer port range must still pre-reject")
	}
	SetMode(Direct)
	if !Tunnel.MinClashRejectBlockedTUN(globalV6Port(443, C.DNSNormal)) {
		t.Fatal("Direct mode must keep pre-reject even when sniffer would inspect :443")
	}
}

func TestMinClashHandleUDPConnRejectsUnavailableUplink(t *testing.T) {
	savedStatus := status.Load()
	savedMode := Mode()
	savedProxies := proxies
	savedPolicy := protection.Runtime
	savedFinder := dialer.DefaultInterfaceFinder.Load()
	t.Cleanup(func() {
		status.Store(savedStatus)
		SetMode(savedMode)
		proxies = savedProxies
		protection.Runtime = savedPolicy
		dialer.DefaultInterfaceFinder.Store(savedFinder)
	})

	OnRunning()
	protection.Runtime = protection.Policy{}
	SetMode(Direct)
	dialer.DefaultInterfaceFinder.Store(minclashRejectUnavailableFinder{})
	proxies = map[string]C.Proxy{
		"DIRECT": &minclashRejectStubProxy{
			name: "DIRECT",
			typ:  C.Direct,
			pc: func(ctx context.Context, m *C.Metadata) (C.PacketConn, error) {
				pc, err := dialer.MinClashListenDirectPacket(ctx, m.AddrPort())
				if err != nil {
					return nil, err
				}
				return newMinClashRejectStubPacketConn(pc), nil
			},
		},
	}

	rawPkt := &minclashRejectTestUDPPacket{done: make(chan struct{})}
	meta := &C.Metadata{
		Type:    C.TUN,
		NetWork: C.UDP,
		SrcIP:   netip.MustParseAddr("fdfe:dcba:9876::1"),
		SrcPort: 49999,
		DstIP:   netip.MustParseAddr("2001:db8::99"),
		DstPort: 443,
	}
	adapterPkt := C.NewPacketAdapter(rawPkt, meta)
	natTable.Delete(adapterPkt.Key())
	handleUDPConn(adapterPkt)

	select {
	case <-rawPkt.done:
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for failed UDP dial cleanup")
	}
	rawPkt.mu.Lock()
	order := append([]string(nil), rawPkt.order...)
	rawPkt.mu.Unlock()
	if !rawPkt.rejected.Load() || !rawPkt.dropped.Load() {
		t.Fatalf("expected both reject and drop, got order=%v", order)
	}
	if len(order) < 2 || order[0] != "reject" {
		t.Fatalf("expected reject before drop, got order=%v", order)
	}
}

func TestMinClashHandleUDPConnSkipsRejectOnSuccess(t *testing.T) {
	savedStatus := status.Load()
	savedMode := Mode()
	savedProxies := proxies
	savedPolicy := protection.Runtime
	savedFinder := dialer.DefaultInterfaceFinder.Load()
	t.Cleanup(func() {
		status.Store(savedStatus)
		SetMode(savedMode)
		proxies = savedProxies
		protection.Runtime = savedPolicy
		dialer.DefaultInterfaceFinder.Store(savedFinder)
	})

	OnRunning()
	protection.Runtime = protection.Policy{}
	SetMode(Direct)
	dialer.DefaultInterfaceFinder.Store(nil)

	stubConn := newMinClashRejectStubPacketConn(nil)
	t.Cleanup(func() { _ = stubConn.Close() })
	proxies = map[string]C.Proxy{
		"DIRECT": &minclashRejectStubProxy{
			name: "DIRECT",
			typ:  C.Direct,
			pc: func(context.Context, *C.Metadata) (C.PacketConn, error) {
				return stubConn, nil
			},
		},
	}

	rawPkt := &minclashRejectTestUDPPacket{done: make(chan struct{})}
	meta := &C.Metadata{
		Type:    C.TUN,
		NetWork: C.UDP,
		SrcIP:   netip.MustParseAddr("fdfe:dcba:9876::1"),
		SrcPort: 49998,
		DstIP:   netip.MustParseAddr("2001:db8::98"),
		DstPort: 443,
	}
	adapterPkt := C.NewPacketAdapter(rawPkt, meta)
	natTable.Delete(adapterPkt.Key())
	t.Cleanup(func() { natTable.Delete(adapterPkt.Key()) })
	handleUDPConn(adapterPkt)

	select {
	case <-stubConn.written:
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for successful UDP WriteTo")
	}
	select {
	case <-rawPkt.done:
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for UDP packet Drop after send")
	}
	if rawPkt.rejected.Load() {
		t.Fatal("successful UDP dial must not call MinClashRejectPacket")
	}
	if !rawPkt.dropped.Load() {
		t.Fatal("expected Drop to be called after successful UDP send")
	}
}
