//go:build with_gvisor

package tun

func (w *UDPBackWriter) MinClashRejectPacket() error {
	w.access.Lock()
	pkt := w.rejectPacket
	w.rejectPacket = nil
	w.access.Unlock()
	if pkt == nil {
		return nil
	}
	defer pkt.DecRef()
	return gWriteUnreachable(w.stack, pkt)
}

func (w *UDPBackWriter) MinClashReleaseReject() {
	w.access.Lock()
	pkt := w.rejectPacket
	w.rejectPacket = nil
	w.access.Unlock()
	if pkt != nil {
		pkt.DecRef()
	}
}
