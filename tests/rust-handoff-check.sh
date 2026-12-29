#!/system/bin/sh
# Run the real Rust routing and supervisor loops against a simulated dual-stack TUN.
set -eu
CONTROL=${1:?Pass the control.sh path}
SUPERVISOR=${2:-${CONTROL%/*}/bin/live-profile}
[ -x "$SUPERVISOR" ] || { echo "Pass the compiled supervisor as the second argument." >&2; exit 1; }
DATA=$(mktemp -d)
mkdir "$DATA/rust-trial"
SOCKET_REQUEST=true
trap 'rm -f "$DATA/rust-trial/direct-network"; rmdir "$DATA/rust-trial"; rm -f "$DATA"/*; rmdir "$DATA"' EXIT
MODDIR=$DATA LOG=$DATA/log SOCKET=$DATA/socket BOOT_ID=boot
IFACE=minclash0 TABLE=20882 FIRST_RULE=8800 LAST_RULE=8810 IP=mock_ip
MINCLASH_TCP_KEEPALIVE=off MINCLASH_WEBRTC_APPS=
. "${CONTROL%/*}/runtime.sh"
. "${CONTROL%/*}/../experiments/rust-core/module-trial.sh"
eval "$(awk '/^tun_ready\(\)/ || /^publish_direct_network\(\)/ {copy=1}
    /^uplink_routes\(\)/ || /^start\(\)/ {copy=0} copy' "$CONTROL")"

printf '#!%s\nexit 0\n' "$(command -v sh)" > "$MODDIR/rust-trial.sh"
chmod 700 "$MODDIR/rust-trial.sh"
fail() { echo "$*" >&2; exit 1; }
log() { echo "$*" >> "$LOG"; }
for fn in lock_fd stop_core clean_routes check_routes rust_trial_allowed rust_refresh_profile \
    prepare_tether_dns prepare_forwarding prepare_keepalive prepare_webrtc trim_log; do
    eval "$fn() { :; }"
done
runtime_now() { echo "$clock"; }
enabled() { [ "$clock" -lt 18 ] && [ "$launches" -lt 2 ]; }
read_pid() { [ "$1" = core ]; }
save_pid() { if [ "$1" = core ]; then launches=$((launches + 1)); fi; }
write_state() { state=$1; }
protection_has_state() { return 0; }
protection_command() { [ "$1" = mark ] && marks=$((marks + 1)); }
with_hotspot_lock() { hotspots=$((hotspots + 1)); }
sync_notification() { notifications=$((notifications + 1)); }
controller_probe() {
    probes=$((probes + 1))
    if [ "$scenario" = busy ] && [ "$probes" = 2 ]; then return 1; fi
    [ "$scenario" != controller ] || [ "$clock" = 0 ]
}
wait_retry_uplink() { fail 'Unexpected crash backoff'; }
supervisor_sleep() {
    if [ "$scenario" = busy ] || [ "$scenario" = v6late ]; then
        if [ "$1" = 0.2 ]; then
            [ "$short" = 0 ] || fail 'Repeated transient wait'
            short=1
            return
        fi
    fi
    if [ "$scenario" = controller ] && [ "$clock" = 3 ]; then
        [ "$1" = 0.2 ] || fail 'Slow controller recheck'
        [ "$state" = starting ] && [ ! -f "$DATA/controller-ready" ] ||
            fail 'Controller failure left the core marked ready'
        clock=6
        return
    fi
    [ "$1" = 3 ] && [ "$state" = running ] && [ -f "$DATA/controller-ready" ] ||
        fail "Lost healthy TUN at t=$clock"
    clock=$((clock + 3))
}
sleep() { fail "Unexpected fixed wait: $1"; }

uplink_snapshot() {
    echo '-4 wlan0 default'
    if [ "$clock" = 0 ] || [ "$clock" = 15 ]; then echo '-6 wlan0 default'; fi
}
mock_ip() {
    case "$*" in
        '-o addr show dev wlan0 scope global') echo '2: wlan0 inet 10.0.0.2/24' ;;
        '-o link show dev minclash0')
            if [ "$scenario" = down ] && [ "$clock" -gt 0 ]; then echo '<DOWN>'; else echo '<UP>'; fi ;;
        'link show dev minclash0') return 0 ;;
        -[46]' rule show')
            printf '%s\n' '8800: from all fwmark 0x1000000/0x1000000 goto 8810' \
                '8801: from all iif lo lookup 20882' '8810: from all nop' ;;
        '-4 route show table 20882') echo 'default dev minclash0' ;;
        '-6 route show table 20882')
            echo '2001:db8::/64 dev other0'
            if [ "$v6" = 1 ]; then echo 'default dev minclash0 metric 1024'; fi ;;
        '-6 route del default dev minclash0 table 20882')
            [ "$v6" = 1 ] || fail 'Unrelated IPv6 route triggered deletion'
            deletes=$((deletes + 1))
            [ "$clock" -ge 9 ] || return 1
            v6=0 ;;
        '-6 route replace default dev minclash0 table 20882')
            [ "$clock" = 15 ] || fail 'IPv6 restored without an uplink'
            if [ "$scenario" = v6late ] && [ "$short" = 0 ]; then return 1; fi
            v6=1 ;;
        *) fail "Unexpected ip command: $*" ;;
    esac
}

# Exercise the shell path independently of native Netlink.
(
    scenario=offline clock=10 deletes=0 v6=1
    rust_trial_routes ''
    [ "$v6:$deletes" = 1:0 ] || fail 'Lost IPv6 capture while offline'
    rust_trial_routes '-4 wlan0 default'
    [ "$v6:$deletes" = 1:0 ] || fail 'Lost IPv6 capture during partial Wi-Fi recovery'
    rust_trial_routes '-4 wlan0 default'
    [ "$v6:$deletes" = 1:0 ] || fail 'Repeated event removed IPv6 during recovery'
    clock=11
    rust_trial_routes '-4 wlan0 default'
    [ "$v6:$deletes" = 1:0 ] || fail 'Rounded uptime ended recovery too early'
    clock=12
    rust_trial_routes '-4 wlan0 default'
    [ "$v6:$deletes" = 0:1 ] || fail 'IPv4-only cleanup was skipped'
    rust_trial_routes ''
    [ "$v6:$deletes" = 0:1 ] || fail 'Offline created an IPv6 route'
    rust_trial_routes '-4 wlan0 default'
    [ "$v6:$deletes" = 0:1 ] || fail 'Partial recovery invented IPv6'
    clock=15
    rust_trial_routes '-4 wlan0 default
-6 wlan0 default'
    [ "$v6" = 1 ] || fail 'Dual stack did not restore immediately'
    rust_trial_routes ''
    rust_trial_routes '-4 wlan0 default'
    rust_trial_routes '-4 wlan0 default
-6 wlan0 default'
    rust_trial_routes '-4 wlan0 default'
    [ "$v6:$deletes" = 0:2 ] || fail 'Confirmed dual stack left a stale recovery window'
)
run_case() (
    scenario=$1
    : > "$LOG"
    clock=0 launches=0 probes=0 marks=0 hotspots=0 notifications=0 deletes=0 v6=1 short=0
    run_supervisor manual rust
    if [ "$scenario" = cleanup ]; then
        [ "$launches" = 1 ] && [ "$marks" = 1 ] ||
            fail 'Optional cleanup interrupted the healthy session'
        [ "$probes" = 6 ] && [ "$hotspots" = 6 ] && [ "$notifications" = 6 ] ||
            fail 'Missed health checks or synchronization'
        [ "$deletes" = 3 ] && [ "$v6" = 1 ] || fail 'IPv6 cleanup or immediate restoration failed'
        [ "$(grep -c 'inactive IPv6 TUN route' "$LOG")" = 1 ] || fail 'Expected one cleanup warning'
    elif [ "$scenario" = busy ] || [ "$scenario" = v6late ]; then
        [ "$launches" = 1 ] && [ "$short" = 1 ] && [ "$v6" = 1 ] && [ "$state" = running ] ||
            fail "Transient $scenario failure interrupted a working connection"
    elif [ "$scenario" = controller ]; then
        [ "$launches" = 2 ] && [ "$deletes" = 2 ] && [ "$probes" = 3 ] ||
            fail 'Pending cleanup masked a failed controller'
    else
        # A stale lookup rule and default route alone cannot prove that a DOWN link recovered.
        [ "$launches" = 2 ] && [ "$probes" = 1 ] ||
            fail 'A required Rust route failure was ignored'
    fi
)
(
    direct_identity=initial direct_seq=0
    file=$DATA/rust-trial/direct-network
    shared='-4 wlan0 via main
-6 wlan0 via main'
    publish_direct_network "$shared"
    first=$(cat "$file")
    [ -n "$first" ] || fail 'No shared default generation'
    publish_direct_network "$shared"
    [ "$first" = "$(cat "$file")" ] || fail 'Unchanged default reset'
    publish_direct_network '-4 wlan0 via main
-6 rmnet0 via cell'
    [ ! -s "$file" ] || fail 'Standby mixed into shared default'
    publish_direct_network "$shared"
    [ "$first" != "$(cat "$file")" ] || fail 'ABA reused a generation'
    publish_direct_network "$shared
-4 rmnet0 via cell"
    [ ! -s "$file" ] || fail 'Ambiguous default accepted'
)
run_case cleanup
run_case controller
run_case busy
run_case v6late
run_case down
echo 'PASS: Rust IPv6 cleanup retries, healthy IPv4, dual-stack restoration, controller and link failures.'
