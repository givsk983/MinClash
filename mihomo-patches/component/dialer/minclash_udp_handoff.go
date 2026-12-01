package dialer

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync"
	"syscall"
	"time"
)

// MinClashListenDirectPacket keeps a direct UDP socket on an established path.
// An unanswered socket can follow the system to a different interface.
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
	conn, err := open(ctx, iface)
	if err != nil || iface == "" {
		return conn, err
	}
	return &minClashDirectPacketConn{
		conn: conn, peer: peer.Addr().Unmap(), iface: iface, generation: generation,
		state: state, finder: finder, open: open,
	}, nil
}

type minClashDirectPacketConn struct {
	mu            sync.Mutex
	conn          net.PacketConn
	readDeadline  time.Time
	writeDeadline time.Time
	closed        bool
	received      bool
	peer          netip.Addr
	iface         string
	generation    uint64
	state         *MinClashUplinkHealth
	finder        InterfaceFinder
	open          func(context.Context, string) (net.PacketConn, error)
}

func (c *minClashDirectPacketConn) ReadFrom(p []byte) (int, net.Addr, error) {
	for {
		c.mu.Lock()
		conn := c.conn
		c.mu.Unlock()
		n, addr, err := conn.ReadFrom(p)
		c.mu.Lock()
		replaced := conn != c.conn
		if err == nil && !replaced {
			c.received = true
		}
		c.mu.Unlock()
		if !replaced || err == nil {
			return n, addr, err
		}
	}
}

func (c *minClashDirectPacketConn) WriteTo(p []byte, addr net.Addr) (int, error) {
	conn, err := c.socketForWrite(false)
	if err != nil {
		return 0, err
	}
	n, err := conn.WriteTo(p, addr)
	if n != 0 || !(errors.Is(err, syscall.ENETUNREACH) || errors.Is(err, syscall.EHOSTUNREACH) ||
		errors.Is(err, syscall.ENODEV) || errors.Is(err, syscall.EADDRNOTAVAIL) || errors.Is(err, net.ErrClosed)) {
		return n, err
	}
	// The datagram was rejected locally. A confirmed old socket can also be
	// replaced after a route change if it could not send this datagram.
	next, nextErr := c.socketForWrite(true)
	if nextErr != nil {
		return 0, nextErr
	}
	if next == conn {
		return n, err
	}
	return next.WriteTo(p, addr)
}

func (c *minClashDirectPacketConn) socketForWrite(recheck bool) (net.PacketConn, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return nil, net.ErrClosed
	}
	generation := c.state.currentGeneration()
	if generation == c.generation && !recheck {
		return c.conn, nil
	}

	iface := c.finder.FindInterfaceName(c.peer)
	if iface == MinClashUnavailableInterface {
		return nil, errMinClashUplinkUnavailable
	}
	if iface == c.iface || (c.received && !recheck) {
		c.generation = generation
		return c.conn, nil
	}
	if iface == "" || iface[0] == '<' {
		return nil, errMinClashUplinkUnavailable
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
	c.conn, c.iface, c.generation, c.received = next, iface, generation, false
	_ = previous.Close()
	return next, nil
}

func (c *minClashDirectPacketConn) LocalAddr() net.Addr {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.conn.LocalAddr()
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
	c.closed = true
	return c.conn.Close()
}
