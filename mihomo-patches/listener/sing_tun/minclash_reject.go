package sing_tun

import (
	"net/netip"

	"github.com/metacubex/mihomo/adapter/inbound"
	C "github.com/metacubex/mihomo/constant"
	M "github.com/metacubex/sing/common/metadata"
)

// MinClashRejectBlockedTCP reports whether a newly arrived TUN TCP SYN to a
// destination without a usable uplink should be rejected before completing the handshake.
func (h *ListenerHandler) MinClashRejectBlockedTCP(source, destination netip.AddrPort) bool {
	if h == nil || h.ListenerHandler == nil || h.Tunnel == nil || h.ShouldHijackDns(destination) {
		return false
	}
	checker, ok := h.Tunnel.(interface{ MinClashRejectBlockedTUN(*C.Metadata) bool })
	if !ok {
		return false
	}
	src := M.SocksaddrFromNetIP(source)
	dst := M.SocksaddrFromNetIP(destination)
	cMetadata := &C.Metadata{
		NetWork: C.TCP,
		Type:    h.Type,
	}
	if src.IsIP() {
		cMetadata.RawSrcAddr = src.Unwrap().TCPAddr()
	}
	if dst.IsIP() {
		cMetadata.RawDstAddr = dst.Unwrap().TCPAddr()
	}
	inbound.ApplyAdditions(cMetadata, inbound.WithDstAddr(dst), inbound.WithSrcAddr(src), inbound.WithInAddr(dst))
	inbound.ApplyAdditions(cMetadata, h.Additions...)
	return checker.MinClashRejectBlockedTUN(cMetadata)
}
