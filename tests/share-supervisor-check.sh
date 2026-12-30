#!/system/bin/sh
# The share supervisor starts, repairs and removes everything by itself, while
# client traffic is running. About 60 seconds.
# Without IPv6 NAT in the kernel, client IPv6 must be rejected instead.
# Run alone under unshare -n -m in a fresh directory with meow,
# libc++_shared.so, live-profile, dual_core_flow and share-lab.sh.
. ./share-lab.sh
fake_settings
echo 0 > settings/global.tether_offload_disabled

mkdir -p module/bin data/share/rust-trial
for name in meow libc++_shared.so live-profile; do ln -s "$PWD/$name" "module/bin/$name"; done
cp share/profile.yaml data/share/rust-trial/profile.yaml
S=$PWD/data/share BOOT=test-boot
if ip6tables -w 2 -t nat -S >/dev/null 2>&1 && [ -n "$(ip6tables -w 2 -t nat -S 2>/dev/null)" ]; then UP=active; else UP=active_ipv4 CLIENT_ENV='env FLOW_IPV4=1'; fi
echo "expecting $UP"
share_cmd() { action=$1; shift; ./live-profile --supervisor share "$action" "$@" "$PWD/data" "$BOOT"; }
get() { share_cmd status | sed -n "s/^share_$1=//p"; }
supervisor() { cut -d' ' -f1 "$S/daemon.pid"; }
bail() {
    { share_cmd status; tail -n 12 "$S/core.log"; ip rule; ip route show table 20883; } >&2 2>/dev/null || :
    fail "$*"
}
cleanup_share() {
    rm -f "$S/on"
    for file in "$S/daemon.pid" "$S/core.pid"; do
        if [ -f "$file" ]; then kill -KILL "$(cut -d' ' -f1 "$file")" 2>/dev/null || :; fi
    done
}
trap 'cleanup_share; cleanup' EXIT
until_is() { # key value tries-of-50ms
    n=0
    while [ "$(get "$1")" != "$2" ]; do
        n=$((n+1)); [ "$n" -lt "$3" ] || bail "$1 is not $2"; sleep 0.05
    done
}
since() { awk -v a="$1" -v b="$(now)" 'BEGIN { printf "%d ms", (b - a) * 1000 }'; }
# Everything the supervisor may leave behind. Counters are not compared.
snapshot() {
    for family in -4 -6; do ip "$family" rule; ip "$family" route show table 20883; done
    for tool in iptables ip6tables; do
        for table in filter nat; do "$tool" -w 2 -t "$table" -S 2>/dev/null || :; done
    done
    ip -o link show dev minclash1 2>/dev/null || :
}
no_rules() {
    if ip rule | grep -Eq '^879[678]:' || ip -6 rule | grep -Eq '^879[678]:'; then bail "$1: takeover rules remain"; fi
}
no_takeover() {
    no_rules "$1"
    if ip link show minclash1 >/dev/null 2>&1; then bail "$1: minclash1 remains"; fi
    [ -z "$(ip route show table 20883)$(ip -6 route show table 20883)" ] || bail "$1: table 20883 is not empty"
    if iptables -w 2 -t nat -S | grep -q MINCLASH; then bail "$1: DNS redirection remains"; fi
}
steady() { # seconds, then the action to run meanwhile
    client_flow "$1" steady > client.log 2>&1 & flow1=$!
    shift; "$@"
    wait "$flow1" || { cat client.log; bail "$* interrupted the client"; }
    flow1=; sed 's/^/  /' client.log
}

echo '== refusals'
for name in hotspot-on hotspot-offload protection-owned; do
    touch "data/$name"
    case "$(./live-profile --supervisor share start "$PWD/module" "$PWD/data" "$BOOT")" in
        'refused '*) ;; *) bail "started next to $name" ;;
    esac
    rm "data/$name"
done
[ ! -e "$S/on" ] || bail 'a refused start left the switch on'
before=$(snapshot)

echo '== on without a hotspot'
start() { ./live-profile --supervisor share start "$PWD/module" "$PWD/data" "$BOOT"; }
[ "$(start)" = started ] || bail 'did not start'
[ "$(start)" = running ] || bail 'a second start did not find the first'
until_is state waiting 40
[ "$(offload)" = '1 false' ] || bail 'acceleration is still on'
[ "$(get core)" = - ] || bail 'a core runs without a hotspot'
no_takeover 'no hotspot'

echo '== hotspot opens'
t=$(now); hotspot
until_is state $UP 160; echo "active after $(since "$t")"
[ "$(get guard)" = ready ] && [ "$(get devices)" = ap0 ] || bail 'blocking is not ready'
iptables -w 2 -S MINCLASH_GUARD_FWD | grep -q -- '-i ap0 -o minclash1 -j RETURN' || bail 'blocking does not allow the share TUN'
iptables -w 2 -t nat -S MINCLASH_DNS | grep -q -- '198.19.0.2' || bail 'wrong DNS target'
a=$(used 2); client_flow 1 steady > client.log 2>&1 || { cat client.log; bail 'no client traffic'; }
[ "$(used 2)" -gt "$a" ] || bail 'client traffic did not use P2'
if [ "$UP" = active_ipv4 ]; then
    u=$(tun_bytes patha)
    if in_client curl -gsS -m 2 'http://[2001:db8:ffff::77]:43891/' > client.log 2>&1; then bail 'client IPv6 was forwarded'; fi
    grep -qi 'timed out' client.log && bail 'client IPv6 was dropped without an answer'
    [ "$(($(tun_bytes patha) - u))" -lt 2000 ] || bail 'client IPv6 left through the uplink'
    echo "client IPv6: $(cat client.log)"
fi

echo '== phone core starts, crashes and goes away; upstream rule flaps; supervisor crashes'
core=$(get core)
events() {
    sleep 0.5; start_phone; phone_rules
    sleep 1; kill -KILL "$phone"; wait "$phone" 2>/dev/null || :; phone=
    sleep 0.5; start_phone
    for family in -4 -6; do ip "$family" rule del pref 21000 iif ap0 lookup main; done
    sleep 3
    [ "$(get state)" = $UP ] || bail 'losing the upstream stopped sharing'
    for family in -4 -6; do ip "$family" rule add pref 21000 iif ap0 lookup main; done
    old=$(supervisor); kill -KILL "$old"; n=0
    until [ "$(supervisor)" != "$old" ] && [ "$(get state)" = $UP ]; do
        n=$((n+1)); [ "$n" -lt 60 ] || bail 'the supervisor was not replaced'; sleep 0.05
    done
    [ "$(start)" = running ] || bail 'a second supervisor was started'
}
steady 9 events
[ "$(get core)" = "$core" ] || bail 'the share core was replaced'
local_flow 1 steady > local.log 2>&1 || { cat local.log; bail 'phone traffic does not work next to the share'; }

echo '== share core crashes'
u=$(tun_bytes patha) t=$(now)
client_flow 4 broken > client.log 2>&1 & flow1=$!
sleep 1; kill -KILL "$core"; t=$(now)
n=0
until next=$(get core); [ "$next" != - ] && [ "$next" != "$core" ] && [ "$(get state)" = $UP ]; do
    n=$((n+1)); [ "$n" -lt 160 ] || bail 'the core did not come back'; sleep 0.05
done
echo "active again after $(since "$t")"
wait "$flow1" || { cat client.log; bail 'control: the crash went unnoticed'; }
flow1=; grep 'ok=' client.log | sed 's/^/  /'
if grep -q 'is not in 198.19' client.log; then bail 'the phone core answered client DNS'; fi
client_flow 1 steady > client.log 2>&1 || { cat client.log; bail 'no recovery after the crash'; }

echo '== damaged rules are repaired'
ip rule del pref 8798 iif ap0 lookup 20883; t=$(now)
n=0; until ip rule | grep -q '^8798:'; do n=$((n+1)); [ "$n" -lt 100 ] || bail 'rule 8798 was not repaired'; sleep 0.05; done
echo "rule repaired after $(since "$t")"

echo '== hotspot closes and opens again'
close() {
    for family in -4 -6; do ip "$family" rule del pref 21000 iif ap0 lookup main; done
    ip link set ap0 down; ip route flush table 97; ip -6 route flush table 97
}
t=$(now); close; until_is state waiting 200; echo "released after $(since "$t")"
grep -a "Share core" "$S/core.log" | tail -n 3
[ "$(get core)" = - ] || bail 'the core outlived the hotspot'
no_takeover 'closed hotspot'
iptables -w 2 -S FORWARD | grep -q MINCLASH_GUARD_FWD || bail 'blocking was dropped with the hotspot'
hotspot; until_is state $UP 160
client_flow 1 steady > client.log 2>&1 || { cat client.log; bail 'no traffic after reopening'; }

echo '== blocking off: a missing core means native sharing'
touch "$S/guard-off"; mv "$S/rust-trial/profile.yaml" "$S/kept.yaml"; kill -KILL "$(get core)"
until_is reason profile 100
[ "$(get guard)" = off ] || bail 'blocking stayed on'
no_takeover 'blocking off'
if iptables -w 2 -S | grep -q MINCLASH; then bail 'filter rules remain without blocking'; fi
rm "$S/guard-off"; mv "$S/kept.yaml" "$S/rust-trial/profile.yaml"
until_is state $UP 200; until_is guard ready 40

echo '== accelerated traffic is not taken over'
rm -f "$S/hotspot-bpf-check"; echo '  mIsBpfEnabled: true' > settings/dump
ip link add poke type dummy; until_is reason bpf 100; no_rules 'accelerated'
rm -f "$S/hotspot-bpf-check"; echo '  mIsBpfEnabled: false' > settings/dump
until_is state $UP 200; ip link del poke

echo '== address collision'
close; until_is state waiting 200
ip addr add 198.19.77.1/24 dev lo
hotspot; until_is reason address 100
[ "$(get core)" = - ] || bail 'started despite an address collision'
ip addr del 198.19.77.1/24 dev lo; until_is state $UP 200

echo '== off'
phone_before=$(ip rule | grep -E '^88'; ip route show table 20882)
t=$(now); [ "$(share_cmd stop)" = off ] || bail 'stop failed'
echo "off after $(since "$t")"
[ "$(get state)" = off ] && [ "$(get enabled)" = 0 ] && [ "$(get core)" = - ] || bail 'not off'
no_takeover off
[ "$(offload)" = '0 null' ] || bail "acceleration was not restored: $(offload)"
[ "$phone_before" = "$(ip rule | grep -E '^88'; ip route show table 20882)" ] || bail 'the phone rules changed'
local_flow 1 steady > local.log 2>&1 || { cat local.log; bail 'phone traffic stopped with the share'; }
mkdir data/phone
firewall() { ./live-profile --supervisor hotspot-firewall "$1" "$PWD/data/phone" "$BOOT" "$2"; }
case "$(firewall install ap0)" in full|ipv4) ;; *) bail 'the phone target cannot install' ;; esac
case "$(firewall ready ap0)" in full|ipv4) ;; *) bail 'the phone target is not ready' ;; esac
[ "$(firewall guard ap0)" = ready ] || bail 'the phone target cannot block'
ip rule | grep -q 'iif minclash0 lookup' && ip rule | grep -q 'iif ap0 lookup 20882' || bail 'wrong phone rules'
iptables -w 2 -t nat -S MINCLASH_DNS | grep -q -- '198.18.0.2' || bail 'wrong phone DNS target'
if iptables -w 2 -S | grep -q minclash1 || ip rule | grep -q 'minclash1\|20883'; then bail 'the phone target uses the share TUN'; fi
firewall clean - >/dev/null && firewall unguard - >/dev/null || bail 'the phone target cannot clean up'
kill "$phone"; wait "$phone" 2>/dev/null || :; phone=
for family in -4 -6; do
    for pref in 8799 8800 8801 8810 21000; do ip "$family" rule del pref "$pref"; done
done
[ "$before" = "$(snapshot)" ] || { snapshot; bail 'something was left behind'; }
[ "$(share_cmd stop)" = off ] || bail 'a second stop failed'
echo 'PASS: the share supervisor follows the hotspot, keeps or restores traffic, and removes all it added'
