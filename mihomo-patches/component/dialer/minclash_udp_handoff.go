package dialer

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

// Only a recent reply justifies keeping a socket on a superseded route.
const minClashUDPReplyWindow = time.Second

var minClashUDPTimeBase = time.Now().Add(-time.Hour)

// MinClashListenDirectPacket keeps a direct UDP socket on a responsive path.
func MinClashListenDirectPacket(ctx context.Context, peer netip.AddrPort, options ...Option) (net.PacketConn, error) {
	network := ParseNetwork("udp", peer.Addr())
	opt := applyOptions(options...)
	if opt.interfaceName != "" || opt.routingMark != 0 || opt.fallbackBind ||
		DefaultSocketHook != nil || DefaultInterface.Load() != "" || DefaultRoutingMark.Load() != 0 ||
		!minClashPublicIP(peer.Addr().Unmap()) {
		return ListenPacket(ctx, network, "", peer, WithOption(opt))
	}
	finder := DefaultInterfaceFinder.Load()
	monitor, ok := finder.(interface{ MinClashUplinkHealth() *MinClashUplinkHealth })
	if !ok || monitor.MinClashUplinkHealth() == nil {
		return ListenPacket(ctx, network, "", peer, WithOption(opt))
	}
	open := func(ctx context.Context, iface string) (net.PacketConn, error) {
		return ListenPacket(ctx, network, "", peer, WithOption(opt), WithInterface(iface))
	}
	state := monitor.MinClashUplinkHealth()
	generation := state.currentGeneration()
	iface := finder.FindInterfaceName(peer.Addr().Unmap())
	if iface == MinClashUnavailableInterface {
		return nil, errMinClashUplinkUnavailable
	}
	conn, err := open(ctx, iface)
	if err != nil {
		return nil, err
	}
	wrapped := &minClashDirectPacketConn{
		conn: conn, peer: peer.Addr().Unmap(), iface: iface, generation: generation,
		state: state, finder: finder, open: open,
	}
	wrapped.storeState()
	return wrapped, nil
}

type minClashUDPSocketState struct {
	conn       net.PacketConn
	iface      string
	generation uint64
}

type minClashDirectPacketConn struct {
	mu             sync.Mutex
	current        atomic.Pointer[minClashUDPSocketState]
	conn           net.PacketConn
	readDeadline   time.Time
	writeDeadline  time.Time
	closed         atomic.Bool
	lastReplyNanos atomic.Int64
	handoffPending atomic.Bool
	peer           netip.Addr
	iface          string
	generation     uint64
	state          *MinClashUplinkHealth
	finder         InterfaceFinder
	open           func(context.Context, string) (net.PacketConn, error)
}

func (c *minClashDirectPacketConn) storeState() {
	c.current.Store(&minClashUDPSocketState{
		conn:       c.conn,
		iface:      c.iface,
		generation: c.generation,
	})
}

func (c *minClashDirectPacketConn) loadState() *minClashUDPSocketState {
	if st := c.current.Load(); st != nil {
		return st
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if st := c.current.Load(); st != nil {
		return st
	}
	c.storeState()
	return c.current.Load()
}

func (c *minClashDirectPacketConn) hasRecentReply() bool {
	last := c.lastReplyNanos.Load()
	return last != 0 && time.Since(minClashUDPTimeBase).Nanoseconds()-last < int64(minClashUDPReplyWindow)
}

func (c *minClashDirectPacketConn) markReplied() {
	nanos := time.Since(minClashUDPTimeBase).Nanoseconds()
	if nanos <= 0 {
		nanos = 1
	}
	c.lastReplyNanos.Store(nanos)
}

func (c *minClashDirectPacketConn) ReadFrom(p []byte) (int, net.Addr, error) {
	for {
		conn := c.loadState().conn
		n, addr, err := conn.ReadFrom(p)
		replaced := conn != c.loadState().conn
		if err == nil && !replaced {
			c.markReplied()
		}
		if !replaced || err == nil {
			return n, addr, err
		}
	}
}

func (c *minClashDirectPacketConn) WriteTo(p []byte, addr net.Addr) (int, error) {
	conn, err := c.socketForWrite(nil)
	if err != nil {
		return 0, err
	}
	n, err := conn.WriteTo(p, addr)
	if n != 0 || !(errors.Is(err, syscall.ENETUNREACH) || errors.Is(err, syscall.EHOSTUNREACH) ||
		errors.Is(err, syscall.ENETDOWN) || errors.Is(err, syscall.ENODEV) ||
		errors.Is(err, syscall.EADDRNOTAVAIL) || errors.Is(err, net.ErrClosed)) {
		return n, err
	}
	// The datagram was rejected locally. A confirmed old socket can also be
	// replaced after a route change if it could not send this datagram.
	next, nextErr := c.socketForWrite(conn)
	if nextErr != nil {
		return 0, nextErr
	}
	if next == conn {
		return n, err
	}
	return next.WriteTo(p, addr)
}

func (c *minClashDirectPacketConn) socketForWrite(failed net.PacketConn) (net.PacketConn, error) {
	if failed == nil && !c.closed.Load() {
		if st := c.current.Load(); st != nil && st.iface != "" &&
			c.state.currentGeneration() == st.generation &&
			(!c.handoffPending.Load() || c.hasRecentReply()) {
			return st.conn, nil
		}
	}

	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed.Load() {
		return nil, net.ErrClosed
	}
	generation := c.state.currentGeneration()
	recheck := failed == c.conn
	if c.iface != "" && generation == c.generation && !recheck && (!c.handoffPending.Load() || c.hasRecentReply()) {
		return c.conn, nil
	}

	iface := c.finder.FindInterfaceName(c.peer)
	if iface == MinClashUnavailableInterface {
		return nil, errMinClashUplinkUnavailable
	}
	if iface == "" || iface[0] == '<' {
		return nil, errMinClashUplinkUnavailable
	}
	recentReply := c.hasRecentReply()
	if !recheck && iface == c.iface && generation == c.generation && !c.handoffPending.Load() {
		return c.conn, nil
	}
	if !recheck && recentReply {
		c.generation = generation
		c.handoffPending.Store(true)
		c.storeState()
		return c.conn, nil
	}
	next, err := c.open(context.Background(), iface)
	if err != nil {
		return nil, err
	}
	if err = next.SetReadDeadline(c.readDeadline); err == nil {
		err = next.SetWriteDeadline(c.writeDeadline)
	}
	if err != nil {
		_ = next.Close()
		return nil, err
	}

	previous := c.conn
	c.conn, c.iface, c.generation = next, iface, generation
	c.storeState()
	c.lastReplyNanos.Store(0)
	c.handoffPending.Store(false)
	_ = previous.Close()
	return next, nil
}

func (c *minClashDirectPacketConn) LocalAddr() net.Addr {
	return c.loadState().conn.LocalAddr()
}

func (c *minClashDirectPacketConn) SetDeadline(t time.Time) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.readDeadline, c.writeDeadline = t, t
	return c.conn.SetDeadline(t)
}

func (c *minClashDirectPacketConn) SetReadDeadline(t time.Time) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.readDeadline = t
	return c.conn.SetReadDeadline(t)
}

func (c *minClashDirectPacketConn) SetWriteDeadline(t time.Time) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.writeDeadline = t
	return c.conn.SetWriteDeadline(t)
}

func (c *minClashDirectPacketConn) Close() error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.closed.Store(true)
	return c.conn.Close()
}
