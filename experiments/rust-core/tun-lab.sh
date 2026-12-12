#!/system/bin/sh
# Start in a fresh private network namespace with a private working directory.
set -eu
umask 077
mode=${1:-}
case "$mode" in kernel|warm|early) ;; *) exit 2 ;; esac
here=$(readlink /proc/self/ns/net)
[ "$here" != "$(readlink /proc/1/ns/net)" ] || { echo 'expected a private network namespace'; exit 2; }
[ -z "$(ip -o link show up)" ] || { echo 'expected a fresh namespace with all links down'; exit 2; }
ip link show lo >/dev/null
ip link set lo up
peer= responder= core=
cleanup() {
    for pid in "$core" "$responder" "$peer"; do
        if [ -n "$pid" ]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
    done
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

unshare -n sleep 90 &
peer=$!
in_peer() { nsenter -t "$peer" -n -- "$@"; }
i=0
while [ "$(readlink "/proc/$peer/ns/net")" = "$here" ]; do
    i=$((i+1)); [ "$i" -lt 100 ] || exit 1; sleep 0.02
done
in_peer ip link set lo up
in_peer ip -4 addr add 192.0.2.77/32 dev lo
in_peer ip -6 addr add 2001:db8:ffff::77/128 dev lo nodad

uplink() {
    label=$1 n=$2
    dev=path$label other=peer$label
    ip link add "$dev" type veth peer name "$other"
    ip link set "$other" netns "$peer"
    ip link set "$dev" up
    in_peer ip link set "$other" up
    ip -4 addr add "198.18.$n.1/30" dev "$dev"
    in_peer ip -4 addr add "198.18.$n.2/30" dev "$other"
    ip -6 addr add "fd73:$n::1/64" dev "$dev" nodad
    in_peer ip -6 addr add "fd73:$n::2/64" dev "$other" nodad
}
initial_route() {
    uplink a 1
    for metric in 50 500; do
        ip -4 route add default via 198.18.1.2 dev patha metric "$metric"
        ip -6 route add default via fd73:1::2 dev patha metric "$metric"
    done
}

if [ "$mode" != early ]; then initial_route; fi
if [ "$mode" != kernel ]; then
    cat >core.yaml <<'EOF'
mode: rule
ipv6: true
allow-lan: false
dns: {enable: false}
tun:
  enable: true
  device: fd://3
  route-all: false
  so-mark: 536870912
  dns-hijack: false
rules: ['IP-CIDR,192.0.2.77/32,DIRECT,no-resolve', 'IP-CIDR6,2001:db8:ffff::77/128,DIRECT,no-resolve', 'MATCH,REJECT']
EOF
    ./core --strict-config -t -d . -f core.yaml
    ./tun_fd >core.log 2>&1 &
    core=$!
    i=0
    while [ ! -S control.sock ]; do
        if ! kill -0 "$core" 2>/dev/null || [ "$i" -ge 150 ]; then cat core.log; exit 1; fi
        i=$((i+1)); sleep 0.03
    done
    ip link set mcrtest0 mtu 1500 up
    ip -4 addr add 198.19.0.1/30 dev mcrtest0
    ip -6 addr add fdfe:dcba:9876::1/126 dev mcrtest0 nodad
    for family in -4 -6; do
        ip "$family" route add default dev mcrtest0 table 20882
        ip "$family" rule add pref 8800 not fwmark 0x20000000/0x20000000 table 20882
    done
fi
if [ "$mode" = early ]; then initial_route; fi
uplink b 2
nsenter -t "$peer" -n -- ./tun_probe serve >peer.log 2>&1 &
responder=$!
i=0
while ! grep -q 'peer ready' peer.log; do
    if ! kill -0 "$responder" 2>/dev/null || [ "$i" -ge 100 ]; then cat peer.log; exit 1; fi
    i=$((i+1)); sleep 0.03
done

check_routes() {
    expected=$1
    for dest in 192.0.2.77 2001:db8:ffff::77; do
        upstream=$(ip route get "$dest" mark 0x20000000)
        echo "$upstream" | grep -q "dev $expected " || { echo "$upstream"; return 1; }
        if [ "$mode" != kernel ]; then
            inbound=$(ip route get "$dest")
            echo "$inbound" | grep -q 'dev mcrtest0 ' || { echo "$inbound"; return 1; }
        fi
    done
}
packets() { ip -s link show dev mcrtest0 | awk -v label="$1:" '$1 == label {getline; print $2; exit}'; }

echo "mode=$mode"
check_routes patha
if [ "$mode" != kernel ]; then rx=$(packets RX); tx=$(packets TX); fi
./tun_probe baseline || { [ "$mode" = kernel ] || cat core.log; exit 1; }
if [ "$mode" != kernel ]; then
    now_rx=$(packets RX); now_tx=$(packets TX)
    [ "$now_rx" -gt "$rx" ] && [ "$now_tx" -gt "$tx" ] || { echo 'TUN packet counters did not increase'; exit 1; }
    echo "TUN baseline packets rx=$((now_rx-rx)) tx=$((now_tx-tx))"
fi
result=0
./tun_probe switch || result=$?
check_routes pathb
[ "$result" -eq 0 ] || exit "$result"
ip -6 route add unreachable 2001:db8:ffff::77/128
if ip -6 route get 2001:db8:ffff::77 mark 0x20000000 >/dev/null 2>&1; then
    echo 'fixture did not reject IPv6 egress'; exit 1
fi
./tun_probe v6-unavailable
ip -6 route del unreachable 2001:db8:ffff::77/128
echo 'IPv6 route restored'
./tun_probe restored
