#!/system/bin/sh
# Run only as a child of unshare -n. Never enter an existing namespace.
set -eu
CONTROL=$1 SUPERVISOR=$2 outer=$3
case "$PWD" in /data/local/tmp/minclash-supervisor.*) ;; *) exit 2 ;; esac
here=$(/system/bin/readlink /proc/self/ns/net)
init=$(/system/bin/readlink /proc/1/ns/net)
case "$here:$outer:$init" in net:*:net:*:net:*) ;; *) exit 3 ;; esac
[ "$here" != "$outer" ] && [ "$here" != "$init" ] || exit 4
# Require a pristine routing environment, not just a different namespace ID.
IP=/system/bin/ip
for family in -4 -6; do
    existing=$("$IP" "$family" route show table all) || exit 5
    [ -z "$existing" ] || exit 5
    existing=$("$IP" "$family" rule show) || exit 6
    if printf '%s\n' "$existing" | grep -Ev '^(0|32766|32767):[[:space:]]+from all lookup (local|main|default)[[:space:]]*$'; then
        exit 6
    fi
done
echo 'PASS: fresh net namespace distinct from both parent and init, empty routing tables.'
if [ "$CONTROL" = run-resident ]; then
    . ./runtime.sh
    eval "$(sed -n '/^process_stamp()/,/^read_pid()/p' control.sh | sed '$d')"
    eval "$(sed -n '/^uplink_routes()/,/^wait_boot_uplink()/p' control.sh | sed '$d')"
    DATA=$(mktemp -d "$PWD/watch.XXXXXXXX")
    sleep 20 5>&- &
    child=$!
    trap 'if [ -n "$child" ]; then kill "$child" || :; fi; rm -f "$DATA/core.pid"; rmdir "$DATA"' EXIT
    BOOT_ID=test IFACE=minclash0 TABLE=20882 resident_active=1 started=$(runtime_now) delay=0
    save_pid core "$child"
    resident_begin
    resident_request observe ok
    resident_pause
    for action in add del; do
        resident_begin
        if [ "$action" = add ]; then
            # An event during sampling must survive until observe.
            "$IP" -4 rule add pref 12000 lookup 12000
            resident_request observe ok
        else
            resident_request observe ok
            "$IP" -4 rule del pref 12000 lookup 12000
        fi
        IFS= read -r -t 1 reply <&5 && [ "$reply" = wake ] || exit 31
    done
    resident_begin
    resident_request observe ok
    if "$SUPERVISOR" --supervisor stop-core "$child" "$DATA" wrong-boot; then exit 33; fi
    kill -0 "$child"
    [ "$("$SUPERVISOR" --supervisor wifi-handoff "$child" "$DATA" "$BOOT_ID")" = checked ]
    [ "$("$SUPERVISOR" --supervisor stop-core "$child" "$DATA" "$BOOT_ID")" = stopped ]
    wait "$child" || :
    child=
    IFS= read -r -t 1 reply <&5 && [ "$reply" = wake ] || exit 32
    resident_request cancel
    [ "$resident_reply" = idle ]
    echo 'PASS: native rule events and core exit wake a healthy resident before its timer.'
    exit 0
fi
"$SUPERVISOR" --supervisor launch "${TEST_SHELL:-/system/bin/toybox}" "$0" "$SUPERVISOR" "$outer"
DATA=$(mktemp -d "$PWD/ns.XXXXXXXX")
trap 'rm -f "$DATA"/*; rmdir "$DATA"' EXIT
MODDIR=${CONTROL%/*}
IFACE=minclash0 TABLE=20882 BOOT_ID=fixture FIRST_RULE=8800 LAST_RULE=8810
TETHER_DNS_RULE=8795 FORWARD_RULE=8799
. "$MODDIR/runtime.sh"
. "$MODDIR/hotspot.sh"
. "$MODDIR/../experiments/rust-core/module-trial.sh"
eval "$(awk '/^owned_priorities\(\)/ {copy=1} /^stop_core\(\)/ {copy=0} copy' "$CONTROL")"
log() { echo "$*"; }
wait_lock_fd() { [ "$1" = 6 ]; }
game_ids= game_compat=0
for family in -4 -6; do
    if "$SUPERVISOR" --supervisor policy "$family" rule del pref 8801; then exit 38; fi
    for slot in 8796 8797 8798; do
        dev=ap_test lookup=97
        if [ "$slot" = 8796 ]; then dev=$IFACE; fi
        if [ "$slot" = 8798 ]; then lookup=$TABLE; fi
        for op in add del; do
            [ "$("$SUPERVISOR" --supervisor policy "$family" rule "$op" pref "$slot" iif "$dev" lookup "$lookup")" = applied ] || exit 39
        done
    done
    "$IP" "$family" rule add pref 8801 iif lo uidrange 10001-10001 lookup "$TABLE"
    if policy_rule "$family" rule del pref 8801 iif lo lookup "$TABLE"; then exit 40; fi
    "$IP" "$family" rule show | grep -q '^8801:.*uidrange 10001-10001'
    "$IP" "$family" rule del pref 8801 iif lo uidrange 10001-10001 lookup "$TABLE"
done
echo 'PASS: native hotspot rules, rejected broad deletes and preserved extra UID selectors.'
# Real netfilter operations only in this disposable network namespace.
# No settings, Binder, tethering service or physical interface is used.
"$IP" link add "$IFACE" type dummy
"$IP" link set "$IFACE" up
"$IP" link add ap_test type dummy
"$IP" link set ap_test up
"$IP" -4 addr add 192.0.2.1/24 dev ap_test
"$IP" -6 addr add 2001:db8:10::1/64 dev ap_test nodad
"$IP" -4 route add 192.0.2.0/24 dev ap_test table 97
"$IP" -6 route add 2001:db8:10::/64 dev ap_test table 97
# Check the native path directly so the Shell fallback cannot mask a failure.
until_time=$(( $(runtime_now) + 5 ))
"$SUPERVISOR" --supervisor await-uplink "$DATA" "$until_time" '' &
waiter=$!
sleep 0.2
"$IP" -4 route add default dev ap_test table 123
wait "$waiter" || exit 53
view=$("$SUPERVISOR" --supervisor netlink "$IFACE" "$TABLE")
[ -n "$view" ] || exit 54
if "$SUPERVISOR" --supervisor await-uplink "$DATA" "$(runtime_now)" "$view"; then
    exit 55
else
    [ "$?" = 2 ] || exit 56
fi
"$IP" -4 route del default dev ap_test table 123
touch "$DATA/disable"
if "$SUPERVISOR" --supervisor await-uplink "$DATA" boot ''; then
    exit 57
else
    [ "$?" = 2 ] || exit 58
fi
rm "$DATA/disable"
echo 'PASS: native uplink wait, unchanged snapshot deadline and boot cancellation.'
"$IP" -4 rule add pref 21000 iif ap_test lookup 123
[ "$(hotspot_interfaces)" = ap_test ] || exit 51
"$IP" -4 rule del pref 21000 iif ap_test lookup 123
[ -z "$(hotspot_interfaces)" ] || exit 52
hotspot_iptables -4 -t filter -N "$HOTSPOT_FWD"
if prepare_hotspot ap_test; then exit 44; fi
[ ! -e "$DATA/hotspot-owned" ]
hotspot_iptables -4 -t filter -X "$HOTSPOT_FWD"
prepare_hotspot ap_test || { echo 'Hotspot installation failed'; exit 48; }
mode=$(cat "$DATA/hotspot-ipv6-mode")
[ "$(hotspot_firewall ready ap_test)" = "$mode" ] || { echo 'Hotspot verification failed'; exit 49; }
hotspot_iptables -4 -t nat -S "$HOTSPOT_DNS" | grep -q 'dport 53.*DNAT'
hotspot_iptables -4 -t filter -S "$HOTSPOT_FWD" | grep -q 'ap_test.*minclash0.*ACCEPT'
hotspot_iptables -4 -t filter -I FORWARD 1 -i ap_test -j RETURN
[ "$(hotspot_firewall ready ap_test)" = changed ] || exit 45
clean_hotspot || { echo 'Hotspot cleanup failed'; exit 50; }
hotspot_iptables -4 -t filter -S FORWARD | grep -q 'ap_test.*RETURN'
hotspot_iptables -4 -t filter -D FORWARD -i ap_test -j RETURN
for family in -4 -6; do
    if hotspot_iptables "$family" -t filter -S | grep -q MINCLASH; then exit 46; fi
    if hotspot_iptables "$family" -t nat -S 2>/dev/null | grep -q MINCLASH; then exit 47; fi
done
"$IP" link del ap_test
"$IP" link del "$IFACE"
echo "PASS: private namespace hotspot firewall ($mode), DNAT, hook order, collision and teardown."
check_routes
begin_route_session rust
prepare_tether_dns && prepare_forwarding || exit 7
"$IP" link add "$IFACE" type dummy
"$IP" link set dev "$IFACE" up
if "$SUPERVISOR" --supervisor tun-route -4 add "$IFACE" main; then exit 34; fi
[ "$("$SUPERVISOR" --supervisor tun-route -4 add "$IFACE" "$TABLE")" = applied ]
if "$SUPERVISOR" --supervisor tun-route -4 add "$IFACE" "$TABLE"; then exit 35; fi
echo 'PASS: pidfd stop, stale boot refusal, offline handoff, exclusive TUN default and table guard.'
dual='-4 test4 - 100
-6 test6 - 101'
rust_trial_routes "$dual"
for family in -4 -6; do
    "$IP" "$family" rule show | grep -q '^8801:.*iif lo lookup 20882'
    "$IP" "$family" route show table "$TABLE" | grep -q '^default dev minclash0'
done
# Real kernel loss and restoration, without linking any physical network.
"$IP" -6 rule del pref 8801 iif lo lookup "$TABLE"
rust_trial_routes '-4 test4 - 100'
"$IP" -4 route show table "$TABLE" | grep -q '^default dev minclash0'
if "$IP" -6 route show table "$TABLE" 2>/dev/null | grep -q '^default'; then exit 8; fi
rust_trial_routes "$dual"
"$IP" -6 rule show | grep -q '^8801:.*iif lo lookup 20882'
"$IP" -6 route show table "$TABLE" | grep -q '^default dev minclash0'
echo 'PASS: kernel policy install, IPv4 preservation and IPv6 restoration using a dummy link.'
"$IP" link del "$IFACE"
clean_routes
check_routes
echo 'PASS: real exact inverse operations and zero reserved priorities after teardown.'
begin_route_session rust
game_compat=1 game_ids='10361 10236'
record_tun_rules game "$game_ids"
game_rules add
"$IP" link add "$IFACE" type dummy
"$IP" link set dev "$IFACE" up
rust_trial_routes "$dual"
"$IP" -6 rule show | grep -q '^8802:.*iif lo lookup 20882'
"$IP" link del "$IFACE"
"$IP" -4 rule add pref 8802 lookup 7777
if clean_routes; then exit 9; fi
"$IP" -4 rule show | grep -q '^8802:.*lookup 7777'
[ -f "$DATA/routes-intent" ]
"$IP" -4 rule del pref 8802 lookup 7777
clean_routes
check_routes
echo 'PASS: UID rules, same-priority foreign lookup retained and cleanup retry.'

# No test-only fallback to the individual writer. Exercise the full
# authorized limit, a missing exemption and an interrupted batch.
(
    policy_rule() { echo 'Unexpected single-rule fallback' >&2; exit 41; }
    begin_route_session rust
    game_ids=$(awk 'BEGIN {for (i=0; i<128; i++) printf "%s%d", (i?" ":""), 10127-i}')
    record_tun_rules game "$game_ids"
    game_rules add
    for family in -4 -6; do
        [ "$("$IP" "$family" rule show | grep -c '^8801:.*uidrange')" = 128 ]
    done
    "$IP" -6 rule del pref 8801 iif lo uidrange 10075-10075 goto 8810
    "$IP" link add "$IFACE" type dummy
    "$IP" link set dev "$IFACE" up
    rust_trial_routes "$dual"
    [ "$("$IP" -6 rule show | grep -c '^8801:.*uidrange')" = 128 ]
    "$IP" link del "$IFACE"
    clean_routes
    check_routes
    echo 'PASS: 128 UIDs in both families, selective IPv6 repair and journal batch cleanup.'
    begin_route_session rust
    game_ids='10361 10236 10237'
    record_tun_rules game "$game_ids"
    "$IP" -4 rule add pref 8801 iif lo uidrange 10236-10236 goto 8810
    if game_rules add; then exit 42; fi
    rules=$("$IP" -4 rule show)
    [ "$(printf '%s\n' "$rules" | grep -c '^8801:')" = 2 ]
    printf '%s\n' "$rules" | grep -q 'uidrange 10361-10361'
    if "$IP" -6 rule show | grep -q '^8801:'; then exit 43; fi
    "$IP" -4 rule del pref 8801 iif lo uidrange 10236-10236 goto 8810
    clean_routes
    check_routes
    echo 'PASS: partial batch stopped on conflict without replay; absent entries safely skipped.'
)

eval "$(sed -n '/^process_stamp()/,/^owned_priorities()/p' control.sh | sed '$d')"
eval "$(sed -n '/^stop_core()/,/^api()/p' control.sh | sed '$d')"
SOCKET=$DATA/test.sock
(
    trap '' TERM
    : > "$DATA/ignoring"
    exec /system/bin/sleep 30
) &
child=$!
trap 'if [ -n "$child" ]; then kill -KILL "$child" || :; fi; rm -f "$DATA"/*; rmdir "$DATA"' EXIT
while [ ! -e "$DATA/ignoring" ]; do kill -0 "$child"; sleep 0.05; done
save_pid core "$child"
: > "$DATA/controller-ready"
stop_core > "$DATA/stop-log"
child=
grep -q 'Sent SIGKILL' "$DATA/stop-log"
[ ! -e "$DATA/core.pid" ] && [ ! -e "$DATA/controller-ready" ] || exit 37
echo 'PASS: bounded pidfd escalation and shell cleanup of an unresponsive mock core.'

if [ -x ./handoff-fixture ]; then
    "$IP" link set lo up
    for dev in wlan0 rmnet0; do
        "$IP" link add "$dev" type dummy
        "$IP" link set "$dev" up
    done
    "$IP" addr add 192.0.2.1/24 dev rmnet0
    "$IP" -6 addr add 2001:db8:1::1/64 dev rmnet0 nodad
    "$IP" addr add 198.51.100.1/24 dev wlan0
    "$IP" -4 route add default dev wlan0
    mkfifo "$DATA/trigger"
    exec 7<>"$DATA/trigger"
    ./handoff-fixture <&7 > "$DATA/ready" &
    child=$!
    trap 'if [ -n "$child" ]; then kill "$child" || :; fi; rm -f "$DATA"/*; rmdir "$DATA"' EXIT
    count=0
    until grep -qs ready "$DATA/ready"; do
        count=$((count+1))
        [ "$count" -lt 80 ] || exit 36
        sleep 0.05
    done
    save_pid core "$child"
    [ "$("$SUPERVISOR" --supervisor wifi-handoff "$child" "$DATA" "$BOOT_ID")" = checked ]
    echo x >&7
    wait "$child"
    child=
    echo 'PASS: only marked cellular IPv4 closed. IPv6, Wi-Fi and unmarked TCP survived.'
fi
