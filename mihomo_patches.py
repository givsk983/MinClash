"""Small, exact hooks into the SHA-pinned upstream. Fail on unexpected source."""

def apply(source):
    def replace(path, old, new, count=1):
        file = source / path
        text = file.read_text(encoding="utf-8")
        if text.count(old) != count:
            raise RuntimeError(f"Unexpected upstream hook: {path}: {old[:70]!r}")
        file.write_text(text.replace(old, new), encoding="utf-8", newline="\n")

    replace("hub/route/server.go", 'r.Get("/memory", memory)',
            'r.Get("/memory", memory)\n\t\tr.Get("/minclash/statistics", minclashStatistics)')
    replace("tunnel/statistic/manager.go", "memory        uint64", "memory        atomic.Uint64")
    replace("tunnel/statistic/manager.go", "return m.memory", "return m.memory.Load()")
    replace("tunnel/statistic/manager.go", "Memory:        m.memory,", "Memory:        m.memory.Load(),")
    replace("tunnel/statistic/manager.go", "m.memory = stat.RSS", "m.memory.Store(stat.RSS)")
    replace("tunnel/statistic/manager.go", "connections   xsync.Map[string, Tracker]",
            "connections   xsync.Map[string, Tracker]\n\tappTraffic    appTrafficStore")
    replace("tunnel/statistic/manager.go", "func (m *Manager) ResetStatistic() {",
            "func (m *Manager) ResetStatistic() {\n\tm.resetAppTraffic()")
    tracker = "tunnel/statistic/tracker.go"
    replace(tracker, "manager *Manager\n\n\tpushToManager",
            "manager    *Manager\n\tappTraffic *appTrafficCounter\n\n\tpushToManager", count=2)
    replace(tracker, "\tmetadata.RemoteDst = conn.RemoteDestination()", '''\tmetadata.RemoteDst = conn.RemoteDestination()
\tappTraffic := manager.tunAppTraffic(metadata, pushToManager)
\tappTraffic.addUpload(uploadTotal)
\tappTraffic.addDownload(downloadTotal)''', count=2)
    replace(tracker, "\t\tpushToManager: pushToManager,",
            "\t\tpushToManager: pushToManager,\n\t\tappTraffic:    appTraffic,", count=2)
    for receiver, direction, count in [("tt", "Upload", 2), ("tt", "Download", 2),
                                       ("ut", "Upload", 1), ("ut", "Download", 2)]:
        total = f"{receiver}.{direction}Total.Add({direction.lower()})"
        app_total = f"{receiver}.appTraffic.add{direction}({direction.lower()})"
        replace(tracker, f"\n\t{total}", f"\n\t{app_total}\n\t{total}", count=count)
        if receiver == "tt":  # unwrap keeps the zero-copy paths counted too
            replace(tracker, f"\n\t\t{total}", f"\n\t\t{app_total}\n\t\t{total}")

    replace("main.go", '"github.com/metacubex/mihomo/component/age"',
            '"github.com/metacubex/mihomo/component/age"\n "github.com/metacubex/mihomo/component/protection"')
    replace("main.go", 'version                       bool', 'protectionCommand string\n version                       bool')
    replace("main.go", 'func init() {', 'func init() {\n flag.StringVar(&protectionCommand, "minclash-protection", "", "manage opt-in protection (root only)")')
    replace("main.go", 'func main() {', '''func main() {
 if protectionCommand != "" {
   if err := protection.Manage(protectionCommand); err != nil { fmt.Fprintln(os.Stderr, err); os.Exit(1) }; return
 }
 if err := protection.LoadRuntime(); err != nil { fmt.Fprintln(os.Stderr, "invalid protection policy:", err); os.Exit(1) }
''')
    replace("constant/metadata.go", 'type Metadata struct {', '''type Metadata struct {
\tMinClashProtected  bool   `json:"-"`
\tMinClashIdentified bool   `json:"-"`
\tMinClashTrafficUID uint32 `json:"-"`''')
    replace("component/process/process_linux.go",
            "func resolveSocketByNetlink(network string, ip netip.Addr, srcPort int) (uid uint32, inode uint32, err error) {",
            "func querySocketByNetlink(network string, ip netip.Addr, srcPort int) ([]netlink.Message, error) {")
    replace("component/process/process_linux.go", "return 0, 0, ErrInvalidNetwork\n\t}\n\n\tcopy(request.Src",
            "return nil, ErrInvalidNetwork\n\t}\n\n\tcopy(request.Src")
    replace("component/process/process_linux.go", '''conn, err := netlink.Dial(unix.NETLINK_INET_DIAG, nil)
	if err != nil {
		return 0, 0, err
	}''', '''conn, err := netlink.Dial(unix.NETLINK_INET_DIAG, nil)
	if err != nil {
		return nil, err
	}''')
    replace("component/process/process_linux.go", "messages, err := conn.Execute(message)",
            """return conn.Execute(message)
}

func resolveSocketByNetlink(network string, ip netip.Addr, srcPort int) (uid uint32, inode uint32, err error) {
	messages, err := querySocketByNetlink(network, ip, srcPort)""")
    replace("adapter/outbound/direct.go", '"fmt"', '"fmt"\n "errors"')
    for signature in ['func (d *Direct) DialContext(ctx context.Context, metadata *C.Metadata) (C.Conn, error) {',
                      'func (d *Direct) ListenPacketContext(ctx context.Context, metadata *C.Metadata) (C.PacketConn, error) {']:
        replace("adapter/outbound/direct.go", signature, signature + '\n if metadata.MinClashProtected { return nil, errors.New("MINCLASH_DIRECT_BLOCKED") }')
    replace("adapter/outbound/direct.go", 'dialer.WithResolver(resolver.DirectHostResolver))',
            'dialer.WithResolver(resolver.DirectHostResolver), dialer.WithMinClashUplinkHealth())')
    replace("adapter/outbound/direct.go", 'dialer.NewDialer(d.DialOptions()...).ListenPacket(ctx, "udp", "", metadata.AddrPort())',
            'dialer.MinClashListenDirectPacket(ctx, metadata.AddrPort(), d.DialOptions()...)')
    # This also rejects group indirections to rematch/pass/DNS before they can
    # replace metadata; Direct itself is checked again at the final socket boundary.
    for signature in ['func (p *Proxy) DialContext(ctx context.Context, metadata *C.Metadata) (C.Conn, error) {',
                      'func (p *Proxy) ListenPacketContext(ctx context.Context, metadata *C.Metadata) (C.PacketConn, error) {']:
        replace("adapter/adapter.go", signature, signature + '''
 if metadata.MinClashProtected {
   switch p.Type() { case C.Direct, C.Compatible, C.Pass, C.PassRule, C.Rematch, C.Dns:
     return nil, fmt.Errorf("MINCLASH_UNSAFE_OUTBOUND")
   }
 }
''')
    replace("tunnel/tunnel.go", 'func resolveMetadata(metadata *C.Metadata) (proxy C.Proxy, rule C.Rule, err error) {', '''func resolveMetadata(metadata *C.Metadata) (proxy C.Proxy, rule C.Rule, err error) {
 if protected, handled, protectErr := minclashResolve(metadata); handled { return protected, nil, protectErr }
''')
    replace("tunnel/tunnel.go", '\tpacketAdapter := C.NewPacketAdapter(packet, metadata)', '''	packetAdapter := minclashIsolatePacket(C.NewPacketAdapter(packet, metadata))
	if err := minclashIdentify(packetAdapter.Metadata()); err != nil {
		packet.Drop()
		return
	}''')
    replace("tunnel/tunnel.go", '\tkey := packet.Key()', '''	key := packet.Key()
	if metadata.MinClashIdentified {
		key = fmt.Sprintf("%s|uid:%d", key, metadata.Uid)
	}''')
    replace("tunnel/tunnel.go", '''	metadata := connCtx.Metadata()
	if !metadata.Valid() {''', '''	metadata := connCtx.Metadata()
	if err := minclashIdentify(metadata); err != nil {
		return
	}
	if !metadata.Valid() {''')
    replace("tunnel/tunnel.go", '''\tfixMetadata(metadata) // fix some metadata not set via metadata.SetRemoteAddr or metadata.SetRemoteAddress

\tpreHandleFailed := false''', '''\tminclashIdentifyTCPTraffic(metadata)
\tfixMetadata(metadata) // fix some metadata not set via metadata.SetRemoteAddr or metadata.SetRemoteAddress

\tpreHandleFailed := false''')
    replace("tunnel/tunnel.go", '''					} else {
						metadata.Process = filepath.Base(path)''', '''					} else if !metadata.MinClashIdentified || metadata.Uid == uid {
						metadata.Process = filepath.Base(path)''')
    replace("tunnel/tunnel.go", 'func logMetadata(metadata *C.Metadata, rule C.Rule, remoteConn C.Connection) {\n\tswitch {\n\tcase metadata.SpecialProxy != "":',
            'func logMetadata(metadata *C.Metadata, rule C.Rule, remoteConn C.Connection) {\n\tswitch {\n\tcase metadata.SpecialProxy != "" || metadata.MinClashProtected:')
    replace("tunnel/tunnel.go", 'func handleUDPConn(packet C.PacketAdapter) {', '''func handleUDPConn(packet C.PacketAdapter) {
 if minclashRejectWebRTCUDP(packet) {
   packet.Drop()
   return
 }''')
    replace("tunnel/tunnel.go", 'if !isHandle(connCtx.Metadata().Type) {',
            'if !isHandle(connCtx.Metadata().Type) || minclashRejectWebRTCTCP(connCtx.Metadata()) {')
    replace("listener/sing_tun/prepare.go", '"github.com/metacubex/mihomo/component/dialer"',
            '"github.com/metacubex/mihomo/component/dialer"\n\t"github.com/metacubex/mihomo/component/protection"')
    replace("listener/sing_tun/prepare.go", '\t\tlog.Infoln("[ICMP] %s %s --> %s using DIRECT", network, source, destination)', '''		// TUN ICMP has no verified socket owner and this path dials directly.
		if len(protection.Runtime.Apps) != 0 {
			return nil, tun.ErrDrop
		}
		log.Infoln("[ICMP] %s %s --> %s using DIRECT", network, source, destination)''')
    replace("config/config.go", 'func ParseRawConfig(rawCfg *RawConfig) (*Config, error) {', '''func ParseRawConfig(rawCfg *RawConfig) (*Config, error) {
 minclashDNS(rawCfg)
''')
    replace("config/config.go", '\tconfig.Proxies = proxies', '\tif err := minclashValidateProxies(proxies); err != nil { return nil, err }\n\tconfig.Proxies = proxies')
    replace("config/config.go", '\tconfig.DNS = dnsCfg', '\tminclashBindDNS(dnsCfg, proxies)\n\tconfig.DNS = dnsCfg')
    replace("dns/resolver.go", 'type NameServer struct {', 'type NameServer struct {\n\tMinClashDoHMode MinClashDoHMode')
    replace("dns/resolver.go", '\t\tns.ProxyName == ns2.ProxyName &&',
            '\t\tns.ProxyName == ns2.ProxyName &&\n\t\tns.MinClashDoHMode == ns2.MinClashDoHMode &&', count=2)
    replace("dns/util.go", 'newDoHClient(s.Addr, resolver, s.PreferH3, s.Params, s.ProxyAdapter, s.ProxyName)',
            'newDoHClient(s, resolver)')
    replace("dns/doh.go", '\t"context"\n', '\t"context"\n\t"crypto/x509"\n')
    replace("dns/doh.go", '\tskipCertVerify bool', '\tminclashDoHMode MinClashDoHMode\n\tskipCertVerify bool')
    replace("dns/doh.go", '''func newDoHClient(urlString string, r resolver.Resolver, preferH3 bool, params map[string]string, proxyAdapter C.ProxyAdapter, proxyName string) dnsClient {
\tu, _ := url.Parse(urlString)
\thttpVersions := DefaultHTTPVersions
\tif preferH3 {''', '''func newDoHClient(ns NameServer, r resolver.Resolver) dnsClient {
\tu, _ := url.Parse(ns.Addr)
\tparams := ns.Params
\thttpVersions := DefaultHTTPVersions
\tif ns.PreferH3 {''')
    replace("dns/doh.go", 'newDNSDialer(r, proxyAdapter, proxyName)', 'newDNSDialer(r, ns.ProxyAdapter, ns.ProxyName)')
    replace("dns/doh.go", '\t\thttpVersions: httpVersions,',
            '\t\thttpVersions: httpVersions,\n\t\tminclashDoHMode: ns.MinClashDoHMode,')
    replace("dns/doh.go", '\tif params["skip-cert-verify"] == "true" {\n\t\tdoh.skipCertVerify = true\n\t}\n\tdoh.nameCertVerify = params["name-cert-verify"]',
            '\tif ns.MinClashDoHMode == MinClashDoHOrdinary {\n\t\tdoh.skipCertVerify = params["skip-cert-verify"] == "true"\n\t\tdoh.nameCertVerify = params["name-cert-verify"]\n\t}')
    replace("dns/doh.go", '\tdoh.client = client', '''\tif doh.minclashDoHMode != MinClashDoHOrdinary {
\t\tclient.CheckRedirect = func(*http.Request, []*http.Request) error {
\t\t\treturn http.ErrUseLastResponse
\t\t}
\t}
\tdoh.client = client''')
    replace("dns/doh.go", '\t\t\treturn doh.dialer.DialContext(ctx, network, addr)', '''\t\t\tif doh.minclashDoHMode == MinClashDoHBootstrap {
\t\t\t\treturn minclashDialDNSBootstrap(ctx, network, addr)
\t\t\t}
\t\t\treturn doh.dialer.DialContext(ctx, network, addr)''')
    replace("dns/doh.go", '\t\tNameCertVerify: doh.nameCertVerify,',
            '\t\tNameCertVerify: doh.nameCertVerify,\n\t\tZeroTrust: doh.minclashDoHMode != MinClashDoHOrdinary,')
    replace("dns/doh.go", '\tvar nextProtos []string', '''\tif doh.minclashDoHMode != MinClashDoHOrdinary && tlsConfig.RootCAs == nil {
\t\t// Pinned source builds may lack the optional embedded CA bundle.
\t\t// Load system trust directly, separate from subscription additions.
\t\ttlsConfig.RootCAs, err = x509.SystemCertPool()
\t\tif err != nil {
\t\t\treturn nil, fmt.Errorf("load strict DNS system trust: %w", err)
\t\t}
\t}
\tvar nextProtos []string''')

    # One resolver is registered for network changes. Its transports can be shared
    # across the primary, direct, proxy-server, fallback and policy resolvers.
    replace("dns/resolver.go", '\tdefaultResolver       *Resolver',
            '\tdefaultResolver       *Resolver\n\tresetClients          []dnsClient\n\tnetwork               *minClashDNSNetwork\n\townNetwork            minClashDNSNetwork')
    replace("dns/resolver.go", '''func (r *Resolver) LookupIP(ctx context.Context, host string) (ips []netip.Addr, err error) {
	ch := make(chan []netip.Addr, 1)
	go func() {
		defer close(ch)
		ip, err := r.lookupIP(ctx, host, D.TypeAAAA)
		if err != nil {
			return
		}

		ch <- ip
	}()

	ips, err = r.lookupIP(ctx, host, D.TypeA)
	var waitIPv6 *time.Timer
	if r != nil && r.ipv6Timeout > 0 {
		waitIPv6 = time.NewTimer(r.ipv6Timeout)
	} else {
		waitIPv6 = time.NewTimer(100 * time.Millisecond)
	}
	defer waitIPv6.Stop()
	select {
	case ipv6s, open := <-ch:
		if !open && err != nil {
			return nil, resolver.ErrIPNotFound
		}
		ips = append(ips, ipv6s...)
	case <-waitIPv6.C:
		// wait ipv6 result
	}

	return ips, nil
}

''', '')
    replace("dns/resolver.go",
            'func (r *Resolver) exchangeWithoutCache(ctx context.Context, m *D.Msg) (msg *D.Msg, err error) {',
            'func (r *Resolver) exchangeInEpoch(ctx context.Context, m *D.Msg, network *minClashDNSNetwork, epoch *minClashDNSEpoch, key string) (msg *D.Msg, err error) {')
    replace("dns/resolver.go", 'context.WithTimeout(context.Background(), resolver.DefaultDNSTimeout) // reset timeout in singleflight',
            'context.WithTimeout(epoch.ctx, resolver.DefaultDNSTimeout)')
    replace("dns/resolver.go", 'putMsgToCache(r.cache, q, result)', 'network.cacheResult(epoch, r.cache, q, result)')
    replace("dns/resolver.go", 'r.group.DoChan(q.String(), fn)', 'r.group.DoChan(key, fn)', count=3)
    replace("dns/resolver.go", '!shared && ret.Opcode < retryMax',
            '!shared && ret.Opcode < retryMax && epoch.ctx.Err() == nil', count=2)
    replace("dns/resolver.go", '\tcase result = <-ch:\n\t\tbreak\n\tcase <-ctx.Done():',
            '\tcase result = <-ch:\n\t\tbreak\n\tcase <-epoch.ctx.Done():\n\t\treturn nil, epoch.ctx.Err()\n\tcase <-ctx.Done():')
    replace("dns/resolver.go", 'func (r *Resolver) ResetConnection() {',
            '''func (r *Resolver) ResetConnection() {
	if r != nil {
		r.minClashDNSNetwork().reset(r.resetMinClashTransports)
	}
}

func (r *Resolver) resetMinClashTransports() {''')
    replace("dns/resolver.go", 'dr.ResetConnection()', 'dr.resetMinClashTransports()')
    replace("dns/resolver.go", '''		for _, c := range r.main {
			c.ResetConnection()
		}
		for _, c := range r.fallback {
			c.ResetConnection()
		}''', '''		if r.resetClients != nil {
			for _, c := range r.resetClients {
				c.ResetConnection()
			}
		} else {
			for _, c := range r.main {
				c.ResetConnection()
			}
			for _, c := range r.fallback {
				c.ResetConnection()
			}
		}''')
    replace("dns/resolver.go", 'func (rs Resolvers) ResetConnection() {\n',
            '''func (rs Resolvers) ResetConnection() {
	if rs.Resolver != nil && rs.Resolver.resetClients != nil {
		rs.Resolver.ResetConnection()
		return
	}
''')
    replace("dns/resolver.go", '\tcacheTransform := func(nameserver []NameServer) (result []dnsClient) {',
            '\tresetClients := make([]dnsClient, 0)\n\tcacheTransform := func(nameserver []NameServer) (result []dnsClient) {')
    replace("dns/resolver.go", '\t\t\t\tdc = built[0]',
            '\t\t\t\tdc = built[0]\n\t\t\t\tresetClients = append(resetClients, dc)')
    replace("dns/resolver.go", 'func NewResolver(config Config) (rs Resolvers) {',
            'func NewResolver(config Config) (rs Resolvers) {\n\tnetwork := new(minClashDNSNetwork)')
    replace("dns/resolver.go", '\treturn\n}\n\nvar ParseNameServer',
            '''	r.resetClients = resetClients
	network.resetTransports = r.resetMinClashTransports
	for _, configured := range []*Resolver{r, rs.ProxyResolver, rs.DirectResolver, defaultResolver} {
		if configured != nil {
			configured.network = network
		}
	}
	return
}

var ParseNameServer''')
    replace("dns/dhcp.go", 'func (d *dhcpClient) ResetConnection() {\n\tfor _, client := range d.clients {',
            '''func (d *dhcpClient) ResetConnection() {
	d.lock.Lock()
	clients := d.clients
	d.lock.Unlock()
	for _, client := range clients {''')

    # Android hands off by changing IP policy rules even when both links stay up.
    tun = "vendor/github.com/metacubex/sing-tun/"
    replace(tun + "monitor_linux.go", 'func (m *networkUpdateMonitor) Start() error {', '''func (m *networkUpdateMonitor) Start() error {
	if runtime.GOOS == "android" {
		return m.startMinClashAndroidMonitor()
	}''')
    replace(tun + "monitor_shared.go", '\t"errors"', '\t"errors"\n\t"net/netip"\n\t"runtime"')
    replace(tun + "monitor_shared.go", '\tnoRoute               atomic.Bool',
            '\tnoRoute               atomic.Bool\n\tandroidUplink         string\n\tandroidTunTable       int\n\tandroidFamilies       atomic.Pointer[androidUplinkInterfaces]')
    replace(tun + "monitor_shared.go", 'type defaultInterfaceMonitor struct {', '''type androidUplinkInterfaces struct {
	ipv4, ipv6 *control.Interface
	ipv4Blocked, ipv6Blocked bool
	fallbackPrefixes []netip.Prefix
}

type defaultInterfaceMonitor struct {''')
    replace(tun + "monitor.go", '\tOverrideAndroidVPN    bool',
            '\tOverrideAndroidVPN    bool\n\tMinClashTunTable      int')
    replace(tun + "monitor_shared.go", '\t\toverrideAndroidVPN:    options.OverrideAndroidVPN,',
            '\t\toverrideAndroidVPN:    options.OverrideAndroidVPN,\n\t\tandroidTunTable:       options.MinClashTunTable,')
    replace("listener/sing_tun/server.go", 'OverrideAndroidVPN: overrideAndroidVPN})',
            'OverrideAndroidVPN: overrideAndroidVPN, MinClashTunTable: tableIndex})')
    replace("listener/sing_tun/server.go", '\t\tl.defaultInterfaceMonitor = defaultInterfaceMonitor\n',
            '''		l.defaultInterfaceMonitor = defaultInterfaceMonitor
		var uplinkHealth *dialer.MinClashUplinkHealth
		if runtime.GOOS == "android" && options.AutoRoute && options.AutoDetectInterface {
			uplinkHealth = new(dialer.MinClashUplinkHealth)
		}
''')
    replace("listener/sing_tun/server.go",
            '\t\tInterfaceMonitor:                      defaultInterfaceMonitor,',
            '\t\tInterfaceMonitor:                      defaultInterfaceMonitor,\n\t\tLogger:                                log.SingLogger,')
    replace("listener/sing_tun/server.go",
            'defaultInterfaceMonitor.RegisterCallback(func(defaultInterface *control.Interface, event int) {',
            '''defaultInterfaceMonitor.RegisterCallback(func(defaultInterface *control.Interface, event int) {
			if uplinkHealth != nil {
				uplinkHealth.Reset()
			}''')
    replace("listener/sing_tun/server.go", '\t\t\t\tdefaultInterfaceMonitor: defaultInterfaceMonitor,',
            '\t\t\t\tdefaultInterfaceMonitor: defaultInterfaceMonitor,\n\t\t\t\tuplinkHealth:            uplinkHealth,')
    replace("listener/sing_tun/server.go", '''type cDialerInterfaceFinder struct {
	tunName                 string
	defaultInterfaceMonitor tun.DefaultInterfaceMonitor
}''', '''type cDialerInterfaceFinder struct {
	tunName                 string
	defaultInterfaceMonitor tun.DefaultInterfaceMonitor
	uplinkHealth            *dialer.MinClashUplinkHealth
}

func (d *cDialerInterfaceFinder) MinClashUplinkHealth() *dialer.MinClashUplinkHealth {
	return d.uplinkHealth
}''')
    replace("listener/sing_tun/server.go", '\tif netInterface := d.defaultInterfaceMonitor.DefaultInterface(); netInterface != nil {', '''	if destination.IsValid() && !destination.IsUnspecified() {
		if monitor, ok := d.defaultInterfaceMonitor.(interface {
			DefaultInterfaceForDestination(netip.Addr) (*control.Interface, bool)
		}); ok {
			netInterface, blocked := monitor.DefaultInterfaceForDestination(destination.Unmap())
			if blocked {
				return dialer.MinClashUnavailableInterface
			}
			if netInterface != nil {
				return netInterface.Name
			}
		}
	}
	if netInterface := d.defaultInterfaceMonitor.DefaultInterface(); netInterface != nil {''')
    replace("component/dialer/dialer.go", '\t\tif rAddrPort.Addr().Unmap().IsLoopback() || listenAddressIsLoopback(address) {',
            '''		if opt.interfaceName == MinClashUnavailableInterface && rAddrPort.Addr().Unmap().IsGlobalUnicast() && !listenAddressIsLoopback(address) {
			return nil, "", errMinClashUplinkUnavailable
		}
		if rAddrPort.Addr().Unmap().IsLoopback() || listenAddressIsLoopback(address) {''')
    replace("component/dialer/options.go", '\tnetDialer     NetDialer',
            '\tnetDialer     NetDialer\n\tminClashUplinkHealth bool')
    replace("component/dialer/dialer.go",
            '''	if DefaultSocketHook != nil { // ignore interfaceName, routingMark and tfo when DefaultSocketHook not null (in CMFA)''',
            '''	var uplinkHealth *MinClashUplinkHealth
	var uplinkGeneration uint64
	if DefaultSocketHook != nil { // ignore interfaceName, routingMark and tfo when DefaultSocketHook not null (in CMFA)''')
    replace("component/dialer/dialer.go", '\t\t\t\topt.interfaceName = finder.FindInterfaceName(destination)',
            '''				uplinkHealth = minClashDirectUplinkHealth(finder, network, opt)
				if uplinkHealth != nil {
					uplinkGeneration = uplinkHealth.currentGeneration()
				}
				opt.interfaceName = finder.FindInterfaceName(destination)''')
    replace("component/dialer/dialer.go", '''		if opt.interfaceName != "" {
			bind := bindIfaceToDialer''', '''		if opt.interfaceName == MinClashUnavailableInterface && destination.Unmap().IsGlobalUnicast() {
			return nil, errMinClashUplinkUnavailable
		}
		if opt.interfaceName != "" {
			bind := bindIfaceToDialer''')
    replace("component/dialer/dialer.go", '\treturn dialer.DialContext(ctx, network, address)',
            '''	if uplinkHealth != nil {
		return uplinkHealth.dial(ctx, dialer, network, address, destination, opt.interfaceName, uplinkGeneration)
	}
	return dialer.DialContext(ctx, network, address)''')
    replace("component/dialer/bind_linux.go", '''	addControlToListenConfig(lc, bindControl(ifaceName))''',
            '''	bind := bindControl(ifaceName)
	if rAddrPort.Addr().Unmap().IsGlobalUnicast() {
		// A UDP socket is usually bound to a wildcard local address. Its peer
		// determines whether it needs the selected outbound interface.
		peer := rAddrPort.String()
		addControlToListenConfig(lc, func(ctx context.Context, network, _ string, conn syscall.RawConn) error {
			return bind(ctx, network, peer, conn)
		})
	} else {
		addControlToListenConfig(lc, bind)
	}''')
    replace("tunnel/tunnel.go", '"github.com/metacubex/mihomo/component/loopback"',
            '"github.com/metacubex/mihomo/component/dialer"\n\t"github.com/metacubex/mihomo/component/loopback"')
    replace("tunnel/tunnel.go", 'func shouldStopRetry(err error) bool {',
            '''func shouldStopRetry(err error) bool {
	if dialer.MinClashStopUplinkRetry(err) {
		return true
	}''')
    replace("tunnel/tunnel.go", '''	if err != nil {
		return
	}
	logMetadata(metadata, rule, remoteConn)''', '''	if err != nil {
		if metadata.Type == C.TUN && dialer.MinClashStopUplinkRetry(err) {
			if socket, ok := N.FindUpstream[interface{ SetLinger(int) error }](conn, nil); ok {
				_ = socket.SetLinger(0)
			}
		}
		return
	}
	logMetadata(metadata, rule, remoteConn)''')
    replace(tun + "monitor_shared.go", '\tm.element = m.networkMonitor.RegisterCallback(m.delayCheckUpdate)', '''	check := m.delayCheckUpdate
	if runtime.GOOS == "android" {
		check = m.postCheckUpdate
	}
	m.element = m.networkMonitor.RegisterCallback(check)''')
    replace(tun + "monitor_shared.go", '\t\t\tm.defaultInterface.Store(nil)\n\t\t\tm.emit(nil, 0)', '''			// Android may remove the old default rule before installing its replacement.
			if runtime.GOOS != "android" {
				m.defaultInterface.Store(nil)
				m.emit(nil, 0)
			}''')
    replace(tun + "monitor_android.go", 'func (m *defaultInterfaceMonitor) checkUpdate() error {',
            'func (m *defaultInterfaceMonitor) upstreamAndroidCheckUpdate() error {')
    replace(tun + "tun_linux.go", '\toptions           Options',
            '\toptions           Options\n\tminclashRouteAccess     sync.Mutex\n\tminclashClosed          bool\n\tminclashIPv6RoutesActive bool')
    replace(tun + "tun_linux.go", '\terr = t.setRoute(tunLink)', '\terr = t.minclashSetInitialRoutes(tunLink)')
    replace(tun + "tun_linux.go", '\t\tt.interfaceCallback = t.options.InterfaceMonitor.RegisterCallback(t.routeUpdate)',
            '\t\tt.interfaceCallback = t.options.InterfaceMonitor.RegisterCallback(t.routeUpdate)\n\t\tt.syncMinClashAndroidIPv6Routes()')
    replace(tun + "tun_linux.go", '\tif t.interfaceCallback != nil {\n\t\tt.options.InterfaceMonitor.UnregisterCallback(t.interfaceCallback)\n\t}',
            '\tif t.interfaceCallback != nil {\n\t\tt.options.InterfaceMonitor.UnregisterCallback(t.interfaceCallback)\n\t}\n\tt.minclashMarkClosed()')
    replace(tun + "tun_linux.go", 'func (t *NativeTun) routeUpdate(_ *control.Interface, flags int) {\n\tif flags&FlagAndroidVPNUpdate == 0 {',
            'func (t *NativeTun) routeUpdate(_ *control.Interface, flags int) {\n\tt.syncMinClashAndroidIPv6Routes()\n\tif flags&FlagAndroidVPNUpdate == 0 {')

    replace("component/dialer/dialer.go", '''		if interfaceName == "" {
			if finder := DefaultInterfaceFinder.Load(); finder != nil {
				interfaceName = finder.FindInterfaceName(destination)
			}
		}
		if interfaceName != "" {''', '''		if interfaceName == "" {
			if finder := DefaultInterfaceFinder.Load(); finder != nil {
				interfaceName = finder.FindInterfaceName(destination)
			}
		}
		if interfaceName == MinClashUnavailableInterface && destination.Unmap().IsGlobalUnicast() {
			return errMinClashUplinkUnavailable
		}
		if interfaceName != "" {''')
    replace("listener/sing_tun/prepare.go", '''		if err != nil {
			log.Warnln("[ICMP] failed to connect to %s", destination)
			return nil, err
		}''', '''		if err != nil {
			if dialer.MinClashStopUplinkRetry(err) {
				return nil, tun.ErrReset
			}
			log.Warnln("[ICMP] failed to connect to %s", destination)
			return nil, err
		}''')
    replace("constant/adapters.go", '''// Key is a SNAT key
func (s *packetAdapter) Key() string {
	return s.key
}''', '''// Key is a SNAT key
func (s *packetAdapter) Key() string {
	return s.key
}

func (s *packetAdapter) Upstream() any {
	return s.UDPPacket
}''')
    replace("listener/sing/sing.go", '''func (c *packet) Drop() {
	c.buff.Release()
}''', '''func (c *packet) Drop() {
	c.buff.Release()
	c.minclashReleaseReject()
}''')
    replace("tunnel/tunnel.go", '''		go func() {
			pc, proxy, err := dial()
			if err != nil {
				sender.Close()
				natTable.Delete(key)
				return
			}
			sender.Process(pc, proxy)
		}()''', '''		go func() {
			pc, proxy, err := dial()
			if err != nil {
				if metadata.Type == C.TUN && dialer.MinClashStopUplinkRetry(err) {
					minclashRejectUDPPacket(packet)
				}
				sender.Close()
				natTable.Delete(key)
				return
			}
			sender.Process(pc, proxy)
		}()''')
    replace("tunnel/connection.go", '\tN "github.com/metacubex/mihomo/common/net"',
            '\tN "github.com/metacubex/mihomo/common/net"\n\t"github.com/metacubex/mihomo/component/dialer"')
    replace("tunnel/connection.go", '\t_ = handleUDPToRemote(packet, pc, addr)', '''\tif err := handleUDPToRemote(packet, pc, addr); err != nil {
		if metadata := packet.Metadata(); metadata != nil && metadata.Type == C.TUN && dialer.MinClashStopUplinkRetry(err) {
			minclashRejectUDPPacket(packet)
		}
	}''')

    replace(tun + "stack_mipstack.go", '\thandler              Handler\n\tlogger               logger.Logger',
            '\thandler              Handler\n\tinterfaceMonitor     DefaultInterfaceMonitor\n\tlogger               logger.Logger')
    replace(tun + "stack_mipstack.go", '\t\thandler:              options.Handler,\n\t\tlogger:               options.Logger,',
            '\t\thandler:              options.Handler,\n\t\tinterfaceMonitor:     options.TunOptions.InterfaceMonitor,\n\t\tlogger:               options.Logger,')
    replace(tun + "stack_mipstack_tcp.go", 'func (s *Mipstack) forwardTCP(request *mips.TCPForwarderRequest) {\n\tflow := request.Flow()',
            '''func (s *Mipstack) forwardTCP(request *mips.TCPForwarderRequest) {
	flow := request.Flow()
	if minclashShouldRejectTCP(s.interfaceMonitor, s.handler, flow.Source, flow.Destination) {
		_ = request.Reject()
		return
	}''')
    replace(tun + "stack_mipstack_udp.go", '''import (
	"os"

	mips "github.com/metacubex/mipstack"
	"github.com/metacubex/sing/common/buf"
	E "github.com/metacubex/sing/common/exceptions"
	M "github.com/metacubex/sing/common/metadata"
	N "github.com/metacubex/sing/common/network"
)''', '''import (
	"sync"
	"sync/atomic"

	mips "github.com/metacubex/mipstack"
	"github.com/metacubex/sing/common/buf"
	M "github.com/metacubex/sing/common/metadata"
	N "github.com/metacubex/sing/common/network"
)''')
    replace(tun + "stack_mipstack_udp.go", '''	responder, err := request.DetachForReplies()
	if err != nil {
		buffer.Release()
		return
	}''', '''	detachable := minclashShouldDetachUDP(s.interfaceMonitor, s.handler, flow.Destination)
	var (
		responder *mips.UDPForwarderResponder
		err       error
	)
	if detachable {
		responder, err = request.Detach()
	} else {
		responder, err = request.DetachForReplies()
	}
	if err != nil {
		buffer.Release()
		return
	}''')
    replace(tun + "stack_mipstack_udp.go", '''		func(N.PacketConn) N.PacketWriter {
			return &mipsUDPWriter{responder: responder}
		},''', '''		func(N.PacketConn) N.PacketWriter {
			return &mipsUDPWriter{responder: responder, detachable: detachable}
		},''')
    replace(tun + "stack_mipstack_udp.go", '''type mipsUDPWriter struct {
	responder *mips.UDPForwarderResponder
}

func (w *mipsUDPWriter) WritePacket(buffer *buf.Buffer, destination M.Socksaddr) error {
	defer buffer.Release()
	if !destination.IsIP() {
		return E.Cause(os.ErrInvalid, "invalid destination")
	}
	_, err := w.responder.ReplyFrom(buffer.Bytes(), destination.AddrPort())
	return err
}''', '''type mipsUDPWriter struct {
	responder  *mips.UDPForwarderResponder
	detachable bool
	released   atomic.Bool
	mu         sync.RWMutex
	done       bool
}

func (w *mipsUDPWriter) WritePacket(buffer *buf.Buffer, destination M.Socksaddr) error {
	return w.writePacket(buffer, destination)
}''')

    replace(tun + "stack_system.go", '\t"net/netip"\n\t"syscall"', '\t"net/netip"\n\t"sync/atomic"\n\t"syscall"')
    replace(tun + "stack_system.go", '\thandler              Handler\n\tlogger               logger.Logger',
            '\thandler              Handler\n\tinterfaceMonitor     DefaultInterfaceMonitor\n\tlogger               logger.Logger')
    replace(tun + "stack_system.go", '\t\thandler:              options.Handler,\n\t\tlogger:               options.Logger,',
            '\t\thandler:              options.Handler,\n\t\tinterfaceMonitor:     options.TunOptions.InterfaceMonitor,\n\t\tlogger:               options.Logger,')
    replace(tun + "stack_system.go", '''	s.handler.NewPacket(s.ctx, source, data.ToOwned(), metadata, func(natConn N.PacketConn) N.PacketWriter {
		headerLen := ipHdr.HeaderLength() + header.UDPMinimumSize
		headerCopy := make([]byte, headerLen)
		copy(headerCopy, ipHdr[:headerLen])
		return &systemUDPPacketWriter4{
			s.tun,
			s.frontHeadroom + PacketOffset,
			headerCopy,
			source,
			s.txChecksumOffload,
		}
	})''', '''	var rejectSystem *System
	if minclashShouldDetachUDP(s.interfaceMonitor, s.handler, destination) {
		rejectSystem = s
	}
	s.handler.NewPacket(s.ctx, source, data.ToOwned(), metadata, func(natConn N.PacketConn) N.PacketWriter {
		headerLen := ipHdr.HeaderLength() + header.UDPMinimumSize
		headerCopy := make([]byte, headerLen)
		copy(headerCopy, ipHdr[:headerLen])
		return &systemUDPPacketWriter4{
			tun:               s.tun,
			frontHeadroom:     s.frontHeadroom + PacketOffset,
			header:            headerCopy,
			source:            source,
			txChecksumOffload: s.txChecksumOffload,
			system:            rejectSystem,
		}
	})''')
    replace(tun + "stack_system.go", '''	s.handler.NewPacket(s.ctx, source, data.ToOwned(), metadata, func(natConn N.PacketConn) N.PacketWriter {
		headerLen := len(ipHdr) - int(ipHdr.PayloadLength()) + header.UDPMinimumSize
		headerCopy := make([]byte, headerLen)
		copy(headerCopy, ipHdr[:headerLen])
		return &systemUDPPacketWriter6{
			s.tun,
			s.frontHeadroom + PacketOffset,
			headerCopy,
			source,
			s.txChecksumOffload,
		}
	})''', '''	var rejectSystem *System
	if minclashShouldDetachUDP(s.interfaceMonitor, s.handler, destination) {
		rejectSystem = s
	}
	s.handler.NewPacket(s.ctx, source, data.ToOwned(), metadata, func(natConn N.PacketConn) N.PacketWriter {
		headerLen := len(ipHdr) - int(ipHdr.PayloadLength()) + header.UDPMinimumSize
		headerCopy := make([]byte, headerLen)
		copy(headerCopy, ipHdr[:headerLen])
		return &systemUDPPacketWriter6{
			tun:               s.tun,
			frontHeadroom:     s.frontHeadroom + PacketOffset,
			header:            headerCopy,
			source:            source,
			txChecksumOffload: s.txChecksumOffload,
			system:            rejectSystem,
		}
	})''')
    replace(tun + "stack_system.go", '''type systemUDPPacketWriter4 struct {
	tun               Tun
	frontHeadroom     int
	header            []byte
	source            netip.AddrPort
	txChecksumOffload bool
}''', '''type systemUDPPacketWriter4 struct {
	tun               Tun
	frontHeadroom     int
	header            []byte
	source            netip.AddrPort
	txChecksumOffload bool
	system            *System
	rejected          atomic.Bool
}''')
    replace(tun + "stack_system.go", '''type systemUDPPacketWriter6 struct {
	tun               Tun
	frontHeadroom     int
	header            []byte
	source            netip.AddrPort
	txChecksumOffload bool
}''', '''type systemUDPPacketWriter6 struct {
	tun               Tun
	frontHeadroom     int
	header            []byte
	source            netip.AddrPort
	txChecksumOffload bool
	system            *System
	rejected          atomic.Bool
}''')

    replace(tun + "stack_gvisor.go", '\thandler              Handler\n\tlogger               logger.Logger',
            '\thandler              Handler\n\tinterfaceMonitor     DefaultInterfaceMonitor\n\tlogger               logger.Logger')
    replace(tun + "stack_gvisor.go", '\t\thandler:              options.Handler,\n\t\tlogger:               options.Logger,',
            '\t\thandler:              options.Handler,\n\t\tinterfaceMonitor:     options.TunOptions.InterfaceMonitor,\n\t\tlogger:               options.Logger,')
    replace(tun + "stack_gvisor.go", '''	ipStack.SetTransportProtocolHandler(tcp.ProtocolNumber, NewTCPForwarderWithLoopback(t.ctx, ipStack, t.handler, t.inet4LoopbackAddress, t.inet6LoopbackAddress, t.tun).HandlePacket)
	ipStack.SetTransportProtocolHandler(udp.ProtocolNumber, NewUDPForwarder(t.ctx, ipStack, t.handler).HandlePacket)''', '''	tcpForwarder := NewTCPForwarderWithLoopback(t.ctx, ipStack, t.handler, t.inet4LoopbackAddress, t.inet6LoopbackAddress, t.tun)
	tcpForwarder.interfaceMonitor = t.interfaceMonitor
	ipStack.SetTransportProtocolHandler(tcp.ProtocolNumber, tcpForwarder.HandlePacket)
	udpForwarder := NewUDPForwarder(t.ctx, ipStack, t.handler)
	udpForwarder.interfaceMonitor = t.interfaceMonitor
	ipStack.SetTransportProtocolHandler(udp.ProtocolNumber, udpForwarder.HandlePacket)''')
    replace(tun + "stack_mixed.go",
            '\tipStack.SetTransportProtocolHandler(udp.ProtocolNumber, NewUDPForwarder(m.ctx, ipStack, m.handler).HandlePacket)',
            '''\tudpForwarder := NewUDPForwarder(m.ctx, ipStack, m.handler)
	udpForwarder.interfaceMonitor = m.System.interfaceMonitor
	ipStack.SetTransportProtocolHandler(udp.ProtocolNumber, udpForwarder.HandlePacket)''')
    replace(tun + "stack_gvisor_tcp.go", '\thandler              Handler\n\tinet4LoopbackAddress',
            '\thandler              Handler\n\tinterfaceMonitor     DefaultInterfaceMonitor\n\tinet4LoopbackAddress')
    replace(tun + "stack_gvisor_tcp.go", 'func (f *TCPForwarder) Forward(r *tcp.ForwarderRequest) {',
            '''func (f *TCPForwarder) Forward(r *tcp.ForwarderRequest) {
	id := r.ID()
	if minclashShouldRejectTCP(f.interfaceMonitor, f.handler,
		netip.AddrPortFrom(AddrFromAddress(id.RemoteAddress), id.RemotePort),
		netip.AddrPortFrom(AddrFromAddress(id.LocalAddress), id.LocalPort)) {
		r.Complete(true)
		return
	}''')
    replace(tun + "stack_gvisor_udp.go", '\thandler Handler\n}', '\thandler          Handler\n\tinterfaceMonitor DefaultInterfaceMonitor\n}')
    replace(tun + "stack_gvisor_udp.go", '''	f.handler.NewPacket(
		f.ctx,
		upstreamMetadata.Source.AddrPort(),
		sBuffer,
		upstreamMetadata,
		func(natConn N.PacketConn) N.PacketWriter {
			return &UDPBackWriter{
				stack:         f.stack,
				source:        id.RemoteAddress,
				sourcePort:    id.RemotePort,
				sourceNetwork: proto,
			}
		},
	)''', '''	var rejectPacket *stack.PacketBuffer
	if minclashShouldDetachUDP(f.interfaceMonitor, f.handler, upstreamMetadata.Destination.AddrPort()) {
		rejectPacket = pkt.Clone()
	}
	f.handler.NewPacket(
		f.ctx,
		upstreamMetadata.Source.AddrPort(),
		sBuffer,
		upstreamMetadata,
		func(natConn N.PacketConn) N.PacketWriter {
			return &UDPBackWriter{
				stack:         f.stack,
				source:        id.RemoteAddress,
				sourcePort:    id.RemotePort,
				sourceNetwork: proto,
				rejectPacket:  rejectPacket,
			}
		},
	)''')
    replace(tun + "stack_gvisor_udp.go", '\tsourceNetwork tcpip.NetworkProtocolNumber\n}',
            '\tsourceNetwork tcpip.NetworkProtocolNumber\n\trejectPacket  *stack.PacketBuffer\n}')


