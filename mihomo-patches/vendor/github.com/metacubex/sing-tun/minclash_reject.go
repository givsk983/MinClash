package tun

import (
	"net/netip"
	"os"

	"github.com/metacubex/sing-tun/internal/gtcpip/checksum"
	"github.com/metacubex/sing-tun/internal/gtcpip/header"
	"github.com/metacubex/sing/common"
	"github.com/metacubex/sing/common/buf"
	"github.com/metacubex/sing/common/control"
	E "github.com/metacubex/sing/common/exceptions"
	M "github.com/metacubex/sing/common/metadata"
)

func minclashDestinationUplinkBlocked(monitor DefaultInterfaceMonitor, destination netip.Addr) bool {
	if monitor == nil {
		return false
	}
	destination = destination.Unmap()
	if !destination.IsValid() || !destination.IsGlobalUnicast() {
		return false
	}
	if checker, ok := monitor.(interface {
		DefaultInterfaceForDestination(netip.Addr) (*control.Interface, bool)
	}); ok {
		_, blocked := checker.DefaultInterfaceForDestination(destination)
		return blocked
	}
	return false
}

func minclashShouldDetachUDP(monitor DefaultInterfaceMonitor, handler Handler, destination netip.AddrPort) bool {
	if !minclashDestinationUplinkBlocked(monitor, destination.Addr()) {
		return false
	}
	if dns, ok := handler.(interface{ ShouldHijackDns(netip.AddrPort) bool }); ok && dns.ShouldHijackDns(destination) {
		return false
	}
	return true
}

func minclashShouldRejectTCP(monitor DefaultInterfaceMonitor, handler Handler, source, destination netip.AddrPort) bool {
	if !minclashDestinationUplinkBlocked(monitor, destination.Addr()) {
		return false
	}
	if rejecter, ok := handler.(interface {
		MinClashRejectBlockedTCP(netip.AddrPort, netip.AddrPort) bool
	}); ok {
		return rejecter.MinClashRejectBlockedTCP(source, destination)
	}
	return false
}

func (w *mipsUDPWriter) writePacket(buffer *buf.Buffer, destination M.Socksaddr) error {
	defer buffer.Release()
	if !destination.IsIP() {
		return E.Cause(os.ErrInvalid, "invalid destination")
	}
	if !w.detachable || w.released.Load() {
		_, err := w.responder.ReplyFrom(buffer.Bytes(), destination.AddrPort())
		return err
	}
	w.mu.RLock()
	defer w.mu.RUnlock()
	_, err := w.responder.ReplyFrom(buffer.Bytes(), destination.AddrPort())
	return err
}

func (w *mipsUDPWriter) MinClashRejectPacket() error {
	if !w.detachable || w.released.Load() {
		return nil
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.done {
		return nil
	}
	w.done = true
	err := w.responder.Reject()
	w.released.Store(true)
	return err
}

func (w *mipsUDPWriter) MinClashReleaseReject() {
	if !w.detachable || w.released.Load() {
		return
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.done {
		return
	}
	w.done = true
	_ = w.responder.RestrictToReplies()
	w.released.Store(true)
}

func (w *systemUDPPacketWriter4) MinClashRejectPacket() error {
	if w.system == nil || w.rejected.Swap(true) {
		return nil
	}
	return minclashRejectSystemIPv4WithICMP(w.system, header.IPv4(w.header), header.ICMPv4PortUnreachable)
}

func (w *systemUDPPacketWriter6) MinClashRejectPacket() error {
	if w.system == nil || w.rejected.Swap(true) {
		return nil
	}
	return w.system.rejectIPv6WithICMP(header.IPv6(w.header), header.ICMPv6PortUnreachable)
}

func minclashRejectSystemIPv4WithICMP(s *System, ipHdr header.IPv4, code header.ICMPv4Code) error {
	frontHeadroom := s.frontHeadroom + PacketOffset
	mtu := s.mtu
	const maxIPData = header.IPv4MinimumProcessableDatagramSize - header.IPv4MinimumSize
	if mtu > maxIPData {
		mtu = maxIPData
	}
	available := mtu - header.ICMPv4MinimumSize
	if available < len(ipHdr) {
		return nil
	}
	payload := ipHdr
	if len(payload) > available {
		payload = payload[:available]
	}
	newPacket := buf.NewSize(frontHeadroom + header.IPv4MinimumSize + header.ICMPv4MinimumSize + len(payload))
	defer newPacket.Release()
	newPacket.Resize(frontHeadroom, header.IPv4MinimumSize+header.ICMPv4MinimumSize+len(payload))
	newIPHdr := header.IPv4(newPacket.Bytes())
	newIPHdr.Encode(&header.IPv4Fields{
		TotalLength: uint16(newPacket.Len()),
		Protocol:    uint8(header.ICMPv4ProtocolNumber),
		SrcAddr:     ipHdr.DestinationAddr(),
		DstAddr:     ipHdr.SourceAddr(),
	})
	newIPHdr.SetChecksum(^newIPHdr.CalculateChecksum())
	icmpHdr := header.ICMPv4(newIPHdr.Payload())
	icmpHdr.SetType(header.ICMPv4DstUnreachable)
	icmpHdr.SetCode(code)
	copy(icmpHdr.Payload(), payload)
	icmpHdr.SetChecksum(header.ICMPv4Checksum(icmpHdr[:header.ICMPv4MinimumSize], checksum.Checksum(payload, 0)))
	if PacketOffset > 0 {
		PacketFillHeader(newPacket.ExtendHeader(PacketOffset), header.IPv4Version)
	} else {
		newPacket.Advance(-s.frontHeadroom)
	}
	return common.Error(s.tun.Write(newPacket.Bytes()))
}
