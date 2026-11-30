package dialer

import "errors"

// MinClashUnavailableInterface marks a destination with no usable Android uplink.
const MinClashUnavailableInterface = "<minclash-no-uplink>"

var errMinClashUplinkUnavailable = errors.New("MinClash: no usable uplink for destination")

// MinClashIsUplinkUnavailable reports whether every attempted address was
// blocked by uplink selection. Leave mixed results eligible for retry.
func MinClashIsUplinkUnavailable(err error) bool {
	for err != nil {
		if err == errMinClashUplinkUnavailable {
			return true
		}
		if group, ok := err.(interface{ Unwrap() []error }); ok {
			children := group.Unwrap()
			for _, child := range children {
				if !MinClashIsUplinkUnavailable(child) {
					return false
				}
			}
			return len(children) > 0
		}
		err = errors.Unwrap(err)
	}
	return false
}
