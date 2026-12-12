#!/system/bin/sh
set -eu
CONTROL=${1:?Pass the control.sh path}
DATA=$(mktemp -d)
trap 'rm -f "$DATA"/*; rmdir "$DATA"' EXIT
BOOT_ID=boot
. "${CONTROL%/*}/runtime.sh"
clock=100
runtime_now() { printf '%s\n' "$clock"; }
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
    supervisor=$(awk '/^run_supervisor\(\)/ { copy=1 } /^start\(\)/ { copy=0 } copy' "$CONTROL")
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
            transient) [ "$clock" -ne 4 ] || [ "$fast_samples" -gt 0 ] ;;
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
        if [ "$1" = 0.25 ]; then
            fast_samples=$((fast_samples + 1))
        else
            clock=$((clock + $1))
        fi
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
sleep 1
sleep 1
sleep 1
starting
launch 2
retrying
sleep 1
sleep 1
sleep 1
sleep 1
sleep 1
sleep 1
starting
launch 3'
    actual=$(cat "$events")
    if [ "$actual" != "$expected" ]; then
        printf 'Unexpected supervisor timeline:\n%s\n' "$actual" >&2
        exit 1
    fi
    # A required route that is still missing on the next check causes a rebuild.
    : > "$events"
    state= clock=0 launches=0 route_check_failure=1
    uplink_snapshot() { echo mobile; }
    run_supervisor
    expected='starting
launch 1
sleep 1
running
sleep 3
starting
sleep 3
stop starting
clean routes
retrying
sleep 1
sleep 1
sleep 1
starting
launch 2
retrying
sleep 1
sleep 1
sleep 1
sleep 1
sleep 1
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
    expected='starting
launch 1
sleep 1
running
sleep 3
sleep 0.25
starting
stop starting
clean routes
launch 2
retrying
sleep 1
sleep 1
sleep 1
starting
launch 3'
    actual=$(cat "$events")
    if [ "$actual" != "$expected" ]; then
        printf 'Unexpected changed-uplink route recovery timeline:\n%s\n' "$actual" >&2
        exit 1
    fi

    : > "$events"
    state= clock=0 launches=0 fast_samples=0 route_check_failure=transient
    run_supervisor
    [ "$fast_samples" = 1 ] && grep -qx 'stop running' "$events" || {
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
    [ "$fast_samples" = 1 ] && grep -qx 'stop running' "$events" || {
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
    [ "$(grep -c '^stop starting$' "$events")" -ge 1 ] || {
        echo 'Unresponsive local API did not rebuild the core while the TUN routes remained ready.'
        exit 1
    }

    # A live Rust process with no ready TUN falls back once the startup deadline expires.
    : > "$events"
    state= clock=0 launches=0
    MODDIR=$DATA CORE=$DATA/mock-go MINCLASH_TCP_KEEPALIVE=off
    printf '#!%s\nexit 0\n' "$(command -v sh)" > "$CORE"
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
