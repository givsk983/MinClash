# Sourced by dual-core-traffic-check.sh and share-supervisor-check.sh. Needs
# meow, libc++_shared.so and dual_core_flow (tests/dual_core_flow.rs) in $PWD.
#
#   client (hotspot device) -- ap0 [phone] patha -- peer (proxies and servers)
#
# The phone core must use proxy P1 and the share core P2.
set -eu
umask 077
init=$(readlink /proc/1/ns/net)
here=$(readlink /proc/self/ns/net)
[ "$here" != "$init" ] || exit 2
[ -z "$(ip -o link show up)" ] || exit 2
[ "$(readlink /proc/self/ns/mnt)" != "$(readlink /proc/1/ns/mnt)" ] || exit 2
mount --make-rprivate / 2>/dev/null || mount -o rprivate none / || exit 2
if grep -q ' shared:' /proc/self/mountinfo; then echo 'mounts are still shared' >&2; exit 2; fi
mount -t sysfs sysfs /sys
[ ! -e /sys/class/net/minclash0 ] || exit 2
unset MINCLASH_INSTANCE MINCLASH_PROTECTION_FILE MINCLASH_GAME_COMPAT MINCLASH_WEBRTC_APPS \
    MINCLASH_DNS_DIR MINCLASH_DNS_HELPER MINCLASH_TCP_KEEPALIVE MINCLASH_MODULE_TRIAL
export LD_LIBRARY_PATH="$PWD"

peer= client= server= proxy1= proxy2= phone= share= flow1= flow2=
cleanup() {
    for pid in $flow1 $flow2 $phone $share $proxy1 $proxy2 $server $peer $client; do
        kill -KILL "$pid" 2>/dev/null || :
    done
}
trap cleanup EXIT
fail() {
    echo "FAIL: $*" >&2
    for name in phone share proxy1 proxy2; do echo "-- $name"; tail -n 5 "$name/core.log" 2>/dev/null || :; done >&2
    exit 1
}
now() { read -r tick rest < /proc/uptime; echo "$tick"; }
in_peer() { nsenter -t "$peer" -n -- "$@"; }
in_client() { nsenter -t "$client" -n -- "$@"; }
new_net() { # PID of a sleeping process
    i=0
    until net=$(readlink "/proc/$1/ns/net") && [ "$net" != "$here" ] && [ "$net" != "$init" ]; do
        i=$((i+1)); [ "$i" -lt 50 ] || fail 'no private namespace'; sleep 0.05
    done
}
link() { # name peer-name PID IPv4-prefix IPv6-prefix
    ip link add "$1" type veth peer name "$2"
    ip link set "$2" netns "$3"
    ip addr add "$4.1/24" dev "$1"; ip -6 addr add "$5::1/64" dev "$1" nodad
    ip link set "$1" up
    nsenter -t "$3" -n -- ip addr add "$4.2/24" dev "$2"
    nsenter -t "$3" -n -- ip -6 addr add "$5::2/64" dev "$2" nodad
    nsenter -t "$3" -n -- ip link set "$2" up
    nsenter -t "$3" -n -- ip link set lo up
}

# Namespaces do not isolate Android's settings. Replace the three commands in
# this mount namespace and prove it before anything may write.
fake_settings() {
    mkdir settings
    D=$PWD/settings
    printf '%s\n' '#!/system/bin/sh' "D=$D" 'echo "${0##*/} $*" >> "$D/calls"' 'case "$1" in' \
        '    get) cat "$D/$2.$3" 2>/dev/null || echo null ;;' '    put) echo "$4" > "$D/$2.$3" ;;' \
        '    delete) rm -f "$D/$2.$3" ;;' '    tethering) cat "$D/dump" ;;' '    *) exit 1 ;;' esac > settings/command
    chmod 755 settings/command
    echo "$D" > settings/global.minclash_witness
    echo '  mIsBpfEnabled: false' > settings/dump
    for name in settings device_config dumpsys; do mount -o bind settings/command "/system/bin/$name" || exit 2; done
    for name in settings device_config; do
        [ "$("/system/bin/$name" get global minclash_witness)" = "$D" ] || { echo 'the real settings are still visible' >&2; exit 2; }
    done
    [ "$(/system/bin/dumpsys tethering)" = "$(cat settings/dump)" ] || exit 2
}
offload() { echo "$(/system/bin/settings get global tether_offload_disabled) $(/system/bin/device_config get connectivity override_tether_enable_bpf_offload)"; }

# An Android hotspot: its interface, LAN route in table 97 and forwarding rule.
hotspot() {
    ip link add ap0 type veth peer name wlan0 2>/dev/null && ip link set wlan0 netns "$client" || :
    ip addr replace 192.168.43.1/24 dev ap0; ip link set ap0 up; ip -6 addr replace fd73:43::1/64 dev ap0 nodad
    in_client /system/bin/sh -c 'ip addr replace 192.168.43.2/24 dev wlan0; ip link set lo up; ip link set wlan0 up
        ip -6 addr replace fd73:43::2/64 dev wlan0 nodad
        ip route replace default via 192.168.43.1; ip -6 route replace default via fd73:43::1'
    ip route replace 192.168.43.0/24 dev ap0 table 97; ip -6 route replace fd73:43::/64 dev ap0 table 97
    for family in -4 -6; do ip "$family" rule add pref 21000 iif ap0 lookup main; done
}

unshare -n sleep 120 & peer=$!
unshare -n sleep 120 & client=$!
new_net "$peer"; new_net "$client"
ip link set lo up
link patha up0 "$peer" 10.71.1 fd73:1
in_peer ip addr add 192.0.2.77/32 dev lo
in_peer ip -6 addr add 2001:db8:ffff::77/128 dev lo nodad
ip route add default via 10.71.1.2; ip -6 route add default via fd73:1::2
echo 1 > /proc/sys/net/ipv4/ip_forward
echo 1 > /proc/sys/net/ipv6/conf/all/forwarding

# Peer: servers and the two nodes. A backgrounded function would record the
# PID of a subshell, and cleanup would leave the program running.
nsenter -t "$peer" -n -- ./dual_core_flow serve > server.log 2>&1 & server=$!
mkdir phone share proxy1 proxy2
for n in 1 2; do
    cat > "proxy$n/config.yaml" <<YAML
mode: direct
allow-lan: true
bind-address: 192.0.2.77
socks-port: 4390$n
ipv6: true
hosts: {flow.test: 192.0.2.77}
YAML
done
nsenter -t "$peer" -n -- ./meow -d "$PWD/proxy1" --ext-ctl-unix "$PWD/proxy1/control.sock" > proxy1/core.log 2>&1 & proxy1=$!
nsenter -t "$peer" -n -- ./meow -d "$PWD/proxy2" --ext-ctl-unix "$PWD/proxy2/control.sock" > proxy2/core.log 2>&1 & proxy2=$!

export MINCLASH_MODULE_TRIAL=1
profile() { # device IPv6 table rule node
    cat <<YAML
mode: rule
ipv6: true
log-level: warning
dns: {enable: true, enhanced-mode: fake-ip, fake-ip-range: 198.18.0.1/16, nameserver: ['192.0.2.77']}
tun:
  enable: true
  device: $1
  inet6-address: ['$2']
  auto-route: true
  auto-detect-interface: true
  strict-route: true
  iproute2-table-index: $3
  iproute2-rule-index: $4
  dns-hijack: ['any:53']
proxies: [{name: P$5, type: socks5, server: 192.0.2.77, port: 4390$5, udp: true}]
rules: ['MATCH,P$5']
YAML
}
profile minclash0 fdfe:dcba:9876::1/126 20882 8800 1 > phone/profile.yaml
profile minclash1 fdfe:dcba:9877::1/126 20883 8796 2 > share/profile.yaml
for name in phone share; do sed 's/^log-level: warning/log-level: error/' "$name/profile.yaml" > "$name/reload.yaml"; done

api() { sock=$1; shift; curl -fsS -m 3 --unix-socket "$PWD/$sock/control.sock" "$@"; }
await() { # name
    i=0
    until api "$1" http://localhost/version >/dev/null 2>&1; do
        i=$((i+1)); [ "$i" -lt 100 ] || fail "$1 did not start"; sleep 0.05
    done
}
tun_ready() { # device table. The link comes up after its addresses.
    i=0
    until ip -o link show dev "$1" 2>/dev/null | grep -Eq '[<,]UP[,>]'; do
        i=$((i+1)); [ "$i" -lt 100 ] || fail "$1 is not up"; sleep 0.05
    done
    for family in -4 -6; do ip "$family" route replace default dev "$1" table "$2"; done
}
start_phone() {
    rm -f phone/control.sock
    ./meow -d "$PWD/phone" -f "$PWD/phone/profile.yaml" --ext-ctl-unix "$PWD/phone/control.sock" >> phone/core.log 2>&1 & phone=$!
    await phone; tun_ready minclash0 20882
}
reload() { api "$1" -X PUT -H 'Content-Type: application/json' -d "{\"path\":\"$PWD/$1/reload.yaml\"}" \
    'http://localhost/configs?force=true' || fail "$1 reload"; }
await proxy1; await proxy2
phone_rules() {
    for family in -4 -6; do
        ip "$family" rule add pref 8810 nop
        ip "$family" rule add pref 8800 fwmark 0x1000000/0x1000000 goto 8810
        ip "$family" rule add pref 8801 iif lo lookup 20882
        ip "$family" rule add pref 8799 not iif lo goto 8810
    done
}
client_flow() { in_client ${CLIENT_ENV:-} ./dual_core_flow flow client "$1" 192.168.43.1:53 198.19. "$2"; }
local_flow() { ./dual_core_flow flow phone "$1" 1.1.1.1:53 198.18. "$2"; }
used() { api "proxy$1" http://localhost/minclash/statistics | sed -n 's/.*"downloadTotal":\([0-9]*\).*/\1/p'; }
tun_bytes() { cat "/sys/class/net/$1/statistics/tx_bytes"; }
