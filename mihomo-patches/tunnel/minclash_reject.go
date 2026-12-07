package tunnel

import (
	N "github.com/metacubex/mihomo/common/net"
	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/component/sniffer"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

func minclashRejectUDPPacket(packet C.PacketAdapter) {
	if packet == nil {
		return
	}
	if rejecter, ok := N.FindUpstream[interface{ MinClashRejectPacket() error }](packet, nil); ok {
		_ = rejecter.MinClashRejectPacket()
	}
}

// MinClashRejectBlockedTUN reports whether an intercepted TCP connection with no
// usable destination uplink should be rejected before completing its handshake.
func (t tunnel) MinClashRejectBlockedTUN(metadata *C.Metadata) bool {
	if metadata == nil || !isHandle(metadata.Type) {
		return false
	}
	fixMetadata(metadata)
	if !metadata.DstIP.IsValid() || !metadata.DstIP.IsGlobalUnicast() || resolver.IsFakeIP(metadata.DstIP) {
		return false
	}
	if dialer.DefaultSocketHook != nil || dialer.DefaultInterface.Load() != "" || dialer.DefaultRoutingMark.Load() != 0 {
		return false
	}
	configMux.RLock()
	currentMode := mode
	var activeSniffer *sniffer.Dispatcher
	if sniffingEnable && snifferDispatcher != nil && snifferDispatcher.Enable() {
		activeSniffer = snifferDispatcher
	}
	configMux.RUnlock()
	if err := minclashIdentify(metadata); err != nil {
		return true
	}
	if metadata.MinClashProtected {
		return false
	}
	if err := preHandleMetadata(metadata); err != nil {
		return false
	}
	if currentMode != Direct && activeSniffer != nil && activeSniffer.MinClashWouldSniffTCP(metadata) {
		return false
	}
	if len(metadata.Host) > 0 {
		if _, ok := resolver.DefaultHosts.Search(metadata.Host, false); ok {
			return false
		}
	}
	proxy, _, err := resolveMetadata(metadata)
	if err != nil || proxy == nil {
		return false
	}
	leaf := proxy
	for depth := 0; depth < 16 && leaf != nil; depth++ {
		next := leaf.Unwrap(metadata, false)
		if next == nil {
			break
		}
		leaf = next
	}
	if leaf == nil || leaf.Type() != C.Direct || (leaf.Name() != "DIRECT" && leaf.Name() != "COMPATIBLE") {
		return false
	}
	log.Debugln("[TCP] reject %s --> %s before handshake (%s: no usable uplink)",
		metadata.SourceDetail(), metadata.RemoteAddress(), leaf.Name())
	return true
}
