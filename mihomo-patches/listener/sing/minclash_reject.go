package sing

import N "github.com/metacubex/mihomo/common/net"

// MinClashRejectPacket emits an explicit ICMP unreachable error for a TUN UDP
// packet when its destination has no usable uplink.
func (c *packet) MinClashRejectPacket() error {
	c.mutex.Lock()
	conn := *c.writer
	c.mutex.Unlock()
	if conn == nil {
		return nil
	}
	if rejecter, ok := N.FindUpstream[interface{ MinClashRejectPacket() error }](conn, nil); ok {
		return rejecter.MinClashRejectPacket()
	}
	return nil
}

func (c *packet) minclashReleaseReject() {
	c.mutex.Lock()
	conn := *c.writer
	c.mutex.Unlock()
	if conn == nil {
		return
	}
	if releaser, ok := N.FindUpstream[interface{ MinClashReleaseReject() }](conn, nil); ok {
		releaser.MinClashReleaseReject()
	}
}
