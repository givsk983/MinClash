package dialer

import "errors"

// MinClashUnavailableInterface marks a destination with no usable Android uplink.
const MinClashUnavailableInterface = "<minclash-no-uplink>"

var errMinClashUplinkUnavailable = errors.New("MinClash: no usable uplink for destination")

// MinClashStopUplinkRetry reports whether every attempted address lacked a
// route or used an already degraded path that did not respond within its budget.
func MinClashStopUplinkRetry(err error) bool {
	for err != nil {
		switch err.(type) {
		case minClashIPv6DialTimeout:
			return true
		}
		if err == errMinClashUplinkUnavailable {
			return true
		}
		if group, ok := err.(interface{ Unwrap() []error }); ok {
			children := group.Unwrap()
			for _, child := range children {
				if !MinClashStopUplinkRetry(child) {
					return false
				}
			}
			return len(children) > 0
		}
		err = errors.Unwrap(err)
	}
	return false
}
