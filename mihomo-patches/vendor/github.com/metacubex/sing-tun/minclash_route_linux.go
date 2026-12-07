package tun

import (
	"errors"
	"net"
	"runtime"

	E "github.com/metacubex/sing/common/exceptions"
	"github.com/sagernet/netlink"
	"golang.org/x/sys/unix"
)

type minclashIPv6RouteOps struct {
	routes func() ([]netlink.Route, error)
	add    func(*netlink.Route) error
	del    func(*netlink.Route) error
	log    func(string)
}

func minclashApplyIPv6RouteState(want bool, active *bool, ops minclashIPv6RouteOps) error {
	if want == *active {
		return nil
	}
	routes, err := ops.routes()
	if err != nil {
		return err
	}
	if want {
		for i := range routes {
			if addErr := ops.add(&routes[i]); addErr != nil && !errors.Is(addErr, unix.EEXIST) {
				return E.Cause(addErr, "add IPv6 route ", i)
			}
		}
		*active = true
		if ops.log != nil {
			ops.log("MinClash restored IPv6 TUN routes")
		}
		return nil
	}
	for i := range routes {
		if delErr := ops.del(&routes[i]); delErr != nil && !errors.Is(delErr, unix.ESRCH) && !errors.Is(delErr, unix.ENOENT) {
			return E.Cause(delErr, "delete IPv6 route ", i)
		}
	}
	*active = false
	if ops.log != nil {
		ops.log("MinClash paused IPv6 TUN routes (no IPv6 uplink)")
	}
	return nil
}

func (t *NativeTun) minclashDynamicIPv6Routes() bool {
	return runtime.GOOS == "android" && t.options.AutoRoute && t.options.FileDescriptor == 0 &&
		len(t.options.Inet6Address) > 0 && t.options.InterfaceMonitor != nil
}

func (t *NativeTun) minclashWantIPv6Routes() bool {
	if !t.minclashDynamicIPv6Routes() {
		return true
	}
	if monitor, ok := t.options.InterfaceMonitor.(interface{ MinClashIPv6RouteEnabled() bool }); ok {
		return monitor.MinClashIPv6RouteEnabled()
	}
	return true
}

func (t *NativeTun) minclashRoutesByFamily(tunLink netlink.Link, includeIPv4, includeIPv6 bool) ([]netlink.Route, error) {
	routeRanges, err := t.options.BuildAutoRouteRanges(false)
	if err != nil {
		return nil, err
	}
	linkIndex := tunLink.Attrs().Index
	gateway4, gateway6 := t.options.Inet4GatewayAddr(), t.options.Inet6GatewayAddr()
	var routes []netlink.Route
	for _, prefix := range routeRanges {
		is6 := prefix.Addr().Is6()
		if (is6 && !includeIPv6) || (!is6 && !includeIPv4) {
			continue
		}
		var gateway net.IP
		if !is6 && !gateway4.IsUnspecified() {
			gateway = gateway4.AsSlice()
		} else if is6 && !gateway6.IsUnspecified() {
			gateway = gateway6.AsSlice()
		}
		routes = append(routes, netlink.Route{
			Dst:       prefixToIPNet(prefix),
			Gw:        gateway,
			LinkIndex: linkIndex,
			Table:     t.options.IPRoute2TableIndex,
		})
	}
	return routes, nil
}

func (t *NativeTun) minclashSetInitialRoutes(tunLink netlink.Link) error {
	t.minclashRouteAccess.Lock()
	defer t.minclashRouteAccess.Unlock()
	wantIPv6 := t.minclashWantIPv6Routes()
	routes, err := t.minclashRoutesByFamily(tunLink, true, wantIPv6)
	if err != nil {
		return err
	}
	for i := range routes {
		if err = netlink.RouteAdd(&routes[i]); err != nil {
			return E.Cause(err, "add route ", i)
		}
	}
	t.minclashIPv6RoutesActive = wantIPv6 && len(t.options.Inet6Address) > 0
	if !wantIPv6 && t.options.Logger != nil {
		t.options.Logger.Info("MinClash paused IPv6 TUN routes (no IPv6 uplink)")
	}
	return nil
}

func (t *NativeTun) minclashMarkClosed() {
	t.minclashRouteAccess.Lock()
	t.minclashClosed = true
	t.minclashRouteAccess.Unlock()
}

func (t *NativeTun) syncMinClashAndroidIPv6Routes() {
	if !t.minclashDynamicIPv6Routes() {
		return
	}
	t.minclashRouteAccess.Lock()
	defer t.minclashRouteAccess.Unlock()
	if t.minclashClosed {
		return
	}
	want := t.minclashWantIPv6Routes()
	if want == t.minclashIPv6RoutesActive {
		return
	}
	err := minclashApplyIPv6RouteState(want, &t.minclashIPv6RoutesActive, minclashIPv6RouteOps{
		routes: func() ([]netlink.Route, error) {
			tunLink, linkErr := netlink.LinkByName(t.options.Name)
			if linkErr != nil {
				return nil, linkErr
			}
			return t.minclashRoutesByFamily(tunLink, false, true)
		},
		add: netlink.RouteAdd,
		del: netlink.RouteDel,
		log: func(message string) {
			if t.options.Logger != nil {
				t.options.Logger.Info(message)
			}
		},
	})
	if err != nil && t.options.Logger != nil {
		t.options.Logger.Warn(E.Cause(err, "sync IPv6 TUN routes"))
	}
}
