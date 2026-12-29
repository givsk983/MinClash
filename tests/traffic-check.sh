#!/system/bin/sh
# Two disposable network namespaces. No Android services or physical interfaces.
set -eu
umask 077
case "$PWD" in /data/local/tmp/minclash-supervisor.*) ;; *) exit 2 ;; esac
here=$(readlink /proc/self/ns/net)
init=$(readlink /proc/1/ns/net)
case "$here:$init:$3" in net:*:net:*:net:*) ;; *) exit 3 ;; esac
[ "$here" != "$init" ] && [ "$here" != "$3" ] || exit 4
for family in -4 -6; do
    routes=$(ip "$family" route show table all)
    [ -z "$routes" ] || exit 5
done
MODDIR=$PWD DATA=$PWD/fixture BOOT_ID=test SUPERVISOR=$2 IP=/system/bin/ip
IFACE=minclash0 TABLE=20882 FIRST_RULE=8800 LAST_RULE=8810 TETHER_DNS_RULE=8795 FORWARD_RULE=8799
. ./runtime.sh
. ./module-trial.sh
eval "$(sed -n '/^owned_priorities()/,/^stop_core()/p' control.sh | sed '$d')"
log() { echo "$*"; }
with_hotspot_lock() { :; } # no tethering service in this namespace
wait_lock_fd() { [ "$1" = 6 ]; }
mkdir "$DATA"
export MINCLASH_PROTECTION_FILE=$DATA/protection.json
peer= responder= core= worker= witness= proxy1= proxy2=
cleanup() {
    for pid in "$worker" "$witness" "$core" "$proxy1" "$proxy2" "$responder" "$peer"; do
        if [ -n "$pid" ]; then kill "$pid" 2>/dev/null || :; wait "$pid" || :; fi
    done
}
trap cleanup EXIT
ip link set lo up
cat > profile.yaml <<'YAML'
mode: rule
allow-lan: false
ipv6: true
find-process-mode: always
dns:
  enable: true
  ipv6: true
  enhanced-mode: fake-ip
  fake-ip-range: 198.19.0.1/16
  default-nameserver: ['192.0.2.77']
  nameserver: ['192.0.2.77']
tun:
  enable: true
  device: minclash0
  mtu: 1360
  stack: mips
  inet4-address: 198.19.0.1/30
  inet6-address: ['fdfe:dcba:9876::1/126']
  auto-route: true
  auto-detect-interface: true
  auto-redirect: false
  strict-route: true
  iproute2-table-index: 20882
  iproute2-rule-index: 8800
  dns-hijack: ['any:53', 'tcp://any:53']
rules: ['PROCESS-NAME,com.example.fixture,REJECT', 'IP-CIDR,192.0.2.77/32,DIRECT,no-resolve', 'IP-CIDR6,2001:db8:ffff::77/128,DIRECT,no-resolve', 'MATCH,REJECT']
YAML
validate() { ./rust-trial.sh -t -d "$DATA" -f "$PWD/$1" >check.log 2>&1; }
validate profile.yaml || { cat check.log; exit 6; }
for option in 'stack: system' 'stack: mixed' 'stack: gvisor' 'exclude-package: [com.example.game]' 'exclude-uid: [10236]' 'include-uid: [10236]' \
        'exclude-package: []' 'include-package: [com.example.chat]' 'exclude-package: com.example.game' 'stack: [mips]'; do
    sed "s/stack: mips/$option/" profile.yaml > old.yaml
    if validate old.yaml; then echo "unexpected acceptance: $option"; exit 7; fi
    grep -qi 'TUN routing policy and stack' check.log || { cat check.log; exit 8; }
    echo "PASS: refused $option"
done
sed '/stack: mips/d' profile.yaml > old.yaml
validate old.yaml || { cat check.log; exit 9; }
echo 'PASS: legacy omitted stack and managed mips accepted.'
if [ "${CHECK_CONFIG_ONLY:-0}" = 1 ]; then
    for option in 'include-uid: null' 'exclude-uid: ~' 'exclude-uid:' 'stack: null'; do
        sed "s/stack: mips/$option/" profile.yaml > old.yaml
        validate old.yaml || { cat check.log; exit 19; }
    done
    for option in 'include-uid: []' 'exclude-uid: "null"' 'exclude-package: null' 'include-package: null' 'stack: Mips'; do
        sed "s/stack: mips/$option/" profile.yaml > old.yaml
        if validate old.yaml; then echo "unexpected acceptance: $option"; exit 20; fi
        grep -qi 'TUN routing policy and stack' check.log || { cat check.log; exit 21; }
    done
    echo 'PASS: optional UID and stack nulls accepted, package nulls, quoted null and lists rejected.'
    exit 0
fi
unshare -n sleep 100 &
peer=$!
in_peer() { nsenter -t "$peer" -n -- "$@"; }
i=0
while [ "$(readlink "/proc/$peer/ns/net")" = "$here" ]; do
    i=$((i+1)); [ "$i" -lt 50 ] || exit 10; sleep 0.05
done
other=$(readlink "/proc/$peer/ns/net")
[ "$other" != "$init" ] && [ "$other" != "$3" ] && [ "$other" != "$here" ] || exit 11
in_peer ip link set lo up
in_peer ip -4 addr add 192.0.2.77/32 dev lo
in_peer ip -6 addr add 2001:db8:ffff::77/128 dev lo nodad
for label in a b; do
    n=1
    [ "$label" = a ] || n=2
    ip link add "path$label" type veth peer name "peer$label"
    ip link set "peer$label" netns "$peer"
    ip link set "path$label" up
    in_peer ip link set "peer$label" up
    ip addr add "198.18.$n.1/30" dev "path$label"
    in_peer ip addr add "198.18.$n.2/30" dev "peer$label"
    ip -6 addr add "fd73:$n::1/64" dev "path$label" nodad
    in_peer ip -6 addr add "fd73:$n::2/64" dev "peer$label" nodad
done
ip route add default via 198.18.1.2 dev patha metric 100
ip -6 route add default via fd73:1::2 dev patha metric 100
nsenter -t "$peer" -n -- ./helpers-tun serve >peer.log 2>&1 &
responder=$!
sleep 0.2
./helpers-tun baseline || { cat peer.log; exit 12; }
# Android may reject a synthetic socket UID before routing. Require
# successful control probes from both UIDs before interpreting a denial.
selected= other_uid=
for uid in $(awk '$2>=10000 && $2<20000 {n[$2]++; if ($1 ~ /^com\.android\./ && $6 ~ /(^|,)3003(,|$)/) ok[$2]=1}
    END {for (id in ok) if (n[id]==1) print id}' /data/system/packages.list); do
    if ./helpers-tun uid "$uid" allow >uid.log 2>&1; then
        if [ -z "$selected" ]; then selected=$uid; else other_uid=$uid; break; fi
    fi
done
dual='-4 patha via main
-6 patha via main'
start_fixture() {
    ./rust-trial.sh -d "$DATA" -f "$PWD/$1" --ext-ctl-unix "$DATA/control.sock" >core.log 2>&1 &
    core=$!
    i=0
    until ip -6 addr show dev "$IFACE" 2>/dev/null | grep -q fdfe:dcba; do
        i=$((i+1)); [ "$i" -lt 80 ] || { cat core.log; exit 13; }; sleep 0.05
    done
    ip link show "$IFACE" | grep -q 'mtu 1360'
    rust_trial_routes "$dual"
}
game_compat=0 game_ids=
begin_route_session rust
[ -n "$other_uid" ] || { echo "No two eligible socket UIDs"; exit 16; }
package=$(awk -v id="$selected" '$2==id && $1 ~ /^com\.android\.[a-zA-Z0-9_.]+$/ {print $1}' /data/system/packages.list)
[ -n "$package" ] || exit 18
sed "s/com.example.fixture/$package/" profile.yaml > by-package.yaml
if [ "${CHECK_EXITS_ONLY:-0}" = 1 ]; then
    # The two SOCKS servers and the echo service share the isolated peer.
    # Their API counters distinguish proxy hops even when both exit locally.
    export LD_LIBRARY_PATH="$PWD/bin"
    api() {
        curl -fsS --max-time 3 --unix-socket "$1" "http://localhost/$2"
    }
    for n in 1 2; do
        mkdir "proxy$n"
        printf 'mode: direct\nallow-lan: true\nbind-address: 192.0.2.77\nsocks-port: 4390%s\n' "$n" > "proxy$n/config.yaml"
        nsenter -t "$peer" -n -- ./bin/meow -d "$PWD/proxy$n" --ext-ctl-unix "$PWD/p$n.sock" >"p$n.log" 2>&1 &
        if [ "$n" = 1 ]; then proxy1=$!; else proxy2=$!; fi
        i=0
        until api "$PWD/p$n.sock" version >/dev/null 2>&1; do
            i=$((i+1)); [ "$i" -lt 50 ] || { tail "p$n.log"; exit 30; }; sleep 0.1
        done
    done
    sed '/^rules:/d' profile.yaml > exits.yaml
    ordinary=$(awk -v id="$other_uid" '$2==id && $1 ~ /^com\.android\.[a-zA-Z0-9_.]+$/ {print $1}' /data/system/packages.list)
    [ -n "$ordinary" ] || exit 38
    cat >> exits.yaml <<EOF
proxies:
  - {name: P1, type: socks5, server: 192.0.2.77, port: 43901, udp: true}
  - {name: P2, type: socks5, server: 192.0.2.77, port: 43902, udp: true}
  - {name: Down, type: socks5, server: 192.0.2.77, port: 43903, udp: true}
proxy-groups:
  - {name: Locked, type: select, proxies: [Pick]}
  - {name: Pick, type: select, proxies: [P1, P2, Down]}
  - {name: Ordinary, type: select, proxies: [DIRECT, P1, P2]}
rules: ['PROCESS-NAME,$ordinary,Ordinary', 'MATCH,DIRECT']
EOF
    printf '{"version":1,"apps":[{"package":"%s","uid":%s,"target":"Locked"}]}\n' "$package" "$selected" > "$MINCLASH_PROTECTION_FILE"
    in_peer ip -4 addr add 1.1.1.1/32 dev lo
    in_peer ip -4 addr add 1.0.0.1/32 dev lo
    in_peer ip -6 addr add 2606:4700:4700::1111/128 dev lo nodad
    nsenter -t "$peer" -n -- ./helpers-dns serve >dns.log 2>&1 &
    witness=$!
    start_fixture exits.yaml
    # Keep DNS up while the IPv4 first hop is missing. The IPv6 SYN must
    # reach the silent peer before a fresh flow proves the IPv4 path.
    in_peer ip6tables -I INPUT -p tcp --dport 43988 -j DROP
    ip -4 route add 192.0.2.77/32 via 198.18.1.2 dev patha
    ip -4 route del default via 198.18.1.2 dev patha metric 100
    ./helpers-dns race old &
    worker=$!
    spins=0
    until in_peer ip6tables -nvxL INPUT | awk '/dpt:43988/ && $1+0>0 {seen=1} END {exit !seen}'; do
        spins=$((spins+1)); [ "$spins" -lt 30 ] || { tail core.log; exit 50; }
        sleep 0.03
    done
    sleep 0.2
    ip -4 route add default via 198.18.1.2 dev patha metric 100
    ./helpers-dns race new
    wait "$worker" || { tail core.log; exit 51; }
    worker=
    ip -4 route del 192.0.2.77/32 via 198.18.1.2 dev patha
    in_peer ip6tables -D INPUT -p tcp --dport 43988 -j DROP
    echo 'PASS: H10-04 pending dual-stack dial recovered after same-endpoint success.'
    counter() {
        api "$PWD/p$1.sock" minclash/statistics | sed -n 's/.*"downloadTotal":\([0-9][0-9]*\).*/\1/p'
    }
    stamp() { read -r tick rest < /proc/uptime; echo "$tick"; }
    choose() {
        local group=${2:-Pick} sent ack
        sent=$(stamp)
        curl -fsS --max-time 3 --unix-socket "$DATA/control.sock" -X PUT -H 'Content-Type: application/json' \
            -d "{\"name\":\"$1\"}" "http://localhost/proxies/$group" >/dev/null
        ack=$(stamp)
        api "$DATA/control.sock" "proxies/$group" | grep -q "\"now\":\"$1\""
        echo "H05 $group=$1 start=$sent ack=$ack confirmed=$(stamp)"
    }
    verify_proxy() {
        local n=$1 other=$((3-$1)) before idle
        before=$(counter "$n")
        idle=$(counter "$other")
        ./helpers-tun uid "${2:-$selected}" proxy || { tail core.log; exit 31; }
        [ "$(counter "$n")" -gt "$before" ] && [ "$(counter "$other")" = "$idle" ] || exit 32
        echo "PASS: H05 verified P$n counter at $(stamp)"
    }
    echo "H06 first DNS start=$(stamp)"
    ./helpers-dns plain first
    echo "H06 first DNS complete=$(stamp)"
    choose P1
    verify_proxy 1
    # Keep the same two TCP sockets open while new flows switch to P2.
    ./helpers-tun held-proxy "$selected" &
    worker=$!
    spins=0
    until [ -f held.ready ]; do
        kill -0 "$worker" || exit 44
        spins=$((spins+1)); [ "$spins" -lt 100 ] || exit 44
        sleep 0.02
    done
    choose P2
    verify_proxy 2
    old_count=$(counter 1)
    new_count=$(counter 2)
    touch held.resume
    wait "$worker"
    worker=
    [ "$(counter 1)" -ge "$((old_count+18))" ] && [ "$(counter 2)" = "$new_count" ] || exit 45
    echo 'PASS: H05 held dual-stack TCP stayed on P1, new flows used P2.'
    choose P1
    ./helpers-tun uid "$other_uid" allow 100
    [ "$(grep -c '^H07 id=10[0-5] path=A' peer.log)" -eq 6 ] || exit 33
    # Number every protected datagram/stream across the route and node changes.
    (
        for seq in 200 210 220 230 240 250 260 270; do
            ./helpers-tun uid "$selected" proxy "$seq" || exit 34
        done
    ) &
    worker=$!
    ip -4 route replace default via 198.18.2.2 dev pathb metric 100
    verify_proxy 1
    echo "H06 second DNS start=$(stamp)"
    ./helpers-dns plain second
    echo "H06 second DNS complete=$(stamp)"
    ip -4 route replace default via 198.18.1.2 dev patha metric 100
    choose P2
    wait "$worker"
    worker=
    verify_proxy 2
    ./helpers-tun uid "$other_uid" allow
    choose P1 Ordinary
    verify_proxy 1 "$other_uid"
    verify_proxy 2
    curl -fsS --max-time 3 --unix-socket "$DATA/control.sock" -X PATCH -H 'Content-Type: application/json' \
        -d '{"mode":"direct"}' http://localhost/configs
    api "$DATA/control.sock" configs | grep -qi '"mode":"direct"'
    verify_proxy 2
    ./helpers-tun uid "$other_uid" allow
    # Cut the selected SOCKS port in the disposable peer while the direct
    # endpoint remains live. Never install these rules on the host.
    for proto in tcp udp; do
        in_peer iptables -I INPUT -p "$proto" --dport 43902 -j REJECT
    done
    ./helpers-tun uid "$selected" deny 310
    ./helpers-tun uid "$other_uid" allow 110
    for proto in tcp udp; do
        in_peer iptables -D INPUT -p "$proto" --dport 43902 -j REJECT
    done
    verify_proxy 2
    choose Down
    ./helpers-tun uid "$selected" deny 300
    ./helpers-tun uid "$other_uid" allow 120
    choose P1
    verify_proxy 1
    [ "$(grep '^H07 id=2.* path=?' peer.log | sort -u | wc -l)" -eq 48 ] || exit 35
    [ "$(grep '^H07 id=1.* path=A' peer.log | sort -u | wc -l)" -eq 18 ] || exit 39
    if grep -E '^H07 id=[23].* path=[AB]' peer.log; then exit 36; fi
    echo 'PASS: H07 protected UID blocked on proxy failure, ordinary UID reachable.'
    # H10-05: change one app's policy while both families have live sockets.
    curl -fsS --max-time 3 --unix-socket "$DATA/control.sock" -X PATCH -H 'Content-Type: application/json' \
        -d '{"mode":"rule"}' http://localhost/configs
    sed "s/PROCESS-NAME,$ordinary,Ordinary/PROCESS-NAME,$ordinary,P2/" exits.yaml > app-edit.yaml
    sed 's/MATCH,DIRECT/MATCH,REJECT/' exits.yaml > fallback-edit.yaml
    held_reload() {
        local uid=$1 profile=$2 expected=$3 spins=0
        rm -f held.ready held.resume
        ./helpers-tun held-proxy "$uid" "$expected" &
        worker=$!
        until [ -f held.ready ]; do
            kill -0 "$worker" || exit 52
            spins=$((spins+1)); [ "$spins" -lt 100 ] || exit 52
            sleep 0.02
        done
        curl -fsS --max-time 3 --unix-socket "$DATA/control.sock" -X PUT -H 'Content-Type: application/json' \
            -d "{\"path\":\"$PWD/$profile\"}" http://localhost/configs
        touch held.resume
        wait "$worker" || { tail core.log; exit 53; }
        worker=
        echo "PASS: H10-05 dual-stack $profile $expected"
    }
    choose P1 Ordinary
    held_reload "$other_uid" exits.yaml keep
    held_reload "$selected" app-edit.yaml keep
    verify_proxy 2 "$other_uid"
    verify_proxy 1
    held_reload "$other_uid" exits.yaml close
    choose P1 Ordinary
    verify_proxy 1 "$other_uid"
    held_reload "$other_uid" fallback-edit.yaml close
    held_reload "$selected" exits.yaml close
    # Reuse the profile directory, TXT question and transaction ID across
    # policy restarts. A plain answer must not satisfy a strict lookup.
    ./helpers-dns plain boundary
    kill "$core"; wait "$core" || :; core=
    clean_routes
    check_routes
    begin_route_session rust
    plain=$(grep -c '^PLAIN ' dns.log)
    printf '{"version":1,"strictDns":true,"dnsProxy":"Locked","apps":[{"package":"%s","uid":%s,"target":"Locked"}]}\n' \
        "$package" "$selected" > "$MINCLASH_PROTECTION_FILE"
    start_fixture exits.yaml
    choose P1
    # The previous session saved Ordinary=P1. Reset only our test group.
    choose DIRECT Ordinary
    verify_proxy 1
    ./helpers-dns refused boundary
    ./helpers-dns refused strict
    grep -q '^TLS ' dns.log
    # Establish working controls on both sides of complete route loss.
    ./helpers-tun uid "$other_uid" allow 400
    ip -4 route del default via 198.18.1.2 dev patha metric 100
    ip -6 route del default via fd73:1::2 dev patha metric 100
    [ -z "$("$SUPERVISOR" --supervisor netlink "$IFACE" "$TABLE")" ] || exit 40
    rust_trial_routes ''
    ./helpers-tun uid "$selected" deny 500
    ./helpers-dns refused noroute
    ip -4 route add default via 198.18.1.2 dev patha metric 100
    ip -6 route add default via fd73:1::2 dev patha metric 100
    # Exercise DNS before a complete supervisor snapshot arrives.
    rust_trial_routes '-4 wlan0 via main'
    ip -6 route get 2001:db8:77::53 | grep -q 'dev minclash0' || exit 46
    ./helpers-dns refused boundary
    rust_trial_routes "$dual"
    ./helpers-tun uid "$selected" proxy 510
    ./helpers-tun uid "$other_uid" allow 410
    # H10-02: the Android default rule can already exist while only
    # IPv6 is usable. Both target families still need an IPv4 hop to P1.
    ip -4 route del default via 198.18.1.2 dev patha metric 100
    ./helpers-tun split -A
    ./helpers-tun uid "$selected" deny 530
    if grep -q '^H07 id=53' peer.log; then exit 49; fi
    ip -4 route add default via 198.18.1.2 dev patha metric 100
    ./helpers-tun uid "$selected" proxy 540
    [ "$(grep '^H07 id=54.* path=?' peer.log | sort -u | wc -l)" -eq 6 ] || exit 48
    # Reverse control: P1 must work for both destinations over IPv4
    # even before the phone has a usable native IPv6 default.
    ip -6 route del default via fd73:1::2 dev patha metric 100
    ./helpers-tun split A-
    verify_proxy 1
    ip -6 route add default via fd73:1::2 dev patha metric 100
    ./helpers-tun split AA
    echo 'PASS: H10-02 IPv4 proxy needs its own family, working DIRECT family stays usable.'
    choose Down
    ./helpers-tun uid "$selected" deny 520
    ./helpers-tun uid "$other_uid" allow 420
    ./helpers-dns refused offline
    choose P2
    verify_proxy 2
    ./helpers-dns refused restored
    [ "$(grep '^H07 id=4.* path=A' peer.log | sort -u | wc -l)" -eq 18 ] || exit 41
    [ "$(grep '^H07 id=51.* path=?' peer.log | sort -u | wc -l)" -eq 6 ] || exit 42
    if grep '^H07 id=5.* path=[AB]' peer.log; then exit 43; fi
    [ "$(grep -c '^PLAIN ' dns.log)" -eq "$plain" ] || exit 37
    echo 'PASS: H07 combined UID protection and strict DNS across full route loss and recovery.'
    echo 'PASS: H06 strict TLS failure and unavailable proxy never reached plain DNS.'
    kill "$core"; wait "$core" || :; core=
    clean_routes
    check_routes
    begin_route_session rust
    printf '{"version":1,"apps":[{"package":"%s","uid":%s,"target":"Locked"}]}\n' "$package" "$selected" > "$MINCLASH_PROTECTION_FILE"
    start_fixture exits.yaml
    ./helpers-dns plain boundary
    [ "$(grep -c '^PLAIN ' dns.log)" -gt "$plain" ] || exit 47
    echo 'PASS: H06 same TXT across plain, strict, partial recovery and plain sessions.'
    exit 0
fi
start_fixture by-package.yaml
# Keep the comparative timing run independent of the new controller extension.
if [ "${CHECK_HANDOFF_ONLY:-0}" != 1 ]; then
    for probe in 'head&method=HEAD' get; do
        curl -fsS --max-time 4 --unix-socket "$DATA/control.sock" \
            "http://localhost/proxies/DIRECT/delay?timeout=3000&expected=204&url=http%3A%2F%2F192.0.2.77%3A43989%2F$probe" |
            grep -q '"delay"' || exit 56
    done
    echo 'PASS: overview HEAD and subsequent ordinary GET reached the requested peer.'
fi
./helpers-tun uid "$selected" deny
./helpers-tun uid "$other_uid" allow
echo 'PASS: PROCESS-NAME rejected only the matched socket owner.'
./helpers-tun baseline || { tail -n 20 core.log; exit 14; }
./helpers-dns || { tail -n 20 core.log; exit 15; }
echo 'PASS: mips MTU 1360 dual-stack TCP/UDP and fake-IP DNS A over both transports.'
if [ -x ./udp-control-load ]; then
    eval "$(sed -n '/^process_stamp()/,/^read_pid()/p' control.sh | sed '$d')"
    BOOT_ID=fixture
    save_pid core "$core"
    for run in idle probes probes idle idle probes; do
        echo "LOAD $run"
        if [ "$run" = probes ]; then
            ./socket-request-bench "$DATA" "$core" paced &
            worker=$!
            sleep 0.1
        fi
        ./udp-control-load "$peer" "$core"
        if [ "$run" = probes ]; then wait "$worker"; worker=; fi
    done
    rm -f "$DATA/core.pid"
    BOOT_ID=test
fi
# Keep the same TUN and peer for all samples. Each run also checks the old
# sockets and withdraws B before the next run opens its connections on A.
round=1
while [ "$round" -le 20 ]; do
    echo "H01-run $round"
    ./helpers-tun roundtrip
    round=$((round + 1))
done
./helpers-tun baseline
if [ "${CHECK_HANDOFF_ONLY:-0}" = 1 ]; then exit 0; fi
eval "$(sed -n '/^publish_direct_network()/,/^}$/p' control.sh)"
mkdir -p "$DATA/rust-trial"
direct_identity=initial direct_seq=0
h03_check() {
    ./helpers-tun split "$1"
    view=$("$SUPERVISOR" --supervisor netlink "$IFACE" "$TABLE")
    [ -n "$view" ] || exit 22
    publish_direct_network "$view"
    key=$DATA/rust-trial/direct-network
    [ -f "$key" ] || exit 23
    case "$1" in
        AA|BB) [ -s "$key" ] || exit 24 ;;
        *) [ ! -s "$key" ] || exit 25 ;;
    esac
    echo "PASS: H03 $1 snapshot and DIRECT identity"
}
h03_route() {
    case "$1:$3" in
        4:a) gw=198.18.1.2 ;; 4:b) gw=198.18.2.2 ;;
        6:a) gw=fd73:1::2 ;; 6:b) gw=fd73:2::2 ;;
    esac
    ip "-$1" route "$2" default via "$gw" dev "path$3" metric 100
}
h03_check AA
for first in 4 6; do
    if [ "$first" = 4 ]; then other=6 split=BA down=B-; else other=4 split=AB down=-B; fi
    h03_route "$first" replace b
    h03_check "$split"
    h03_route "$other" del a
    h03_check "$down"
    h03_route "$other" add b
    h03_check BB
    h03_route 4 replace a
    h03_route 6 replace a
    h03_check AA
done
for family in 4 6; do
    [ "$(grep -c "^H03 intentionally silent IPv$family" peer.log)" -eq 2 ] || exit 26
done
echo 'PASS: H03 UDP silence produced no synthetic errors.'
# CPU ticks belong to the isolated core only. Exclude the test driver, ip
# subprocesses and peer. Check final routing outside the measured windows.
ticks() { awk '{print $14+$15}' "/proc/$core/stat"; }
for window in idle stable switching; do
    before=$(ticks)
    if [ "$window" = idle ]; then
        sleep 4
    else
        ./helpers-tun sample &
        worker=$!
        if [ "$window" = switching ]; then
            sleep 0.3
            for path in b a b a b a b a; do
                h03_route 4 replace "$path"
                h03_route 6 replace "$path"
                sleep 0.25
            done
        fi
        wait "$worker"
        worker=
    fi
    echo "H08 $window core_ticks=$(( $(ticks) - before ))"
done
h03_check AA
kill "$core"; wait "$core" || :; core=
clean_routes
check_routes
sed "s/^rules:.*/rules: ['MATCH,REJECT']/" profile.yaml > reject.yaml
begin_route_session rust
game_compat=1 game_ids=$selected
record_tun_rules game "$game_ids"
game_rules add
nsenter -t "$peer" -n -- ./helpers-dns dns-only >dns.log 2>&1 &
witness=$!
export MINCLASH_GAME_COMPAT=1
start_fixture reject.yaml
./helpers-dns addresses || { cat dns.log; tail -n 12 core.log; exit 17; }
grep -q '^PLAIN ' dns.log
echo 'PASS: game compatibility returned real A and AAAA from local DNS.'
./helpers-tun uid "$selected" allow
./helpers-tun uid "$other_uid" deny
game_rules del
./helpers-tun uid "$selected" deny
echo 'PASS: selected socket UID bypassed TUN, other UID rejected, removal restored rejection.'
