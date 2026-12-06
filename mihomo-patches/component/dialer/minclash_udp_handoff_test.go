package dialer

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"syscall"
	"testing"
	"time"
)

type minClashUDPTestFinder struct{ iface string }

func (f *minClashUDPTestFinder) FindInterfaceName(netip.Addr) string { return f.iface }

func TestMinClashUDPUnansweredSocketFollowsUplink(t *testing.T) {
	listen := func() net.PacketConn {
		t.Helper()
		conn, err := net.ListenPacket("udp4", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = conn.Close() })
		return conn
	}
	wifi, cellular, nextWifi, server := listen(), listen(), listen(), listen()
	finder := &minClashUDPTestFinder{iface: "wifi"}
	state := new(MinClashUplinkHealth)
	var opened []string
	client := &minClashDirectPacketConn{
		conn: wifi, iface: "wifi", state: state, finder: finder,
		peer: netip.MustParseAddr("192.0.2.3"),
		open: func(_ context.Context, iface string) (net.PacketConn, error) {
			opened = append(opened, iface)
			if iface == "wifi" {
				return nextWifi, nil
			}
			return cellular, nil
		},
	}
	client.storeState()
	t.Cleanup(func() { _ = client.Close() })
	deadline := time.Now().Add(3 * time.Second)
	_ = client.SetDeadline(deadline)
	_ = server.SetDeadline(deadline)
	readPacket := func() (string, net.Addr) {
		t.Helper()
		data := make([]byte, 32)
		n, addr, err := server.ReadFrom(data)
		if err != nil {
			t.Fatal(err)
		}
		return string(data[:n]), addr
	}
	sendPacket := func(data, want string) net.Addr {
		t.Helper()
		if _, err := client.WriteTo([]byte(data), server.LocalAddr()); err != nil {
			t.Fatal(err)
		}
		got, addr := readPacket()
		if got != data || addr.String() != want {
			t.Fatalf("received %q from %v, want %q from %s", got, addr, data, want)
		}
		return addr
	}

	sendPacket("first", wifi.LocalAddr().String())
	read := make(chan error, 1)
	go func() {
		buf := make([]byte, 32)
		_, _, err := client.ReadFrom(buf)
		read <- err
	}()
	finder.iface = "cellular"
	state.Reset()
	addr := sendPacket("after handoff", cellular.LocalAddr().String())
	if _, err := server.WriteTo([]byte("reply"), addr); err != nil {
		t.Fatal(err)
	}
	if err := <-read; err != nil {
		t.Fatalf("pending reader did not follow the socket to the new path: %v", err)
	}

	finder.iface = "wifi"
	state.Reset()
	addr = sendPacket("confirmed socket", cellular.LocalAddr().String())
	// Age the previous reply without sleeping. An actual reply to the traffic
	// after handoff keeps the live session on its original socket.
	client.lastReplyNanos.Store(1)
	if _, err := server.WriteTo([]byte("still healthy"), addr); err != nil {
		t.Fatal(err)
	}
	if _, _, err := client.ReadFrom(make([]byte, 32)); err != nil {
		t.Fatal(err)
	}
	sendPacket("still confirmed", cellular.LocalAddr().String())
	if len(opened) != 1 || opened[0] != "cellular" {
		t.Fatalf("healthy session or same-route packet incorrectly reopened a socket: %v", opened)
	}

	// Successful local writes do not renew the reply window. Even without a
	// second network callback, the next datagram uses the live default route.
	client.lastReplyNanos.Store(1)
	sendPacket("silent old path", nextWifi.LocalAddr().String())
	sendPacket("same route", nextWifi.LocalAddr().String())
	if len(opened) != 2 || opened[1] != "wifi" {
		t.Fatalf("unexpected socket replacements: %v", opened)
	}
	if _, err := server.WriteTo([]byte("new reply"), nextWifi.LocalAddr()); err != nil {
		t.Fatal(err)
	}
	if _, _, err := client.ReadFrom(make([]byte, 32)); err != nil {
		t.Fatal(err)
	}

	finder.iface = MinClashUnavailableInterface
	state.Reset()
	if _, err := client.WriteTo([]byte("must not send"), server.LocalAddr()); !errors.Is(err, errMinClashUplinkUnavailable) {
		t.Fatalf("missing route should not send through the previous path: %v", err)
	}

	// Same-interface network reset and local send errors must both reopen the socket.
	finder.iface = "wifi"
	reopened := listen()
	errDownConn := &minClashFailingPacketConn{PacketConn: listen(), writeErr: syscall.ENETDOWN}
	sameIface := &minClashDirectPacketConn{
		conn: errDownConn, iface: "wifi", generation: state.currentGeneration(), state: state, finder: finder,
		peer: netip.MustParseAddr("192.0.2.3"),
		open: func(_ context.Context, iface string) (net.PacketConn, error) {
			return reopened, nil
		},
	}
	sameIface.storeState()
	t.Cleanup(func() { _ = sameIface.Close() })
	if _, err := sameIface.WriteTo([]byte("reopened-on-enetdown"), server.LocalAddr()); err != nil {
		t.Fatalf("ENETDOWN did not reopen same-interface socket: %v", err)
	}
	got, _ := readPacket()
	if got != "reopened-on-enetdown" {
		t.Fatalf("received %q, want reopened-on-enetdown", got)
	}
	reopenedAgain := listen()
	sameIface.open = func(_ context.Context, iface string) (net.PacketConn, error) {
		return reopenedAgain, nil
	}
	state.Reset()
	if _, err := sameIface.WriteTo([]byte("reopened-on-reset"), server.LocalAddr()); err != nil {
		t.Fatalf("same-interface reset failed: %v", err)
	}
	got, addr = readPacket()
	if got != "reopened-on-reset" || addr.String() != reopenedAgain.LocalAddr().String() {
		t.Fatalf("same-interface reset did not open new socket: %q from %v", got, addr)
	}
}

type minClashFailingPacketConn struct {
	net.PacketConn
	writeErr error
}

func (c *minClashFailingPacketConn) WriteTo([]byte, net.Addr) (int, error) {
	return 0, c.writeErr
}
