//! The two TUNs that may take over tethered clients. A closed set: requests
//! name a target, never a device, table or address.

#[derive(Debug, PartialEq)]
pub(super) struct Target {
    pub tun: &'static str,
    pub table: &'static str,
    pub table_id: u32,
    /// Name of the policy batch that installs this target's rules.
    pub batch: &'static str,
    /// Where client DNS is redirected, in order of preference.
    pub dns: [&'static [&'static str]; 2],
}

pub(super) static LOCAL: Target = Target {
    tun: "minclash0",
    table: "20882",
    table_id: 20882,
    batch: "hotspot",
    dns: [&["198.18.0.2", "198.19.0.2"], &["fdfe:dcba:9876::2", "fdfe:dcba:9877::2"]],
};

// Only its own subnet. An address inside the phone's TUN subnet would reach
// the phone core whenever the share core is down.
pub(super) static SHARE: Target = Target {
    tun: "minclash1",
    table: "20883",
    table_id: 20883,
    batch: "hotspot-share",
    dns: [&["198.19.0.2"], &["fdfe:dcba:9877::2"]],
};

pub(super) const ALL: [&Target; 2] = [&LOCAL, &SHARE];
