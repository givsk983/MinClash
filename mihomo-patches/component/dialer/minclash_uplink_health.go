package dialer

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"time"
)

const (
	minClashUplinkEvidenceAge     = 30 * time.Second
	minClashUplinkEvidenceMinDial = 2 * time.Second
	minClashDegradedTimeout       = 1200 * time.Millisecond
)

var (
	minClashPublicIPv6 = netip.MustParsePrefix("2000::/3")
	minClashCarrierNAT = netip.MustParsePrefix("100.64.0.0/10")
)

func minClashPublicIP(ip netip.Addr) bool {
	return minClashPublicIPv6.Contains(ip) || (ip.Is4() && ip.IsGlobalUnicast() &&
		!ip.IsPrivate() && !minClashCarrierNAT.Contains(ip))
}

type minClashIPv6DialTimeout struct{ error }

func (e minClashIPv6DialTimeout) Error() string {
	return "MinClash: IPv6 uplink did not respond: " + e.error.Error()
}

func (e minClashIPv6DialTimeout) Unwrap() error { return e.error }

// MinClashShouldResetIPv6 lets the TUN report an explicit connection failure
// when the degraded path timed out and no attempted address remains retryable.
func MinClashShouldResetIPv6(err error) bool {
	var timeout minClashIPv6DialTimeout
	return errors.As(err, &timeout) && MinClashStopUplinkRetry(err)
}

// MinClashUplinkHealth belongs to one Android TUN interface monitor.
type MinClashUplinkHealth struct {
	mu         sync.Mutex
	generation atomic.Uint64
	paths      map[string]*minClashUplinkPath
}

type minClashUplinkPath struct {
	ipv4Success  time.Time
	ipv6Success  time.Time
	ipv6Timeouts [3]minClashIPv6Timeout
	probing      bool
}

type minClashIPv6Timeout struct {
	prefix netip.Prefix
	at     time.Time
}

// Reset starts fresh on a route change, including changes on the same interface.
func (h *MinClashUplinkHealth) Reset() {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.generation.Add(1)
	h.paths = nil
}

func (h *MinClashUplinkHealth) currentGeneration() uint64 {
	return h.generation.Load()
}

func (h *MinClashUplinkHealth) degraded(generation uint64, iface string, now time.Time) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.degradedLocked(generation, iface, now)
}

func (h *MinClashUplinkHealth) degradedLocked(generation uint64, iface string, now time.Time) bool {
	path := h.paths[iface]
	if generation != h.generation.Load() || path == nil || !minClashFreshEvidence(path.ipv4Success, now) {
		return false
	}
	for _, failure := range path.ipv6Timeouts {
		if !minClashFreshEvidence(failure.at, now) {
			return false
		}
	}
	return true
}

func (h *MinClashUplinkHealth) beginDial(generation uint64, iface string, now time.Time) (shortened, probe bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	path := h.paths[iface]
	if generation != h.generation.Load() || path == nil || !minClashFreshEvidence(path.ipv4Success, now) {
		return false, false
	}
	allFresh := true
	allSeen := true
	for _, failure := range path.ipv6Timeouts {
		if failure.at.IsZero() {
			allSeen = false
			allFresh = false
			break
		}
		if !minClashFreshEvidence(failure.at, now) {
			allFresh = false
		}
	}
	if allFresh {
		return true, false
	}
	if allSeen {
		if path.probing {
			return true, false
		}
		path.probing = true
		return false, true
	}
	return false, false
}

func (h *MinClashUplinkHealth) endProbe(generation uint64, iface string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if generation != h.generation.Load() {
		return
	}
	if path := h.paths[iface]; path != nil {
		path.probing = false
	}
}

func (h *MinClashUplinkHealth) stillDegradedOrProbing(generation uint64, iface string, now time.Time) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.degradedLocked(generation, iface, now) {
		return true
	}
	path := h.paths[iface]
	return generation == h.generation.Load() && path != nil && path.probing
}

func minClashFreshEvidence(at, now time.Time) bool {
	return !at.IsZero() && now.Sub(at) < minClashUplinkEvidenceAge
}

func (h *MinClashUplinkHealth) observe(generation uint64, iface string, ip netip.Addr, started, now time.Time, connected bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if generation != h.generation.Load() {
		return
	}
	path := h.paths[iface]
	if path == nil {
		path = new(minClashUplinkPath)
		if h.paths == nil {
			h.paths = make(map[string]*minClashUplinkPath)
		}
		h.paths[iface] = path
	}
	if connected {
		if ip.Is4() {
			path.ipv4Success = now
		} else {
			path.ipv6Success = now
			path.ipv6Timeouts = [3]minClashIPv6Timeout{}
		}
		return
	}
	if !started.After(path.ipv6Success) {
		return
	}

	prefix := netip.PrefixFrom(ip, 48).Masked()
	slot := 0
	for i, failure := range path.ipv6Timeouts {
		if failure.prefix == prefix {
			slot = i
			break
		}
		if failure.at.Before(path.ipv6Timeouts[slot].at) {
			slot = i
		}
	}
	path.ipv6Timeouts[slot] = minClashIPv6Timeout{prefix: prefix, at: now}
}

// WithMinClashUplinkHealth allows the default direct TCP outbound to learn from
// real connections using the automatic Android route.
func WithMinClashUplinkHealth() Option {
	return func(opt *option) { opt.minClashUplinkHealth = true }
}

func minClashDirectUplinkHealth(finder InterfaceFinder, network string, opt option) *MinClashUplinkHealth {
	if !opt.minClashUplinkHealth || network != "tcp" || opt.prefer != 0 || opt.routingMark != 0 ||
		opt.fallbackBind || DefaultRoutingMark.Load() != 0 {
		return nil
	}
	if monitor, ok := finder.(interface{ MinClashUplinkHealth() *MinClashUplinkHealth }); ok {
		return monitor.MinClashUplinkHealth()
	}
	return nil
}

func (h *MinClashUplinkHealth) dial(ctx context.Context, dialer NetDialer, network, address string,
	ip netip.Addr, iface string, generation uint64) (net.Conn, error) {
	ip = ip.Unmap()
	ipv6 := minClashPublicIPv6.Contains(ip)
	if iface == "" || iface[0] == '<' || !minClashPublicIP(ip) {
		return dialer.DialContext(ctx, network, address)
	}

	dialCtx := ctx
	started := time.Now()
	shortened, isProbe := false, false
	if ipv6 {
		shortened, isProbe = h.beginDial(generation, iface, started)
		if isProbe {
			defer h.endProbe(generation, iface)
		}
	}
	if shortened {
		var cancel context.CancelFunc
		dialCtx, cancel = context.WithTimeout(ctx, minClashDegradedTimeout)
		defer cancel()
	}
	conn, err := dialer.DialContext(dialCtx, network, address)
	now := time.Now()
	if err == nil {
		h.observe(generation, iface, ip, started, now, true)
		return conn, nil
	}

	var timeout net.Error
	if ipv6 && ctx.Err() != context.Canceled && errors.As(err, &timeout) && timeout.Timeout() {
		// Reduced-timeout attempts can recover the path on success but cannot
		// keep it degraded indefinitely without new full-timeout evidence.
		if !shortened && now.Sub(started) >= minClashUplinkEvidenceMinDial {
			h.observe(generation, iface, ip, started, now, false)
		} else if shortened && dialCtx.Err() == context.DeadlineExceeded && ctx.Err() == nil &&
			h.stillDegradedOrProbing(generation, iface, now) {
			return nil, minClashIPv6DialTimeout{err}
		}
	}
	return nil, err
}
