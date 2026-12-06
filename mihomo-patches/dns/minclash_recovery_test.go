package dns

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/component/resolver"
	D "github.com/miekg/dns"
)

type minClashRecoveryClient struct {
	query func(context.Context, *D.Msg) (*D.Msg, error)
}

func (*minClashRecoveryClient) Address() string  { return "minclash-test" }
func (*minClashRecoveryClient) ResetConnection() {}
func (c *minClashRecoveryClient) ExchangeContext(ctx context.Context, msg *D.Msg) (*D.Msg, error) {
	return c.query(ctx, msg)
}

func minClashTestDNSReply(query *D.Msg, ip net.IP) *D.Msg {
	msg := new(D.Msg).SetReply(query)
	if ip == nil {
		return msg
	}
	q := query.Question[0]
	hdr := D.RR_Header{Name: q.Name, Rrtype: q.Qtype, Class: D.ClassINET, Ttl: 60}
	if q.Qtype == D.TypeA {
		msg.Answer = []D.RR{&D.A{Hdr: hdr, A: ip}}
	} else {
		msg.Answer = []D.RR{&D.AAAA{Hdr: hdr, AAAA: ip}}
	}
	return msg
}

func TestMinClashDNSWaitsForFirstUsableFamily(t *testing.T) {
	var literalResolver *Resolver
	literal, err := literalResolver.LookupIP(t.Context(), "::ffff:192.0.2.1")
	if err != nil || len(literal) != 1 || literal[0] != netip.MustParseAddr("192.0.2.1") {
		t.Fatalf("literal IP should not need a DNS resolver: %v, %v", literal, err)
	}
	if ips, err := literalResolver.LookupIP(t.Context(), "host.invalid"); len(ips) != 0 || !errors.Is(err, resolver.ErrIPNotFound) {
		t.Fatalf("nil resolver hostname lookup must not panic: %v, %v", ips, err)
	}
	client := &minClashRecoveryClient{}
	v6 := netip.MustParseAddr("2001:db8::1")
	t.Run("unanswered IPv4 cannot hold back available IPv6", func(t *testing.T) {
		client.query = func(ctx context.Context, query *D.Msg) (*D.Msg, error) {
			if query.Question[0].Qtype == D.TypeA {
				<-ctx.Done()
				return nil, ctx.Err()
			}
			return minClashTestDNSReply(query, v6.AsSlice()), nil
		}
		r := NewResolverFromClient(client)
		r.ipv6Timeout = 20 * time.Millisecond
		ctx, cancel := context.WithTimeout(t.Context(), time.Second)
		defer cancel()
		ips, err := r.LookupIP(ctx, "available-v6.example")
		if err != nil || len(ips) != 1 || ips[0] != v6 || ctx.Err() != nil {
			t.Fatalf("available IPv6 should beat the blocked IPv4 query: %v, %v, %v", ips, err, ctx.Err())
		}
		r.ResetConnection()
	})

	t.Run("empty IPv4 does not start the wait limit", func(t *testing.T) {
		client := &minClashRecoveryClient{query: func(ctx context.Context, query *D.Msg) (*D.Msg, error) {
			if query.Question[0].Qtype == D.TypeA {
				return minClashTestDNSReply(query, nil), nil
			}
			time.Sleep(40 * time.Millisecond)
			return minClashTestDNSReply(query, v6.AsSlice()), nil
		}}
		r := NewResolverFromClient(client)
		r.ipv6Timeout = 5 * time.Millisecond
		ips, err := r.LookupIP(t.Context(), "late-v6.example")
		if err != nil || len(ips) != 1 || ips[0] != v6 {
			t.Fatalf("late IPv6 is the first usable answer: %v, %v", ips, err)
		}
	})

	t.Run("both answers or an explicit not found", func(t *testing.T) {
		client := &minClashRecoveryClient{query: func(ctx context.Context, query *D.Msg) (*D.Msg, error) {
			var ip net.IP
			if query.Question[0].Name == "dual.example." {
				ip = v6.AsSlice()
				if query.Question[0].Qtype == D.TypeA {
					ip = net.IPv4(192, 0, 2, 1)
				}
			}
			return minClashTestDNSReply(query, ip), nil
		}}
		r := NewResolverFromClient(client)
		ips, err := r.LookupIP(t.Context(), "dual.example")
		if err != nil || len(ips) != 2 || !ips[0].Is4() || ips[1] != v6 {
			t.Fatalf("expected both answers, IPv4 first: %v, %v", ips, err)
		}
		if ips, err := r.LookupIP(t.Context(), "empty.example"); len(ips) != 0 || !errors.Is(err, resolver.ErrIPNotFound) {
			t.Fatalf("empty dual-stack lookup must report not found: %v, %v", ips, err)
		}
	})
}

func TestMinClashDNSHandoffSeparatesSharedOldQueries(t *testing.T) {
	started := make(chan struct{})
	retired := make(chan struct{})
	var switched atomic.Bool
	var newRequests atomic.Int32
	network := &minClashDNSNetwork{resetTransports: func() { switched.Store(true) }}
	old := net.IPv4(192, 0, 2, 1)
	current := net.IPv4(192, 0, 2, 2)
	r := NewResolverFromClient(&minClashRecoveryClient{query: func(ctx context.Context, query *D.Msg) (*D.Msg, error) {
		if !switched.Load() {
			close(started)
			<-ctx.Done()
			close(retired)
			return minClashTestDNSReply(query, old), nil
		}
		newRequests.Add(1)
		return minClashTestDNSReply(query, current), nil
	}})
	r.network = network
	anotherResolver := &Resolver{network: network}
	q := new(D.Msg).SetQuestion("switch.example.", D.TypeA)
	ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
	defer cancel()
	previous := make(chan *D.Msg, 1)
	go func() {
		msg, _ := r.ExchangeContext(ctx, q.Copy())
		previous <- msg
	}()
	select {
	case <-started:
	case <-ctx.Done():
		t.Fatal("old query did not start")
	}
	anotherResolver.ResetConnection()
	msg, err := r.ExchangeContext(ctx, q.Copy())
	gotCurrent := func(msg *D.Msg) bool {
		return msg != nil && len(msg.Answer) == 1 && msg.Answer[0].(*D.A).A.Equal(current)
	}
	if err != nil || !gotCurrent(msg) || !gotCurrent(<-previous) || newRequests.Load() == 0 {
		t.Fatalf("same-name queries must use the new network: %v, %v, requests=%d", msg, err, newRequests.Load())
	}
	select {
	case <-retired:
	case <-ctx.Done():
		t.Fatal("old exchange was not cancelled")
	}
	if msg, err = r.ExchangeContext(ctx, q.Copy()); err != nil || !gotCurrent(msg) {
		t.Fatalf("old response replaced the new cache entry: %v, %v", msg, err)
	}
}
