#!/system/bin/sh
# Both cores carry traffic at once. Stopping, crashing or reloading one must
# not interrupt the other. About 40 seconds.
# Run alone under unshare -n -m in a fresh directory with meow,
# libc++_shared.so and dual_core_flow (tests/dual_core_flow.rs).
#
#   client (hotspot device) -- ap0 [phone] patha -- peer (proxies and servers)
#
# The phone core must use proxy P1 and the share core P2. The rules for the
# client are those of module-src/hotspot_firewall.rs with the share TUN, except
# for DNS_TARGET and the unreachable route. Without them a stopped share core
# lets client DNS fall through to minclash0, whose subnet holds 198.18.0.2.
# OLD_DNS=1 reproduces that and must fail.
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

unshare -n sleep 120 & peer=$!
unshare -n sleep 120 & client=$!
new_net "$peer"; new_net "$client"
ip link set lo up
link patha up0 "$peer" 10.71.1 fd73:1
link ap0 wlan0 "$client" 192.168.43 fd73:43
in_peer ip addr add 192.0.2.77/32 dev lo
in_peer ip -6 addr add 2001:db8:ffff::77/128 dev lo nodad
in_client ip route add default via 192.168.43.1
in_client ip -6 route add default via fd73:43::1
ip route add default via 10.71.1.2; ip -6 route add default via fd73:1::2
ip route add 192.168.43.0/24 dev ap0 table 97; ip -6 route add fd73:43::/64 dev ap0 table 97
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
start_share() {
    rm -f share/control.sock
    MINCLASH_INSTANCE=share ./meow -d "$PWD/share" -f "$PWD/share/profile.yaml" --ext-ctl-unix "$PWD/share/control.sock" >> share/core.log 2>&1 & share=$!
    await share; tun_ready minclash1 20883
}
reload() { api "$1" -X PUT -H 'Content-Type: application/json' -d "{\"path\":\"$PWD/$1/reload.yaml\"}" \
    'http://localhost/configs?force=true' || fail "$1 reload"; }
await proxy1; await proxy2
start_phone; start_share

for family in -4 -6; do
    ip "$family" rule add pref 8810 nop
    ip "$family" rule add pref 8800 fwmark 0x1000000/0x1000000 goto 8810
    ip "$family" rule add pref 8801 iif lo lookup 20882
    ip "$family" rule add pref 8799 not iif lo goto 8810
    ip "$family" rule add pref 8796 iif minclash1 lookup 97
    ip "$family" rule add pref 8797 iif ap0 lookup 97
    ip "$family" rule add pref 8798 iif ap0 lookup 20883
done
DNS_TARGET=198.19.0.2
if [ "${OLD_DNS:-0}" = 1 ]; then DNS_TARGET=198.18.0.2; else
    # Never continue to the phone's tables. Clients still have to time out.
    for family in -4 -6; do ip "$family" route add unreachable default metric 9999 table 20883; done
fi
for proto in udp tcp; do
    iptables -w 2 -t nat -A PREROUTING -i ap0 -p "$proto" --dport 53 -j DNAT --to-destination "$DNS_TARGET"
done

client_flow() { in_client ./dual_core_flow flow client "$1" 192.168.43.1:53 198.19. "$2"; }
local_flow() { ./dual_core_flow flow phone "$1" 1.1.1.1:53 198.18. "$2"; }
used() { api "proxy$1" http://localhost/minclash/statistics | sed -n 's/.*"downloadTotal":\([0-9]*\).*/\1/p'; }
tun_bytes() { cat "/sys/class/net/$1/statistics/tx_bytes"; }

echo "== each side alone"
a=$(used 1) b=$(used 2) t=$(tun_bytes minclash0)
client_flow 2 steady || fail 'client traffic alone'
[ "$(used 1)" = "$a" ] && [ "$(used 2)" -gt "$((b + 1000000))" ] || fail 'client traffic did not use only P2'
[ "$(($(tun_bytes minclash0) - t))" -lt 5000 ] || fail 'client traffic crossed the phone TUN'
a=$(used 1) b=$(used 2) t=$(tun_bytes minclash1)
local_flow 2 steady || fail 'phone traffic alone'
[ "$(used 2)" = "$b" ] && [ "$(used 1)" -gt "$((a + 1000000))" ] || fail 'phone traffic did not use only P1'
[ "$(($(tun_bytes minclash1) - t))" -lt 5000 ] || fail 'phone traffic crossed the share TUN'

echo "== both together, nothing stopped"
client_flow 5 steady > client.log 2>&1 & flow1=$!
local_flow 5 steady > local.log 2>&1 & flow2=$!
wait "$flow1" || { cat client.log; fail 'client baseline'; }
wait "$flow2" || { cat local.log; fail 'phone baseline'; }
flow1= flow2=; cat client.log local.log

disturb() { # victim PID-variable
    sleep 1; echo "$(now) reload $1"; reload "$1"
    for signal in TERM KILL; do
        sleep 1.5; echo "$(now) $signal $1"
        eval "pid=\$$1"; kill -"$signal" "$pid"; wait "$pid" 2>/dev/null || :
        sleep 1; "start_$1"; echo "$(now) $1 is back"
    done
}
echo "== phone core disturbed"
client_flow 10 steady > client.log 2>&1 & flow1=$!
local_flow 10 broken > local.log 2>&1 & flow2=$!
disturb phone
wait "$flow1" || { cat client.log; fail 'the phone core interrupted the client'; }
wait "$flow2" || { cat local.log; fail 'control: phone traffic did not notice its core stopping'; }
flow1= flow2=; cat client.log local.log
local_flow 1 steady > local.log 2>&1 || { cat local.log; fail 'phone traffic did not recover'; }

echo "== share core disturbed"
local_flow 10 steady > local.log 2>&1 & flow1=$!
client_flow 10 broken > client.log 2>&1 & flow2=$!
disturb share
wait "$flow1" || { cat local.log; fail 'the share core interrupted the phone'; }
wait "$flow2" || { cat client.log; fail 'control: client traffic did not notice its core stopping'; }
flow1= flow2=; cat local.log client.log
if grep -q 'is not in 198.19' client.log; then fail 'the phone core answered client DNS'; fi
client_flow 1 steady > client.log 2>&1 || { cat client.log; fail 'client traffic did not recover'; }
echo "== share core stays down"
kill -KILL "$share"; wait "$share" 2>/dev/null || :; share=
t=$(tun_bytes minclash0) u=$(tun_bytes patha)
client_flow 1 broken > client.log 2>&1 || { cat client.log; fail 'client traffic continued without the share core'; }
t=$(($(tun_bytes minclash0) - t)) u=$(($(tun_bytes patha) - u))
echo "phone TUN $t bytes, uplink $u bytes"
# A few ICMP errors for the client match rule 8801 and enter minclash0.
[ "$t" -lt 5000 ] || fail 'client traffic moved to the phone core'
[ "$u" -lt 5000 ] || fail 'client traffic bypassed the proxy'
echo 'PASS: both cores carried traffic through their own nodes, and neither interrupted the other'
