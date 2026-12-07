package sniffer

import C "github.com/metacubex/mihomo/constant"

// MinClashWouldSniffTCP reports whether TCPSniff could inspect this connection
// to rewrite its domain before rule resolution.
func (sd *Dispatcher) MinClashWouldSniffTCP(metadata *C.Metadata) bool {
	if !sd.Enable() || metadata == nil || !sd.shouldOverride(metadata) {
		return false
	}
	for _, current := range sd.sniffers {
		if current.supportsNetwork(C.TCP) && current.SupportPort(metadata.DstPort) {
			return true
		}
	}
	return false
}
