package dns

import (
	"context"
	"errors"
	"net"
	"net/netip"

	"github.com/metacubex/mihomo/component/dialer"
)

const (
	minclashDoHHost     = "1.1.1.1"
	MinClashDoHEndpoint = "https://" + minclashDoHHost + "/dns-query"
	minclashDoHAddress  = minclashDoHHost + ":443"
)

var MinClashDoHEndpoints = []string{
	MinClashDoHEndpoint,
	"https://1.0.0.1/dns-query",
	"https://[2606:4700:4700::1111]/dns-query",
}

type MinClashDoHMode uint8

const (
	MinClashDoHOrdinary MinClashDoHMode = iota
	MinClashDoHProtected
	MinClashDoHBootstrap
)

var errMinClashDNSBootstrapSocket = errors.New("unexpected MinClash DNS bootstrap socket")

func minclashDialDNSBootstrap(ctx context.Context, network, address string) (net.Conn, error) {
	if network != "tcp" {
		return nil, errMinClashDNSBootstrapSocket
	}
	target, err := netip.ParseAddrPort(address)
	if err != nil || target.Port() != 443 {
		return nil, errMinClashDNSBootstrapSocket
	}
	ip := target.Addr().Unmap()
	switch ip.String() {
	case "1.1.1.1", "1.0.0.1":
		return dialer.MinClashDialLiteral(ctx, "tcp4", netip.AddrPortFrom(ip, 443))
	case "2606:4700:4700::1111", "2606:4700:4700::1001":
		return dialer.MinClashDialLiteral(ctx, "tcp6", netip.AddrPortFrom(ip, 443))
	default:
		return nil, errMinClashDNSBootstrapSocket
	}
}
