package tun

import (
	"errors"
	"net/netip"
	"testing"

	"github.com/sagernet/netlink"
	"golang.org/x/sys/unix"
)

func TestMinClashRoutesByFamilyAndSync(t *testing.T) {
	tunLink := &netlink.Dummy{LinkAttrs: netlink.LinkAttrs{Index: 42, Name: "minclash0"}}
	native := &NativeTun{
		options: Options{
			Name:               "minclash0",
			AutoRoute:          true,
			IPRoute2TableIndex: 20882,
			Inet4Address:       []netip.Prefix{netip.MustParsePrefix("198.18.0.1/30")},
			Inet6Address:       []netip.Prefix{netip.MustParsePrefix("fdfe:dcba:9876::1/126")},
		},
	}

	v4Routes, err := native.minclashRoutesByFamily(tunLink, true, false)
	if err != nil {
		t.Fatal(err)
	}
	if len(v4Routes) != 1 {
		t.Fatalf("expected 1 IPv4 route, got %v", v4Routes)
	}
	if ones, bits := v4Routes[0].Dst.Mask.Size(); ones != 0 || bits != 32 {
		t.Fatalf("unexpected IPv4 route mask %v", v4Routes[0].Dst)
	}

	v6Routes, err := native.minclashRoutesByFamily(tunLink, false, true)
	if err != nil {
		t.Fatal(err)
	}
	if len(v6Routes) != 1 {
		t.Fatalf("expected 1 IPv6 route, got %v", v6Routes)
	}
	if ones, bits := v6Routes[0].Dst.Mask.Size(); ones != 0 || bits != 128 {
		t.Fatalf("unexpected IPv6 route mask %v", v6Routes[0].Dst)
	}
	if v6Routes[0].Table != 20882 || v6Routes[0].LinkIndex != 42 {
		t.Fatalf("unexpected IPv6 route attributes: %+v", v6Routes[0])
	}

	both, err := native.minclashRoutesByFamily(tunLink, true, true)
	if err != nil || len(both) != 2 {
		t.Fatalf("expected 2 dual-stack routes, got %d (%v)", len(both), err)
	}

	active := true
	var added, deleted int
	var logs []string
	var failNext bool
	ops := minclashIPv6RouteOps{
		routes: func() ([]netlink.Route, error) {
			return []netlink.Route{
				{Table: 20882, LinkIndex: 42},
				{Table: 20882, LinkIndex: 42},
			}, nil
		},
		add: func(*netlink.Route) error {
			added++
			if failNext {
				return errors.New("netlink busy")
			}
			if added == 1 {
				return unix.EEXIST
			}
			return nil
		},
		del: func(*netlink.Route) error {
			deleted++
			if failNext {
				return errors.New("netlink busy")
			}
			if deleted == 1 {
				return unix.ESRCH
			}
			return unix.ENOENT
		},
		log: func(msg string) { logs = append(logs, msg) },
	}

	// Idempotent no-op when already in desired state.
	if err := minclashApplyIPv6RouteState(true, &active, ops); err != nil || added != 0 || deleted != 0 {
		t.Fatalf("unexpected work on matching state: err=%v added=%d deleted=%d", err, added, deleted)
	}

	// Failure leaves active unchanged for retry.
	failNext = true
	if err := minclashApplyIPv6RouteState(false, &active, ops); err == nil || !active {
		t.Fatalf("transient delete error mutated active state: err=%v active=%v", err, active)
	}
	failNext = false

	// Pause succeeds and tolerates ESRCH / ENOENT.
	if err := minclashApplyIPv6RouteState(false, &active, ops); err != nil || active {
		t.Fatalf("pause failed: err=%v active=%v", err, active)
	}
	if len(logs) != 1 || logs[0] != "MinClash paused IPv6 TUN routes (no IPv6 uplink)" {
		t.Fatalf("unexpected pause log: %v", logs)
	}

	// Restore tolerates EEXIST and restores active state.
	added = 0
	if err := minclashApplyIPv6RouteState(true, &active, ops); err != nil || !active || added != 2 {
		t.Fatalf("restore failed: err=%v active=%v added=%d", err, active, added)
	}
	if len(logs) != 2 || logs[1] != "MinClash restored IPv6 TUN routes" {
		t.Fatalf("unexpected restore log: %v", logs)
	}
}
