#!/system/bin/sh
set -eu
CONTROL=${1:?Pass the control.sh path}
SUPERVISOR=${2:-${CONTROL%/*}/bin/live-profile}
[ -x "$SUPERVISOR" ] || { echo "Pass the compiled supervisor as the second argument." >&2; exit 1; }
DATA=$(mktemp -d)
trap 'rm -f "$DATA"/*; rmdir "$DATA"' EXIT
BOOT_ID=boot
. "${CONTROL%/*}/runtime.sh"
clock=100
runtime_now() { printf '%s\n' "$clock"; }
# A native result must not run a second wait. Unsupported native reads
# resume the existing helper path with the original deadline.
(
    IP=/system/bin/ip IFACE=minclash0 TABLE=20882 MODDIR=$DATA
    SUPERVISOR=$DATA/waiter
    printf '#!%s\n' "$(if [ -x /system/bin/sh ]; then echo /system/bin/sh; else command -v sh; fi)" > "$SUPERVISOR"
    cat >> "$SUPERVISOR" <<'EOF'
[ "$1:$2:$4:$5" = "--supervisor:await-uplink:106:mobile" ] || exit 99
[ "$3" = "$EXPECTED_DIR" ] || exit 99
exit "$WAITER_RESULT"
EOF
    chmod 700 "$SUPERVISOR"
    enabled() { :; }
    arm_network_wait() { fallback=1; }
    uplink_snapshot() { echo wifi; }
    unset MANAGER
    export WAITER_RESULT EXPECTED_DIR
    EXPECTED_DIR=$MODDIR WAITER_RESULT=0
    native_uplink_wait 106 mobile
    MANAGER=$DATA/manager EXPECTED_DIR=$DATA/manager
    for WAITER_RESULT in 0 2 1; do
        fallback=0 result=0
        wait_retry_uplink 6 mobile || result=$?
        case "$WAITER_RESULT:$result:$fallback" in 0:0:0|2:1:0|1:0:1) ;; *) exit 1 ;; esac
        [ -z "${network_wait_pid:-}" ]
    done
)
# Disable native waiting and force each listener to fail. Use the actual
# supervisor_sleep fallback, advancing a virtual clock from its child.
(
    native_uplink_wait() { return 1; }
    SOCKET_REQUEST="$DATA/unavailable"
    printf '#!%s\nexit 1\n' "$(if [ -x /system/bin/sh ]; then echo /system/bin/sh; else command -v sh; fi)" > "$SOCKET_REQUEST"
    chmod 700 "$SOCKET_REQUEST"
    enabled() { :; }
    runtime_now() { cat "$DATA/tick"; }
    sleep() {
        [ "$1" = 1 ] || exit 1
        tick=$(runtime_now)
        echo "$((tick+1))" > "$DATA/tick"
    }
    uplink_snapshot() {
        tick=$(runtime_now)
        echo "$tick" >> "$DATA/reads"
        case "$scenario:$tick" in
            offline:1) return 0 ;;
            changed:1) echo B ;;
            *) echo A ;;
        esac
    }
    for scenario in changed offline unchanged; do
        echo 0 > "$DATA/tick"
        : > "$DATA/reads"
        result=0
        wait_retry_uplink 3 A || result=$?
        reads=$(tr -d '\n' < "$DATA/reads")
        case "$scenario:$result:$reads" in
            changed:0:01|offline:0:012|unchanged:1:0123) ;;
            *) echo "Unexpected H02 $scenario result=$result reads=$reads"; exit 1 ;;
        esac
        [ -z "$network_wait_pid" ]
        echo "PASS: H02 listener unavailable $scenario snapshots=$reads"
    done
)
# A new uplink interrupts failure backoff on the first usable snapshot.
(
    elapsed="$DATA/retry-waits"
    enabled() { :; }
    sleep() { printf '%s\n' "$1" >> "$elapsed"; }
    uplink_snapshot() {
        case "$(($(wc -l < "$elapsed")))" in
            0) printf 'mobile\n' ;;
            1) : ;;
            *) printf '%s\n' "$restored" ;;
        esac
    }
    for restored in wifi mobile; do
        : > "$elapsed"
        wait_retry_uplink 60 mobile || { echo "Restored $restored uplink did not interrupt retry"; exit 1; }
        [ "$(cat "$elapsed")" = "$(printf '%s\n' 1 1)" ]
    done

    uplink_snapshot() { printf 'mobile\n'; }
    : > "$elapsed"
    if wait_retry_uplink 6 mobile; then echo 'Same uplink interrupted retry'; exit 1; fi
    [ "$(cat "$elapsed")" = "$(printf '%s\n' 1 1 1 1 1 1)" ]

    # Queue an event before the supervisor enters wait, as happens while
    # synchronizing notifications. A failed helper must use the timer instead.
    : > "$elapsed"
    SOCKET_REQUEST="$DATA/watch"
    printf '#!%s\nexit "$WAKE"\n' "$(if [ -x /system/bin/sh ]; then echo /system/bin/sh; else command -v sh; fi)" > "$SOCKET_REQUEST"
    chmod 700 "$SOCKET_REQUEST"
    export WAKE
    for WAKE in 2 3 0 1; do
        arm_network_wait 3000 123
        supervisor_sleep 3
        case "$WAKE" in 2|3) [ "$network_woke" = 1 ] ;; *) [ "$network_woke" = 0 ] ;; esac
        [ -z "$network_wait_pid" ]
    done
    [ "$(cat "$elapsed")" = 3 ] || exit 1

    # Repeated unrelated signals can't exhaust the budget or defer recovery.
    signals=0
    supervisor_sleep() { network_woke=1; signals=$((signals+1)); clock=$((100+signals/3)); }
    arm_network_wait() { :; }
    if wait_retry_uplink 2 mobile; then exit 1; fi
    [ "$signals" = 6 ] || exit 1
)

v4=1 v6=0
tun_ready() { [ "$v4" = 1 ]; }
tun6_ready() { [ "$v6" = 1 ]; }
tun_ready_for_uplink '-4 wlan0 default'
if tun_ready_for_uplink "$(printf '%s\n' '-4 wlan0 default' '-6 wlan0 default')"; then
    echo 'Missing IPv6 TUN route reported ready on a dual-stack uplink'; exit 1
fi
v6=1
tun_ready_for_uplink '-6 wlan0 default'
v4=0
if tun_ready_for_uplink '-6 wlan0 default'; then echo 'Missing IPv4 TUN route reported ready'; exit 1; fi

# Exercise the production supervisor through handoff, offline, recovery, and core exit.
(
    supervisor=$(awk '/^publish_direct_network\(\)/ { copy=1 } /^start\(\)/ { copy=0 } copy' "$CONTROL")
    eval "$supervisor"
    . "${CONTROL%/*}/webrtc.sh"
    : > "$DATA/webrtc-on"
    prepare_webrtc
    [ -z "$MINCLASH_WEBRTC_APPS" ]
    webrtc_status 1 | grep -qx 'webrtc_legacy=1'
    printf '%s\n' org.example.live | set_webrtc_apps
    set_webrtc on
    prepare_webrtc
    printf '%s\n' org.example.other | set_webrtc_apps
    webrtc_status 1 | grep -qx 'webrtc_pending=1'
    if printf '%s\n' 'com.example.*' | set_webrtc_apps; then exit 1; fi
    [ "$(cat "$DATA/webrtc-apps")" = org.example.other ]
    printf '%s\n' org.example.live | set_webrtc_apps
    if webrtc_status 1 | grep -qx 'webrtc_pending=1'; then exit 1; fi
    CORE=mock_core PROFILE=unused SOCKET="$DATA/test.sock" LOG="$DATA/core.log"
    events="$DATA/supervisor-events"
    state= clock=0 launches=0 fast_samples=0
    route_check_failure=0 controller_check_failure=0
    mock_core() { :; }
    fail() { echo "$*" >&2; exit 1; }
    log() { :; }
    trim_log() { :; }
    lock_fd() { :; }
    check_routes() { :; }
    prepare_tether_dns() { :; }
    prepare_forwarding() { :; }
    prepare_keepalive() { :; }
    protection_command() { :; }
    with_hotspot_lock() { :; }
    controller_probe() { [ "$controller_check_failure" = 0 ] || [ "$clock" -lt 4 ]; }
    sync_notification() { :; }
    enabled() { [ "$launches" -lt 3 ]; }
    uplink_snapshot() {
        if [ "$clock" -lt 4 ]; then
            echo mobile
        elif [ "$clock" -ne 7 ]; then
            echo wifi
        fi
    }
    tun_ready_for_uplink() {
        [ "$clock" -ge 1 ] || return 1
        case "$route_check_failure" in
            0) return 0 ;;
            transient)
                if [ "$clock" = 4 ]; then
                    fast_samples=$((fast_samples+1))
                    [ "$fast_samples" -ge 2 ]
                fi ;;
            *) [ "$clock" -lt 4 ] ;;
        esac
    }
    save_pid() {
        if [ "$1" = core ]; then
            [ "$MINCLASH_WEBRTC_APPS" = org.example.live ] || fail 'WebRTC app rule was lost on core startup.'
            webrtc_status 1 | grep -qx 'webrtc_active=1' || fail 'WebRTC session was not reported.'
            launches=$((launches + 1))
            echo "launch $launches" >> "$events"
        fi
    }
    read_pid() { [ "$1" = core ] && [ "$launches" = 1 ] && [ "$clock" -lt 13 ]; }
    stop_core() {
        if [ "$launches" = 1 ]; then echo "stop $state" >> "$events"; fi
    }
    clean_routes() {
        if [ "$launches" = 1 ]; then echo 'clean routes' >> "$events"; fi
    }
    write_state() {
        if [ "$state" != "$1" ]; then
            state=$1
            echo "$state" >> "$events"
        fi
    }
    sleep() {
        echo "sleep $1" >> "$events"
        if [ "$1" != 0.2 ]; then clock=$((clock + $1)); fi
    }
    supervisor_sleep() { sleep "$1"; }

    run_supervisor
    expected='starting
launch 1
sleep 1
running
sleep 3
sleep 3
waiting_network
sleep 3
running
sleep 3
stop running
clean routes
retrying
starting
launch 2
retrying
sleep 1
starting
launch 3'
    actual=$(cat "$events")
    if [ "$actual" != "$expected" ]; then
        printf 'Unexpected supervisor timeline:\n%s\n' "$actual" >&2
        exit 1
    fi
    # Two failed repairs against the same policy restart without a timer.
    : > "$events"
    state= clock=0 launches=0 route_check_failure=1
    uplink_snapshot() { echo mobile; }
    run_supervisor
    expected='starting
launch 1
sleep 1
running
sleep 3
stop running
clean routes
retrying
starting
launch 2
retrying
sleep 1
starting
launch 3'
    actual=$(cat "$events")
    if [ "$actual" != "$expected" ]; then
        printf 'Unexpected route recovery timeline:\n%s\n' "$actual" >&2
        exit 1
    fi
    # A stable changed uplink with two missing route checks rebuilds without a retry delay.
    : > "$events"
    state= clock=0 launches=0 fast_samples=0 route_check_failure=1
    uplink_snapshot() { if [ "$clock" -lt 4 ]; then echo mobile; else echo wifi; fi; }
    run_supervisor
    # The same timeline applies even if the physical uplink changed.
    actual=$(cat "$events")
    if [ "$actual" != "$expected" ]; then
        printf 'Unexpected changed-uplink route recovery timeline:\n%s\n' "$actual" >&2
        exit 1
    fi

    : > "$events"
    state= clock=0 launches=0 fast_samples=0 route_check_failure=transient
    run_supervisor
    [ "$fast_samples" = 2 ] && [ "$(grep -c '^sleep 3$' "$events")" = 4 ] || {
        printf 'A brief route failure caused a restart:\n%s\n' "$(cat "$events")" >&2
        exit 1
    }

    : > "$events"
    state= clock=0 launches=0 fast_samples=0 route_check_failure=transient
    uplink_snapshot() {
        if [ "$clock" -lt 4 ] || { [ "$clock" = 4 ] && [ "$fast_samples" -gt 0 ]; }; then
            echo mobile
        else
            echo wifi
        fi
    }
    run_supervisor
    [ "$fast_samples" = 2 ] && [ "$(grep -c '^sleep 3$' "$events")" = 4 ] || {
        printf 'A changing uplink sample caused a restart:\n%s\n' "$(cat "$events")" >&2
        exit 1
    }

    : > "$events"
    state= clock=0 launches=0 fast_samples=0 route_check_failure=0 controller_check_failure=1
    uplink_snapshot() { echo mobile; }
    run_supervisor
    [ "$(grep -c '^running$' "$events")" = 1 ] || {
        printf 'Unexpected controller recovery timeline:\n%s\n' "$(cat "$events")" >&2
        exit 1
    }
    grep -qx 'sleep 0.2' "$events" && grep -qx 'stop starting' "$events" || {
        echo 'Unresponsive local API did not rebuild the core while the TUN routes remained ready.'
        exit 1
    }

    # Briefly reaching running between consecutive crashes must not reset
    # the delay. After a sustained healthy session the first restart is free.
    (
        launches=0 clock=1 state= checks=0 delays=
        enabled() { [ "$launches" -lt 11 ]; }
        read_pid() { [ "$1" = core ] && [ "$checks" = 0 ]; }
        save_pid() {
            if [ "$1" = core ]; then launches=$((launches+1)); checks=0; fi
        }
        controller_probe() { return 0; }
        supervisor_sleep() {
            clock=$((clock+3))
            if [ "$launches" != 10 ] || [ "$clock" -ge 61 ]; then checks=1; fi
        }
        wait_retry_uplink() { delays="$delays $1"; return 1; }
        run_supervisor
        [ "$delays" = ' 1 2 4 8 16 32 60 60' ] || fail "Unexpected crash backoff:$delays"
    )

    # A live Rust process with no ready TUN falls back once the startup deadline expires.
    : > "$events"
    state= clock=0 launches=0
    MODDIR=$DATA CORE=$DATA/mock-go MINCLASH_TCP_KEEPALIVE=off
    printf '#!%s\nexit 0\n' "$(if [ -x /system/bin/sh ]; then echo /system/bin/sh; else command -v sh; fi)" > "$CORE"
    cp "$CORE" "$MODDIR/rust-trial.sh"
    chmod 700 "$CORE" "$MODDIR/rust-trial.sh"
    rust_trial_allowed() { :; }
    rust_refresh_profile() { :; }
    rust_trial_routes() { return 1; }
    enabled() { [ "$launches" -lt 2 ]; }
    read_pid() { [ "$1" = core ] && [ "$launches" = 1 ]; }
    save_pid() {
        if [ "$1" = daemon ]; then
            printf 'backend %s %s\n' "$3" "$clock" >> "$events"
        else
            launches=$((launches + 1))
        fi
    }
    supervisor_sleep() { [ "$clock" -lt 45 ] || fail 'Rust startup exceeded its deadline.'; sleep "$1"; }
    wait_retry_uplink() { fail 'Go fallback entered retry backoff.'; }
    run_supervisor manual rust-auto
    [ "$(grep '^backend ' "$events")" = "$(printf 'backend rust 0\nbackend go 45')" ]
)

notification_user() { printf '0\n'; }
allowed=1
notification_launch_allowed() { [ "$allowed" = 1 ]; }
notification_launch() { printf '%s\n' "$1" >> "$DATA/launches"; }
printf 'running\n' > "$DATA/state"
sync_notification
[ ! -f "$DATA/launches" ]
: > "$DATA/notification-on"
sync_notification
[ "$(wc -l < "$DATA/launches")" -eq 1 ]
sync_notification
[ "$(wc -l < "$DATA/launches")" -eq 1 ]
clock=$((clock + 61))
notification_heartbeat
sync_notification
[ "$(wc -l < "$DATA/launches")" -eq 1 ]
clock=$((clock + 61))
sync_notification
[ "$(wc -l < "$DATA/launches")" -eq 2 ]
allowed=0
clock=$((clock + 61))
sync_notification
[ "$(wc -l < "$DATA/launches")" -eq 2 ]
allowed=1
printf 'stopped\n' > "$DATA/state"
clock=$((clock + 61))
sync_notification
[ "$(wc -l < "$DATA/launches")" -eq 2 ]
printf 'running\n' > "$DATA/state"
printf 'old-boot 99999\n' > "$DATA/notification-heartbeat"
sync_notification
[ "$(wc -l < "$DATA/launches")" -eq 3 ]
echo 'PASS: in-place handoffs, route recovery, network-aware crash backoff, Rust startup fallback, offline recovery and notification leases.'
