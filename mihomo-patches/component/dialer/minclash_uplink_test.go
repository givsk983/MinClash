package dialer

import (
	"context"
	"errors"
	"fmt"
	"net/netip"
	"testing"

	"github.com/metacubex/mihomo/component/resolver"
)

type minClashUnavailableFinder struct{}

func (minClashUnavailableFinder) FindInterfaceName(netip.Addr) string {
	return MinClashUnavailableInterface
}

func TestMinClashUnavailableUplinkReturnsBeforeDial(t *testing.T) {
	previous := DefaultInterfaceFinder.Load()
	previousIPv6 := resolver.DisableIPv6
	DefaultInterfaceFinder.Store(minClashUnavailableFinder{})
	resolver.DisableIPv6 = false
	t.Cleanup(func() {
		DefaultInterfaceFinder.Store(previous)
		resolver.DisableIPv6 = previousIPv6
	})

	destination := netip.MustParseAddrPort("[2001:db8::1]:443")
	_, tcpErr := DialContext(context.Background(), "tcp", destination.String())
	_, udpErr := ListenPacket(context.Background(), "udp6", "[::]:0", destination)
	if !MinClashIsUplinkUnavailable(tcpErr) || !MinClashIsUplinkUnavailable(udpErr) {
		t.Fatalf("expected uplink errors from both socket paths, got TCP %v, UDP %v", tcpErr, udpErr)
	}
	if !MinClashIsUplinkUnavailable(fmt.Errorf("dial: %w", errors.Join(tcpErr, udpErr))) {
		t.Fatal("wrapped uplink-only failures should stop the current connection attempt")
	}
	if MinClashIsUplinkUnavailable(errors.Join(tcpErr, context.DeadlineExceeded)) {
		t.Fatal("a mixed result must keep the available address eligible for retry")
	}
}
