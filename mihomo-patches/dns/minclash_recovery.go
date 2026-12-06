package dns

import (
	"context"
	"errors"
	"net/netip"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"github.com/metacubex/mihomo/component/resolver"
	D "github.com/miekg/dns"
)

type minClashIPAnswer struct {
	family int
	ips    []netip.Addr
	err    error
}

func (r *Resolver) LookupIP(ctx context.Context, host string) ([]netip.Addr, error) {
	if ip, err := netip.ParseAddr(host); err == nil {
		return []netip.Addr{ip.Unmap()}, nil
	}
	if r == nil {
		return nil, resolver.ErrIPNotFound
	}
	wait := r.ipv6Timeout
	if wait <= 0 {
		wait = 100 * time.Millisecond
	}
	lookupCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	answers := make(chan minClashIPAnswer, 2)
	for family, query := range [2]uint16{D.TypeA, D.TypeAAAA} {
		go func(family int, query uint16) {
			ips, err := r.lookupIP(lookupCtx, host, query)
			answers <- minClashIPAnswer{family, ips, err}
		}(family, query)
	}

	var ips [2][]netip.Addr
	var failures [2]error
	var timer *time.Timer
	var collect <-chan time.Time
	for remaining := 2; remaining > 0; remaining-- {
		select {
		case answer := <-answers:
			ips[answer.family] = answer.ips
			if len(answer.ips) != 0 && timer == nil && remaining > 1 {
				// Only start the collection window once there is a usable answer.
				timer = time.NewTimer(wait)
				defer timer.Stop()
				collect = timer.C
			}
			if !errors.Is(answer.err, resolver.ErrIPNotFound) {
				failures[answer.family] = answer.err
			}
		case <-collect:
			return append(ips[0], ips[1]...), nil
		case <-ctx.Done():
			if len(ips[0])+len(ips[1]) > 0 {
				return append(ips[0], ips[1]...), nil
			}
			return nil, ctx.Err()
		}
	}
	if len(ips[0])+len(ips[1]) > 0 {
		return append(ips[0], ips[1]...), nil
	}
	if err := errors.Join(failures[:]...); err != nil {
		return nil, err
	}
	return nil, resolver.ErrIPNotFound
}

type minClashDNSEpoch struct {
	id     uint64
	ready  chan struct{}
	ctx    context.Context
	cancel context.CancelFunc
}

// All configured resolvers share a generation because they can share transports.
type minClashDNSNetwork struct {
	current         atomic.Pointer[minClashDNSEpoch]
	resetMu         sync.Mutex
	cacheMu         sync.Mutex
	resetTransports func()
}

func newMinClashDNSEpoch(id uint64) *minClashDNSEpoch {
	ctx, cancel := context.WithCancel(context.Background())
	return &minClashDNSEpoch{id: id, ready: make(chan struct{}), ctx: ctx, cancel: cancel}
}

func (n *minClashDNSNetwork) load() *minClashDNSEpoch {
	if epoch := n.current.Load(); epoch != nil {
		return epoch
	}
	epoch := newMinClashDNSEpoch(0)
	close(epoch.ready)
	if n.current.CompareAndSwap(nil, epoch) {
		return epoch
	}
	epoch.cancel()
	return n.current.Load()
}

func (n *minClashDNSNetwork) reset(resetTransports func()) {
	n.resetMu.Lock()
	defer n.resetMu.Unlock()

	previous := n.load()
	next := newMinClashDNSEpoch(previous.id + 1)
	defer close(next.ready)
	n.cacheMu.Lock()
	n.current.Store(next)
	previous.cancel()
	n.cacheMu.Unlock()

	if n.resetTransports != nil {
		resetTransports = n.resetTransports
	}
	resetTransports()
}

func (n *minClashDNSNetwork) cacheResult(epoch *minClashDNSEpoch, cache dnsCache, query D.Question, msg *D.Msg) {
	n.cacheMu.Lock()
	defer n.cacheMu.Unlock()
	if n.current.Load() == epoch {
		putMsgToCache(cache, query, msg)
	}
}

func (r *Resolver) minClashDNSNetwork() *minClashDNSNetwork {
	if r.network != nil {
		return r.network
	}
	return &r.ownNetwork
}

func (r *Resolver) exchangeWithoutCache(ctx context.Context, msg *D.Msg) (*D.Msg, error) {
	network := r.minClashDNSNetwork()
	for {
		epoch := network.load()
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-epoch.ctx.Done():
			continue
		case <-epoch.ready:
		}
		key := strconv.FormatUint(epoch.id, 10) + ":" + msg.Question[0].String()
		reply, err := r.exchangeInEpoch(ctx, msg, network, epoch, key)
		if epoch.ctx.Err() == nil || ctx.Err() != nil {
			return reply, err
		}
	}
}
