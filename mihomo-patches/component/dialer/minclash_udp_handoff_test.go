package dialer

import (
	"context"
	"errors"
	"net"
	"net/netip"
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
	wifi, cellular, server := listen(), listen(), listen()
	finder := &minClashUDPTestFinder{iface: "wifi"}
	state := new(MinClashUplinkHealth)
	var opened []string
	client := &minClashDirectPacketConn{
		conn: wifi, iface: "wifi", state: state, finder: finder,
		peer: netip.MustParseAddr("192.0.2.3"),
		open: func(_ context.Context, iface string) (net.PacketConn, error) {
			opened = append(opened, iface)
			return cellular, nil
		},
	}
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
	sendPacket("confirmed socket", cellular.LocalAddr().String())
	if len(opened) != 1 || opened[0] != "cellular" {
		t.Fatalf("healthy session or same-route packet incorrectly reopened a socket: %v", opened)
	}

	finder.iface = MinClashUnavailableInterface
	state.Reset()
	if _, err := client.WriteTo([]byte("must not send"), server.LocalAddr()); !errors.Is(err, errMinClashUplinkUnavailable) {
		t.Fatalf("missing route should not send through the previous path: %v", err)
	}
}
