package tun

import (
	"net"
	"testing"

	"github.com/sagernet/netlink"
	"golang.org/x/sys/unix"
)

func TestMinClashAndroidUplinkSameInterface(t *testing.T) {
	rules := []netlink.Rule{
		{Family: unix.AF_INET, Table: 1008, IifName: "lo", Mask: 0xffff},
		{Family: unix.AF_INET, Table: 1008, IifName: "lo", Mark: 0x64, Mask: 0x1ffff},
		{Family: unix.AF_INET, Table: 1010, IifName: "lo", Mark: 0x65, Mask: 0x1ffff},
	}
	routes := []netlink.Route{
		{Family: unix.AF_INET, Table: 1008, LinkIndex: 8, Gw: net.IPv4(10, 0, 0, 1), Type: unix.RTN_UNICAST},
		{Family: unix.AF_INET, Table: 1010, LinkIndex: 8, Gw: net.IPv4(10, 0, 0, 1), Type: unix.RTN_UNICAST},
	}
	tables := minclashAndroidDefaultTables(rules, routes, 20882, false)
	before := minclashAndroidUplink(rules, routes, tables)
	rules[2].Mark = 0x66
	if minclashAndroidUplink(rules, routes, tables) != before {
		t.Fatal("standby network changed the selected uplink")
	}
	rules[1].Mark = 0x67
	afterNetID := minclashAndroidUplink(rules, routes, tables)
	if afterNetID == before {
		t.Fatal("a new carrier can reuse the same interface and gateway")
	}
	routes[0].Gw = net.IPv4(10, 0, 0, 2)
	if minclashAndroidUplink(rules, routes, tables) == afterNetID {
		t.Fatal("gateway change on the same interface was ignored")
	}
	rules[0].Table = 1010
	changedTables := minclashAndroidDefaultTables(rules, routes, 20882, false)
	if minclashAndroidUplink(rules, routes, changedTables) == minclashAndroidUplink(rules, routes, tables) {
		t.Fatal("switching policy tables on the same interface was ignored")
	}
}

func TestMinClashAndroidPolicyTables(t *testing.T) {
	rules := []netlink.Rule{
		{Family: unix.AF_INET, Table: 20882, IifName: "lo", Mask: 0xffff},
		{Family: unix.AF_INET, Table: 1010, IifName: "lo", Mask: 0xffff, UIDRange: netlink.NewRuleUIDRange(10000, 10000)},
		{Family: unix.AF_INET6, Table: 1017, IifName: "lo", Mark: 0x40000, Mask: 0x4ffff},
		{Family: unix.AF_INET, Table: 1016, IifName: "lo", Mask: 0xffff},
	}
	routes := []netlink.Route{
		{Family: unix.AF_INET6, Table: 1017, LinkIndex: 7, Type: unix.RTN_UNICAST},
		{Family: unix.AF_INET, Table: 1010, LinkIndex: 9, Type: unix.RTN_UNICAST},
		{Family: unix.AF_INET, Table: 1016, LinkIndex: 8, Type: unix.RTN_UNICAST},
	}
	tables := minclashAndroidDefaultTables(rules, routes, 20882, false)
	if tables.ipv4 != 1016 || tables.ipv6 != 1017 {
		t.Fatalf("wrong system policy tables: %+v", tables)
	}
	selected := minclashAndroidSelectedRoutes(routes, tables)
	if ipv4, ipv6 := minclashAndroidFamilyLinks(selected, tables); len(selected) != 2 || ipv4 != 8 || ipv6 != 7 {
		t.Fatalf("selected IPv4 link %d and IPv6 link %d, want 8 and 7: %v", ipv4, ipv6, selected)
	}
	if ipv4, ipv6 := minclashAndroidFamilyLinks(minclashAndroidSelectedRoutes(routes[:2], tables), tables); ipv4 != 0 || ipv6 != 7 {
		t.Fatalf("IPv6-only default picked IPv4 link %d and IPv6 link %d", ipv4, ipv6)
	}
}

func TestMinClashAndroidPolicySearch(t *testing.T) {
	rules := []netlink.Rule{
		{Family: unix.AF_INET, Table: 1001, IifName: "lo", Mask: 0xffff, Priority: 30000},
		{Family: unix.AF_INET, Table: 1002, IifName: "lo", Mask: 0xffff, Priority: 30001},
	}
	live := netlink.Route{Family: unix.AF_INET, Table: 1002, LinkIndex: 8, Type: unix.RTN_UNICAST}
	tests := []struct {
		name    string
		routes  []netlink.Route
		table   int
		blocked bool
	}{
		{name: "empty", table: 1002},
		{name: "down", table: 1002, routes: []netlink.Route{
			{Family: unix.AF_INET, Table: 1001, LinkIndex: 7, Flags: unix.RTNH_F_LINKDOWN, Type: unix.RTN_UNICAST},
		}},
		{name: "throw", table: 1002, routes: []netlink.Route{
			{Family: unix.AF_INET, Table: 1001, Type: unix.RTN_THROW},
		}},
		{name: "terminal", table: 1001, blocked: true, routes: []netlink.Route{
			{Family: unix.AF_INET, Table: 1001, Type: unix.RTN_BLACKHOLE, Priority: 10},
			{Family: unix.AF_INET, Table: 1001, LinkIndex: 7, Type: unix.RTN_UNICAST, Priority: 20},
		}},
		{name: "lower metric live", table: 1001, routes: []netlink.Route{
			{Family: unix.AF_INET, Table: 1001, Type: unix.RTN_UNREACHABLE, Priority: 20},
			{Family: unix.AF_INET, Table: 1001, LinkIndex: 7, Type: unix.RTN_UNICAST, Priority: 10},
		}},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			tables := minclashAndroidDefaultTables(rules, append(test.routes, live), 20882, false)
			if tables.ipv4 != test.table || tables.ipv4Blocked != test.blocked {
				t.Fatalf("default table = %d, blocked = %v; want %d, %v", tables.ipv4, tables.ipv4Blocked, test.table, test.blocked)
			}
		})
	}
}

func TestMinClashAndroidDefaultLink(t *testing.T) {
	routes := []netlink.Route{
		{LinkIndex: 5, Type: unix.RTN_UNICAST, Dst: &net.IPNet{IP: net.IPv4(10, 0, 0, 0), Mask: net.CIDRMask(8, 32)}},
		{LinkIndex: 7, Type: unix.RTN_UNICAST, Flags: unix.RTNH_F_LINKDOWN},
		{LinkIndex: 9, Type: unix.RTN_UNICAST},
	}
	if link := minclashAndroidDefaultLink(routes, false); link != 9 {
		t.Fatalf("first live default link = %d, want 9", link)
	}
	if link := minclashAndroidDefaultLink(routes[:2], false); link != 0 {
		t.Fatalf("accepted link %d without a live default route", link)
	}
	if link := minclashAndroidDefaultLink(routes[:1], true); link != 5 {
		t.Fatalf("Android VPN split route link = %d, want 5", link)
	}
}

func TestMinClashAndroidPhysicalFallbacks(t *testing.T) {
	const tunTable = 20882
	ipv4 := netlink.Route{Family: unix.AF_INET, Table: 1010, LinkIndex: 8, Type: unix.RTN_UNICAST}
	ipv6 := netlink.Route{Family: unix.AF_INET6, Table: 1011, LinkIndex: 7, Type: unix.RTN_UNICAST}
	otherV6 := netlink.Route{Family: unix.AF_INET6, Table: 1010, LinkIndex: 8, Type: unix.RTN_UNICAST}
	tunV6 := netlink.Route{Family: unix.AF_INET6, Table: tunTable, LinkIndex: 9, Type: unix.RTN_UNICAST}
	downV6 := netlink.Route{Family: unix.AF_INET6, Table: 1012, LinkIndex: 11, Flags: unix.RTNH_F_LINKDOWN, Type: unix.RTN_UNICAST}
	dummyV6 := netlink.Route{Family: unix.AF_INET6, Table: 1013, LinkIndex: 12, Type: unix.RTN_UNICAST}
	usableLink := func(index int) bool { return index != dummyV6.LinkIndex }

	t.Run("missing IPv6 policy cannot borrow a unique standby default", func(t *testing.T) {
		rules := []netlink.Rule{
			{Family: unix.AF_INET, Table: ipv4.Table, IifName: "lo", Mask: androidNetIDMask},
			{Family: unix.AF_INET6, Table: ipv6.Table, IifName: "lo", Mark: 0x10088, Mask: androidExplicitNetID | androidNetIDMask},
		}
		routes := []netlink.Route{ipv4, ipv6, tunV6, downV6, dummyV6}
		tables := minclashAndroidDefaultTables(rules, routes, tunTable, false)
		if fallbacks := minclashAndroidPhysicalFallbacks(rules, routes, tables, tunTable, usableLink); len(fallbacks) != 0 {
			t.Fatalf("borrowed standby IPv6: %v", fallbacks)
		}
		sameLink := otherV6
		sameLink.Table = 1014
		routes = append(routes, sameLink)
		fallbacks := minclashAndroidPhysicalFallbacks(rules, routes, tables, tunTable, usableLink)
		if len(fallbacks) != 1 || fallbacks[0].LinkIndex != ipv4.LinkIndex {
			t.Fatalf("did not restore IPv6 on the selected interface: %v", fallbacks)
		}
	})

	t.Run("ambiguous family does not borrow another link", func(t *testing.T) {
		tables := minclashAndroidTables{}
		fallbacks := minclashAndroidPhysicalFallbacks(nil, []netlink.Route{ipv6, otherV6}, tables, tunTable, usableLink)
		if len(fallbacks) != 0 {
			t.Fatalf("guessed a default link from ambiguous routes: %v", fallbacks)
		}
	})

	t.Run("system-only default does not hide the public uplink", func(t *testing.T) {
		tables := minclashAndroidTables{}
		rules := []netlink.Rule{
			{Family: unix.AF_INET6, Table: otherV6.Table, IifName: "lo", Mask: 0xdffff, Mark: 0xd0065},
			{Family: unix.AF_INET6, Table: ipv6.Table, IifName: "lo", Mask: 0x1ffff, Mark: 0x10088},
		}
		routes := []netlink.Route{ipv6, otherV6}
		fallbacks := minclashAndroidPhysicalFallbacks(rules, routes, tables, tunTable, usableLink)
		if len(fallbacks) != 1 || fallbacks[0].LinkIndex != ipv6.LinkIndex {
			t.Fatalf("fallbacks = %v; want public IPv6 link %d", fallbacks, ipv6.LinkIndex)
		}
		if fallbacks := minclashAndroidPhysicalFallbacks(rules, []netlink.Route{otherV6}, tables, tunTable, usableLink); len(fallbacks) != 0 {
			t.Fatalf("used a system-only uplink: %v", fallbacks)
		}
	})

	t.Run("terminal policy cannot be bypassed", func(t *testing.T) {
		tables := minclashAndroidTables{ipv4: ipv4.Table, ipv6: 1000, ipv6Blocked: true}
		fallbacks := minclashAndroidPhysicalFallbacks(nil, []netlink.Route{ipv4, ipv6}, tables, tunTable, usableLink)
		if len(fallbacks) != 0 {
			t.Fatalf("replaced a terminal route: %v", fallbacks)
		}
	})

	t.Run("split physical defaults stay independent", func(t *testing.T) {
		fallbacks := minclashAndroidPhysicalFallbacks(nil, []netlink.Route{ipv4, ipv6}, minclashAndroidTables{}, tunTable, usableLink)
		if len(fallbacks) != 2 || fallbacks[0].Family != unix.AF_INET || fallbacks[0].LinkIndex != ipv4.LinkIndex ||
			fallbacks[1].Family != unix.AF_INET6 || fallbacks[1].LinkIndex != ipv6.LinkIndex {
			t.Fatalf("different default links for each family should be usable: %v", fallbacks)
		}
	})

	t.Run("ipv4-only default policy blocks standby cellular ipv6 fallback", func(t *testing.T) {
		rules := []netlink.Rule{
			{Family: unix.AF_INET, Table: otherV6.Table, IifName: "lo", Mask: androidNetIDMask},
			{Family: unix.AF_INET6, Table: otherV6.Table, IifName: "lo", Mask: androidNetIDMask},
			{Family: unix.AF_INET6, Table: ipv6.Table, IifName: "lo", Mark: 0x10088, Mask: androidExplicitNetID | androidNetIDMask},
		}
		// Wi-Fi table has only IPv4 default; cellular table has standby IPv6 default.
		tables := minclashAndroidDefaultTables(rules, []netlink.Route{ipv4, ipv6}, tunTable, false)
		if tables.ipv4 != ipv4.Table || tables.ipv6 != 0 || !tables.ipv6Policy {
			t.Fatalf("unexpected tables for IPv4-only Wi-Fi: %+v", tables)
		}
		if fallbacks := minclashAndroidPhysicalFallbacks(rules, []netlink.Route{ipv4, ipv6}, tables, tunTable, usableLink); len(fallbacks) != 0 {
			t.Fatalf("IPv4-only default network leaked IPv6 to standby link: %v", fallbacks)
		}
	})

	t.Run("tableless terminal rule blocks family", func(t *testing.T) {
		rules := []netlink.Rule{
			{Family: unix.AF_INET, Table: ipv4.Table, IifName: "lo", Mask: androidNetIDMask},
			{Family: unix.AF_INET6, Type: unix.FR_ACT_UNREACHABLE, IifName: "lo", Mask: androidNetIDMask},
		}
		tables := minclashAndroidDefaultTables(rules, []netlink.Route{ipv4, ipv6}, tunTable, false)
		if !tables.ipv6Blocked {
			t.Fatalf("tableless unreachable rule did not block IPv6: %+v", tables)
		}
		if fallbacks := minclashAndroidPhysicalFallbacks(rules, []netlink.Route{ipv4, ipv6}, tables, tunTable, usableLink); len(fallbacks) != 0 {
			t.Fatalf("tableless unreachable rule allowed fallback: %v", fallbacks)
		}
	})
}

func TestMinClashAndroidVPNFallbackCompatibility(t *testing.T) {
	rules := []netlink.Rule{
		{Family: unix.AF_INET, Table: 1000, IifName: "lo", Mask: androidProtectedVPN | androidExplicitNetID, UIDRange: netlink.NewRuleUIDRange(10000, 19999)},
		{Family: unix.AF_INET, Table: 1001, IifName: "lo", Mask: androidNetIDMask},
	}
	routes := []netlink.Route{{Family: unix.AF_INET, Table: 1001, LinkIndex: 8, Type: unix.RTN_UNICAST}}
	tables := minclashAndroidDefaultTables(rules, routes, 20882, true)
	if !tables.vpnRulesSeen || tables.vpnEnabled || tables.vpnTable != 0 || tables.ipv4 != 1001 {
		t.Fatalf("existing Android VPN policy changed: %+v", tables)
	}
	rules[0].Mask = androidProtectedVPN
	tables = minclashAndroidDefaultTables(rules, routes, 20882, true)
	if !tables.vpnRulesSeen || !tables.vpnEnabled || tables.vpnTable != 1000 {
		t.Fatalf("existing VPN override changed: %+v", tables)
	}
}
