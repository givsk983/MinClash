#!/system/bin/sh
# Real packaged executable, private network namespace and disposable profile.
set -eu
umask 077
case "$PWD" in /data/local/tmp/minclash-supervisor.*) ;; *) exit 2 ;; esac
here=$(readlink /proc/self/ns/net)
init=$(readlink /proc/1/ns/net)
case "$here:$init" in net:*:net:*) ;; *) exit 3 ;; esac
[ "$here" != "$init" ] || exit 4
MODDIR=$PWD DATA=$PWD/session BOOT_ID=fixture SUPERVISOR=$PWD/live-profile
SOCKET=$DATA/control.sock LOG=$DATA/core.log
FIRST_RULE=8800 LAST_RULE=8810 TETHER_DNS_RULE=8795 FORWARD_RULE=8799
IP=/system/bin/ip SOCKET_REQUEST=$PWD/bin/socket-request IFACE=minclash0 TABLE=20882
. ./runtime.sh
. ./keepalive.sh
eval "$(sed -n '/^api()/,/^}/p' control.sh)"
eval "$(sed -n '/^owned_priorities()/,/^stop_core()/p' control.sh | sed '$d')"
eval "$(sed -n '/^tun_ready()/,/^uplink_routes()/p' control.sh | sed '$d')"
with_hotspot_lock() { :; }
. ./module-trial.sh
eval "$(sed -n '/^write_state()/,/^owned_priorities()/p' control.sh | sed '$d')"
eval "$(sed -n '/^stop_core()/,/^api()/p' control.sh | sed '$d')"
eval "$(sed -n '/^controller_probe()/,/^tun_ready()/p' control.sh | sed '$d')"
eval "$(sed -n '/^uplink_routes()/,/^wait_boot_uplink()/p' control.sh | sed '$d')"
eval "$(sed -n '/^status_processes()/,/^}/p' control.sh)"
eval "$(sed -n '/^run_supervisor()/,/^start()/p' control.sh | sed '$d')"
log() { echo "$*"; }
fail() { echo "$*" >&2; exit 1; }
if [ "$1" != run-resident ]; then
    [ "$here" != "$3" ] || exit 5
    for family in -4 -6; do
        routes=$("$IP" "$family" route show table all) || exit 12
        [ -z "$routes" ] || exit 13
    done
    mkdir "$DATA" "$DATA/rust-trial"
    trap 'stop_core || :' EXIT
    "$IP" link set lo up
    cat > "$DATA/rust-trial/profile.yaml" <<'YAML'
allow-lan: false
mode: rule
# The core must own DNS (module trial). Answer locally; never reach the network.
dns: {enable: true, enhanced-mode: redir-host, default-nameserver: ['rcode://refused'], nameserver: ['rcode://refused']}
ipv6: true
tun:
  enable: true
  device: minclash0
  mtu: 1500
  auto-route: true
  auto-detect-interface: true
  auto-redirect: false
  strict-route: true
  inet6-address: ['fdfe:dcba:9876::1/126']
  iproute2-table-index: 20882
  iproute2-rule-index: 8800
  dns-hijack: ['any:53', 'tcp://any:53']
rules: ['MATCH,REJECT']
YAML
    : > "$DATA/webrtc-active-apps"
    printf 'Global\r\n' > "$DATA/mode"
    set_keepalive balanced
    "$SUPERVISOR" --supervisor launch "${TEST_SHELL:-/system/bin/toybox}" "$0" manual rust ||
        { tail -n 25 "$LOG"; exit 6; }
    [ "$(cat "$DATA/state")" = stopped ] && [ ! -e "$DATA/core.pid" ] &&
        [ ! -e "$DATA/controller-ready" ] && [ ! -e "$SOCKET" ] || exit 7
    [ "$(sort -u "$DATA/verified" | wc -l)" -eq 2 ] || { tail -n 25 "$LOG"; exit 8; }
    check_routes || exit 11
    echo 'PASS: real meow TUN, offline controller, state transitions, stale marker, timeout, mode switch, crash and mode restoration, graceful shutdown and cleanup.'
    exit
fi
# No Android service calls, firewall writes, or routing on the host.
controller_probe() { fail 'Unexpected shell probe'; }
apply_mode() { fail 'Unexpected shell mode request'; }
verify_mode() {
    local response
    response=$(printf 'GET /configs HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n' |
        api) || exit 14
    printf '%s\n' "$response" | grep -Eiq '"mode"[[:space:]]*:[[:space:]]*"'"$1"'"' ||
        { echo "Expected $1"; exit 15; }
}
has_timeout() { return 0; }
run_with_timeout() { /system/bin/timeout "$@"; }
for fn in lock_fd prepare_webrtc \
    rust_refresh_profile publish_direct_network trim_log; do
    eval "$fn() { :; }"
done
protection_has_state() { return 1; }

MINCLASH_TCP_KEEPALIVE= MINCLASH_WEBRTC_APPS= count=0
deadline=$(( $(runtime_now) + 18 ))
enabled() { [ "$count" -lt 2 ] && [ "$(runtime_now)" -lt "$deadline" ]; }
sync_notification() {
    [ "$resident_active:$shell_child" = 1:0 ] || exit 9
    [ "$(read_pid core)" = "$child" ] && [ "$(readlink "/proc/$child/exe")" = "$PWD/bin/meow" ] || exit 10
    local summary
    summary=$("$SUPERVISOR" --supervisor app-status "$DATA" "$BOOT_ID" -)
    case "$summary" in
        "waiting_network rust $BOOT_ID:$child:"*" 1 0 off none") ;;
        *) echo "$summary"; exit 16 ;;
    esac
    if [ "$count" = 0 ]; then
        [ "$(cat "$DATA/keepalive-active")" = "balanced 1" ] || exit 29
        verify_mode global
        # A stale marker cannot authorize writes to a replacement process.
        original=$(cat "$DATA/controller-ready")
        echo stale > "$DATA/controller-ready"
        if "$SUPERVISOR" --supervisor switch-mode "$DATA" "$BOOT_ID" rule; then exit 21; fi
        [ "$(tr -d '\r' < "$DATA/mode")" = Global ] || exit 22
        printf '%s' "$original" > "$DATA/controller-ready"
        # Pause only the verified private test process. The GET deadline
        # must fire while the controller is unable to read its socket.
        before=$(runtime_now)
        kill -STOP "$child"
        result=$(/system/bin/timeout 4 "$SUPERVISOR" --supervisor controller "$DATA" "$BOOT_ID" "$child" 1) || result=error
        kill -CONT "$child"
        elapsed=$(( $(runtime_now) - before ))
        [ "$result" = controller ] && [ "$elapsed" -ge 1 ] && [ "$elapsed" -le 3 ] || exit 23
        set_mode rule
        verify_mode rule
        set_mode direct
        verify_mode direct
        [ "$(cat "$DATA/mode")" = direct ] || exit 17
        if "$SUPERVISOR" --supervisor switch-mode "$DATA" "$BOOT_ID" invalid; then exit 18; fi
        [ "$("$SUPERVISOR" --supervisor controller "$DATA" stale "$child" 0)" = controller ] || exit 19
    else
        verify_mode direct
        if [ -x ./bench ]; then
            # Each benchmark worker starts a fresh session. Skip first-probe
            # mode replay so all three clients issue exactly the same GET.
            mv "$DATA/mode" "$DATA/bench-mode"
            /system/bin/timeout 60 ./bench "$DATA" "$child" || exit 28
            mv "$DATA/bench-mode" "$DATA/mode"
        fi
        # Exercise the one-shot path with a synthetic uplink sample. No
        # interface on the phone is touched by these state transitions.
        "$SUPERVISOR" --supervisor report "$DATA" "$BOOT_ID" "$child" ok online >/dev/null
        status_processes status
        [ "$state:$controller_ready:$hotspot_enabled:$hotspot_value" = running:1:0:off ] || exit 24
        "$SUPERVISOR" --supervisor report "$DATA" "$BOOT_ID" "$child" controller online >/dev/null
        status_processes status
        [ "$state:$controller_ready" = starting:0 ] || exit 25
        if "$SUPERVISOR" --supervisor switch-mode "$DATA" "$BOOT_ID" global; then exit 26; fi
        "$SUPERVISOR" --supervisor report "$DATA" "$BOOT_ID" "$child" ok offline >/dev/null
        status_processes status
        [ "$state:$controller_ready" = waiting_network:1 ] || exit 27
        [ "$("$SUPERVISOR" --supervisor controller "$DATA" "$BOOT_ID" "$child" 1)" = ok ] || exit 20
    fi
    echo "$child" >> "$DATA/verified"
    count=$((count+1))
    if [ "$count" = 1 ]; then kill -KILL "$child"; fi
}
run_supervisor manual rust 1
