package tun

import (
	"net"
	"net/netip"
	"testing"

	"github.com/metacubex/sing/common/control"
	"github.com/metacubex/sing/common/logger"
	"github.com/sagernet/netlink"
	"golang.org/x/sys/unix"
)

func TestMinClashAndroidClearsLostUplink(t *testing.T) {
	old := control.Interface{Index: 7, Name: "wlan0"}
	current := control.Interface{Index: 8, Name: "rmnet0"}
	finder := control.NewDefaultInterfaceFinder()
	finder.UpdateInterfaces([]control.Interface{old, current})
	m := &defaultInterfaceMonitor{logger: logger.NOP(), interfaceFinder: finder, androidTunTable: 20882}
	var updates []*control.Interface
	m.RegisterCallback(func(uplink *control.Interface, _ int) { updates = append(updates, uplink) })
	oldRoute := netlink.Route{Family: unix.AF_INET, Table: 1007, LinkIndex: old.Index, Type: unix.RTN_UNICAST}
	newRoute := netlink.Route{Family: unix.AF_INET, Table: 1008, LinkIndex: current.Index, Type: unix.RTN_UNICAST}
	oldRule := netlink.Rule{Family: unix.AF_INET, Table: oldRoute.Table, IifName: "lo", Mask: androidNetIDMask}
	newRule := netlink.Rule{Family: unix.AF_INET, Table: newRoute.Table, IifName: "lo", Mask: androidNetIDMask}
	routes := []netlink.Route{oldRoute, newRoute}
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{oldRule}, routes); err != nil {
		t.Fatal(err)
	}
	if err := m.updateMinClashAndroidUplink(nil, routes); err != ErrNoRoute {
		t.Fatalf("ambiguous default during handoff: %v", err)
	}
	m.noRoute.Store(true)
	if err := m.updateMinClashAndroidUplink(nil, routes); err != ErrNoRoute {
		t.Fatalf("still-ambiguous default during handoff: %v", err)
	}
	if m.DefaultInterface() != nil || m.androidUplink != "" {
		t.Fatal("lost network retained its interface or identity")
	}
	for _, destination := range []string{"198.51.100.3", "2001:db8::3"} {
		if iface, blocked := m.DefaultInterfaceForDestination(netip.MustParseAddr(destination)); iface != nil || !blocked {
			t.Fatalf("lost network can still resolve an interface for %s", destination)
		}
	}
	lan := &net.IPNet{IP: net.ParseIP("fd00:7::"), Mask: net.CIDRMask(64, 128)}
	localRoute := netlink.Route{Family: unix.AF_INET6, Table: newRoute.Table, LinkIndex: current.Index, Type: unix.RTN_UNICAST, Dst: lan}
	routes = append(routes, localRoute)
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{newRule}, routes); err != nil {
		t.Fatal(err)
	}
	if iface, blocked := m.DefaultInterfaceForDestination(netip.MustParseAddr("198.51.100.3")); iface == nil || !iface.Equals(current) || blocked {
		t.Fatal("IPv4 did not recover on the new network")
	}
	if iface, blocked := m.DefaultInterfaceForDestination(netip.MustParseAddr("2001:db8::3")); iface != nil || !blocked {
		t.Fatal("IPv6 must not borrow the recovered IPv4 interface")
	}
	if iface, blocked := m.DefaultInterfaceForDestination(netip.MustParseAddr("fd00:7::3")); iface == nil || !iface.Equals(current) || blocked {
		t.Fatal("specifically routed IPv6 destination lost the recovered interface")
	}
	if len(updates) != 3 || updates[0] == nil || !updates[0].Equals(old) || updates[1] != nil ||
		updates[2] == nil || !updates[2].Equals(current) {
		t.Fatalf("unexpected network change notifications: %v", updates)
	}
	unreachable := netlink.Route{Family: unix.AF_INET6, Table: 1010, Type: unix.RTN_UNREACHABLE}
	denyRule := netlink.Rule{Family: unix.AF_INET6, Table: unreachable.Table, IifName: "lo", Mask: androidNetIDMask}
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{newRule, denyRule}, append(routes, unreachable)); err != nil {
		t.Fatal(err)
	}
	if iface, blocked := m.DefaultInterfaceForDestination(netip.MustParseAddr("fd00:7::3")); iface != nil || !blocked {
		t.Fatal("specifically routed fallback ignored a terminal default policy")
	}

	vpnRule := netlink.Rule{Family: unix.AF_INET, Table: 1000, IifName: "lo", Mask: androidProtectedVPN | androidExplicitNetID, UIDRange: netlink.NewRuleUIDRange(10000, 19999)}
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{vpnRule, newRule}, []netlink.Route{newRoute}); err != nil {
		t.Fatal(err)
	}
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{vpnRule}, nil); err != ErrNoRoute {
		t.Fatalf("expected ErrNoRoute on total drop: %v", err)
	}
	if m.DefaultInterface() != nil || m.androidUplink != "" {
		t.Fatal("stale uplink survived total route drop when VPN rules were present")
	}
}

func TestMinClashAndroidIPv6RouteEnabled(t *testing.T) {
	wifi := control.Interface{Index: 7, Name: "wlan0"}
	cellular := control.Interface{Index: 8, Name: "rmnet_data3"}
	finder := control.NewDefaultInterfaceFinder()
	finder.UpdateInterfaces([]control.Interface{wifi, cellular})
	m := &defaultInterfaceMonitor{logger: logger.NOP(), interfaceFinder: finder, androidTunTable: 20882, overrideAndroidVPN: true}
	var updates int
	m.RegisterCallback(func(*control.Interface, int) { updates++ })

	if !m.MinClashIPv6RouteEnabled() {
		t.Fatal("expected IPv6 TUN routes enabled before initial probe")
	}

	wifi4 := netlink.Route{Family: unix.AF_INET, Table: 1016, LinkIndex: wifi.Index, Type: unix.RTN_UNICAST}
	wifi6 := netlink.Route{Family: unix.AF_INET6, Table: 1016, LinkIndex: wifi.Index, Type: unix.RTN_UNICAST}
	cell6 := netlink.Route{Family: unix.AF_INET6, Table: 1020, LinkIndex: cellular.Index, Type: unix.RTN_UNICAST}
	rule4 := netlink.Rule{Family: unix.AF_INET, Table: 1016, IifName: "lo", Mask: androidNetIDMask}
	rule6 := netlink.Rule{Family: unix.AF_INET6, Table: 1016, IifName: "lo", Mask: androidNetIDMask}
	cellExplicit6 := netlink.Rule{Family: unix.AF_INET6, Table: 1020, IifName: "lo", Mark: 0x10088, Mask: androidExplicitNetID | androidNetIDMask}

	if err := m.updateMinClashAndroidUplink([]netlink.Rule{rule4, rule6, cellExplicit6}, []netlink.Route{wifi4, wifi6, cell6}); err != nil {
		t.Fatal(err)
	}
	if !m.MinClashIPv6RouteEnabled() {
		t.Fatal("dual-stack default network disabled IPv6 TUN routes")
	}
	prevUpdates := updates

	// IPv4-only Wi-Fi with standby cellular IPv6 must disable IPv6 TUN routes and notify listeners.
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{rule4, rule6, cellExplicit6}, []netlink.Route{wifi4, cell6}); err != nil {
		t.Fatal(err)
	}
	if m.MinClashIPv6RouteEnabled() {
		t.Fatal("IPv4-only Wi-Fi kept IPv6 TUN routes enabled")
	}
	if updates <= prevUpdates {
		t.Fatal("IPv6 route disable transition did not emit update")
	}
	// Removing the IPv6 policy must not promote the standby cellular link.
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{rule4, cellExplicit6}, []netlink.Route{wifi4, cell6}); err != nil {
		t.Fatal(err)
	}
	if iface, blocked := m.DefaultInterfaceForDestination(netip.MustParseAddr("2001:db8::3")); iface != nil || !blocked || m.MinClashIPv6RouteEnabled() {
		t.Fatal("missing IPv6 policy enabled standby cellular IPv6")
	}
	cell4 := netlink.Route{Family: unix.AF_INET, Table: cell6.Table, LinkIndex: cellular.Index, Type: unix.RTN_UNICAST}
	cellRule4 := netlink.Rule{Family: unix.AF_INET, Table: cell4.Table, IifName: "lo", Mask: androidNetIDMask}
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{cellRule4, cellExplicit6}, []netlink.Route{wifi4, cell4, cell6}); err != nil {
		t.Fatal(err)
	}
	if iface, blocked := m.DefaultInterfaceForDestination(netip.MustParseAddr("2001:db8::3")); iface == nil || !iface.Equals(cellular) || blocked || !m.MinClashIPv6RouteEnabled() {
		t.Fatal("cellular handoff did not immediately restore IPv6")
	}
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{rule4, cellExplicit6}, []netlink.Route{wifi4, cell4, cell6}); err != nil {
		t.Fatal(err)
	}
	if m.MinClashIPv6RouteEnabled() {
		t.Fatal("return to Wi-Fi retained cellular IPv6")
	}
	prevUpdates = updates

	// Even if uplink string/interface match, an IPv6 availability flip must emit.
	m.publishMinClashAndroidUplink(&wifi, androidUplinkInterfaces{ipv4: &wifi, ipv6: &wifi, ipv6Blocked: false}, false, m.androidUplink)
	if !m.MinClashIPv6RouteEnabled() || updates <= prevUpdates {
		t.Fatal("IPv6 route re-enable transition did not emit update")
	}
	prevUpdates = updates

	// Restoring dual-stack via updateMinClashAndroidUplink keeps IPv6 enabled.
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{rule4, rule6, cellExplicit6}, []netlink.Route{wifi4, wifi6, cell6}); err != nil {
		t.Fatal(err)
	}
	if !m.MinClashIPv6RouteEnabled() {
		t.Fatal("restored dual-stack network did not re-enable IPv6 TUN routes")
	}

	// Offline must report disabled without panicking.
	if err := m.updateMinClashAndroidUplink(nil, nil); err != ErrNoRoute {
		t.Fatalf("expected ErrNoRoute when offline, got %v", err)
	}
	if m.MinClashIPv6RouteEnabled() {
		t.Fatal("offline state left IPv6 TUN routes enabled")
	}

	// Overriding an active Android VPN keeps IPv6 enabled.
	vpnRule := netlink.Rule{Family: unix.AF_INET, Table: 1000, IifName: "lo", Mask: androidProtectedVPN, UIDRange: netlink.NewRuleUIDRange(10000, 19999)}
	vpnRoute := netlink.Route{Family: unix.AF_INET, Table: 1000, LinkIndex: wifi.Index, Type: unix.RTN_UNICAST}
	if err := m.updateMinClashAndroidUplink([]netlink.Rule{vpnRule}, []netlink.Route{vpnRoute}); err != nil {
		t.Fatal(err)
	}
	if !m.MinClashIPv6RouteEnabled() {
		t.Fatal("overrideAndroidVPN should keep IPv6 routes enabled")
	}
}
