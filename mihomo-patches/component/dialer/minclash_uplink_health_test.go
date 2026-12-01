package dialer

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"testing"
	"time"
)

func TestMinClashUplinkHealthRequiresIndependentEvidence(t *testing.T) {
	health := new(MinClashUplinkHealth)
	now := time.Now()
	generation := health.currentGeneration()
	observe := func(iface, ip string, connected bool) {
		health.observe(generation, iface, netip.MustParseAddr(ip), now.Add(-3*time.Second), now, connected)
	}
	observe("cellular", "1.1.1.1", true)
	observe("wifi", "2001:db8:1::1", false)
	observe("wifi", "2001:db8:1::2", false)
	observe("wifi", "2001:db8:2::1", false)
	if health.degraded(generation, "wifi", now) {
		t.Fatal("other-interface IPv4 and a repeated prefix do not prove IPv6 degradation")
	}
	observe("wifi", "1.1.1.1", true)
	if health.degraded(generation, "wifi", now) {
		t.Fatal("two distinct failing prefixes do not justify shortening IPv6")
	}
	observe("wifi", "2001:db8:3::1", false)
	if !health.degraded(generation, "wifi", now) || health.degraded(generation, "cellular", now) {
		t.Fatal("only the affected dual-stack interface should be degraded")
	}
	if health.degraded(generation, "wifi", now.Add(minClashUplinkEvidenceAge)) {
		t.Fatal("expired evidence should allow full-length IPv6 dials")
	}

	observe("wifi", "2001:db8:4::1", true)
	observe("wifi", "2001:db8:1::1", false)
	observe("wifi", "2001:db8:2::1", false)
	observe("wifi", "2001:db8:3::1", false)
	if health.degraded(generation, "wifi", now) {
		t.Fatal("successful IPv6 should recover immediately and discard older in-flight failures")
	}
	health.Reset()
	observe("wifi", "1.1.1.1", true)
	if health.degraded(health.currentGeneration(), "wifi", now) || len(health.paths) != 0 {
		t.Fatal("a route change on the same interface should discard evidence from old dials")
	}
}

func TestMinClashUplinkHealthShortensPublicIPv6AfterTimeouts(t *testing.T) {
	health := new(MinClashUplinkHealth)
	generation := health.currentGeneration()
	connect := func(ctx context.Context, dialer NetDialer, destination string) (net.Conn, error) {
		return health.dial(ctx, dialer, "tcp", net.JoinHostPort(destination, "443"),
			netip.MustParseAddr(destination), "wifi", generation)
	}
	success := NetDialerFunc(func(context.Context, string, string) (net.Conn, error) {
		client, server := net.Pipe()
		_ = server.Close()
		return client, nil
	})
	recordSuccess := func(destination string) {
		t.Helper()
		conn, err := connect(t.Context(), success, destination)
		if err != nil {
			t.Fatal(err)
		}
		_ = conn.Close()
	}
	recordSuccess("223.5.5.5")
	now := time.Now()
	recordTimeout := func(destination string) {
		health.observe(generation, "wifi", netip.MustParseAddr(destination), now.Add(-3*time.Second), now, false)
	}
	recordTimeout("2409:8c54:871::18")
	recordTimeout("2409:8c28:2880::10")

	ordinary := NetDialerFunc(func(ctx context.Context, _, _ string) (net.Conn, error) {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		if ctx != t.Context() {
			t.Error("ordinary dial should retain its caller context")
		}
		return nil, context.DeadlineExceeded
	})
	cancelled, cancel := context.WithCancel(t.Context())
	cancel()
	if _, err := connect(cancelled, ordinary, "2400:3200::1"); !errors.Is(err, context.Canceled) {
		t.Fatalf("expected caller cancellation, got %v", err)
	}
	_, _ = connect(t.Context(), ordinary, "2400:3200::1")
	if health.degraded(generation, "wifi", time.Now()) {
		t.Fatal("cancellation and timeouts without a real wait must not count as a failed route")
	}
	recordTimeout("2400:3200::1")

	blackhole := NetDialerFunc(func(ctx context.Context, _, _ string) (net.Conn, error) {
		deadline, ok := ctx.Deadline()
		if !ok || time.Until(deadline) > minClashDegradedTimeout {
			t.Fatal("degraded public IPv6 dial needs a bounded deadline")
		}
		<-ctx.Done()
		return nil, ctx.Err()
	})
	_, err := connect(t.Context(), blackhole, "2409:8c54:871::18")
	if !MinClashShouldResetIPv6(err) || !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("expected short timeout without retry, got %v", err)
	}
	if MinClashStopUplinkRetry(errors.Join(err, context.DeadlineExceeded)) {
		t.Fatal("an ordinary IPv4 failure in the same dial remains eligible for retry")
	}
	_, _ = connect(t.Context(), ordinary, "fd00::1")
	recordSuccess("2400:3200::1")
	_, _ = connect(t.Context(), ordinary, "2409:8c54:871::18")
}
