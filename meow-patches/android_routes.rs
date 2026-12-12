use std::io;

// Android capture rules are installed by the Root supervisor after TUN readiness.
pub(super) struct RouteGuard;

impl RouteGuard {
    pub(super) fn setup(_if_index: u32, _nets: &[ipnet::IpNet]) -> io::Result<Self> {
        Err(io::Error::new(io::ErrorKind::Unsupported, "Android requires supervisor-managed TUN routes"))
    }
}

pub(super) fn default_interface() -> io::Result<String> {
    Err(io::Error::new(io::ErrorKind::Unsupported, "Android TUN egress uses system routing"))
}
