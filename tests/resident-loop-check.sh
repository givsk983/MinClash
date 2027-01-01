#!/system/bin/sh
# Temporary directory only. Exercise the production loop with a local mock
# process and stubbed state transitions. No privileged commands or TUN.
set -eu
case "$PWD" in /data/local/tmp/minclash-supervisor.*) ;; *) exit 2 ;; esac
if [ "$1" = start ]; then
    DATA=$(mktemp -d "$PWD/loop.XXXXXXXX")
    export DATA
    trap 'rm -f "$DATA"/daemon.lock "$DATA"/controller-ready "$DATA"/routes-owned "$DATA"/routes-intent "$DATA"/routes-journaled "$DATA"/events "$DATA"/core.log "$DATA/core.pid" "$DATA/rust-trial.sh"; rmdir "$DATA"' EXIT
    # Stand-in core: the launcher must not leak the worker channel.
    printf '#!%s\n[ ! -e /proc/self/fd/5 ] || exit 1\nexec sleep 12\n' "$(if [ -x /system/bin/sh ]; then echo /system/bin/sh; else command -v sh; fi)" > "$DATA/rust-trial.sh"
    chmod 700 "$DATA/rust-trial.sh"
    eval "$(sed -n '/^process_stamp()/,/^owned_priorities()/p' control.sh | sed '$d')"
    eval "$(sed -n '/^await_supervisor()/,/^stop()/p' control.sh | sed '$d')"
    SUPERVISOR=./live-profile BOOT_ID=test
    fail() { echo "$*" >&2; exit 1; }
    log() { echo "$*"; }
    (sleep 0.1; exit 1) &
    short=$!
    [ "$("$SUPERVISOR" --supervisor await-daemon "$short" "$DATA" "$BOOT_ID")" = gone ]
    wait "$short" || :
    for scenario in disconnect resume restart stop; do
        : > "$DATA/events"
        ./live-profile --supervisor launch "${TEST_SHELL:-/system/bin/toybox}" "$0" "$scenario" rust &
        daemon=$!
        await_supervisor "$daemon"
        [ "$(read_pid daemon)" = "$daemon" ]
        [ "$("$SUPERVISOR" --supervisor await-daemon "$daemon" "$DATA" "$BOOT_ID")" = ready ]
        if [ "$scenario" = stop ]; then
            count=0
            until grep -q '^probe 1 1$' "$DATA/events"; do
                count=$((count + 1))
                [ "$count" -lt 80 ] || exit 1
                sleep 0.05
            done
            sleep 0.1
            if "$SUPERVISOR" --supervisor stop-daemon "$daemon" "$DATA" stale; then exit 6; fi
            kill -0 "$daemon"
            stop_supervisor "$daemon"
        fi
        wait "$daemon" || { cat "$DATA/events"; exit 1; }
        grep -qx "daemon $daemon" "$DATA/events"
        grep -qx 'probe 1 1' "$DATA/events"
        [ "$(tail -n1 "$DATA/events")" = stopped ]
        if [ "$scenario" = restart ]; then
            grep -qx 'probe 4 1' "$DATA/events"
            grep -qx retrying "$DATA/events"
            [ "$(grep -c '^core ' "$DATA/events")" = 2 ]
            [ "$(grep -c '^retired ' "$DATA/events")" = 2 ]
        else
            [ "$(grep -c '^core ' "$DATA/events")" = 1 ]
        fi
        if [ "$scenario" = disconnect ]; then
            grep -qx 'probe 2 0' "$DATA/events"
        elif [ "$scenario" = resume ]; then
            grep -qx 'probe 3 0' "$DATA/events"
            grep -q 'Rebuilding.*controller' "$DATA/events"
        fi
        if command -v flock >/dev/null; then
            (exec 8>"$DATA/daemon.lock"; flock -n 8 8>&8)
        fi
        echo "PASS: $scenario, stable daemon PID, no overlapping cores and cleanup."
    done
    exit
fi

[ "$1" = run-resident ] && [ "$3" = rust ] || exit 1
scenario=$2
. ./runtime.sh
eval "$(sed -n '/^uplink_routes()/,/^wait_boot_uplink()/p' control.sh | sed '$d')"
eval "$(sed -n '/^run_supervisor()/,/^start()/p' control.sh | sed '$d')"
eval "$(sed -n '/^process_stamp()/,/^save_pid()/p' control.sh | sed '$d')"
SUPERVISOR=./live-profile SOCKET_REQUEST=./socket-request IP=/system/bin/ip
BOOT_ID=test IFACE=minclash0 TABLE=20882 FIRST_RULE=8800 LAST_RULE=8810 LOG=$DATA/core.log
MODDIR=$DATA PROFILE=unused SOCKET=unused probes=0 core=
MINCLASH_TCP_KEEPALIVE=off MINCLASH_WEBRTC_APPS=
event() { echo "$*" >> "$DATA/events"; }
log() { event "$@"; }
fail() { event "$@"; exit 1; }
write_state() { event "$1"; }
enabled() {
    if [ "$scenario" = restart ]; then [ "$probes" -lt 4 ]; return; fi
    if [ "$scenario" = resume ]; then [ "$probes" -lt 3 ]; else [ "$probes" -lt 2 ]; fi
}
read_pid() { [ "$1" = core ] && [ -n "$core" ] && kill -0 "$core"; }
save_pid() {
    event "$1 $2"
    if [ "$1" = daemon ]; then
        printf '%s %s %s %s\n' "$2" "$(process_stamp "$2")" "$BOOT_ID" "$3" > "$DATA/daemon.pid.new"
        mv "$DATA/daemon.pid.new" "$DATA/daemon.pid"
    fi
    if [ "$1" = core ]; then
        [ -z "$core" ] || exit 7
        core=$2
        printf '%s %s %s\n' "$core" "$(process_stamp "$core")" "$BOOT_ID" > "$DATA/core.pid"
    fi
}
stop_core() {
    if [ -n "$core" ]; then
        kill "$core" 2>/dev/null || :
        wait "$core" 2>/dev/null || :
        event "retired $core"
        core=
    fi
}
lock_fd() { if command -v flock >/dev/null; then flock -n 8 8>&8; fi; }
for fn in clean_routes check_routes prepare_tether_dns prepare_forwarding prepare_keepalive \
    prepare_webrtc ensure_tun_routes protection_command with_hotspot_lock sync_notification trim_log \
    rust_trial_allowed rust_refresh_profile publish_direct_network protection_has_state; do
    eval "$fn() { :; }"
done
controller_probe() {
    probes=$((probes+1))
    event "probe $probes $resident_active"
    if [ "$scenario" = disconnect ] && [ "$probes" = 1 ]; then
        # Lose the worker after arming, before the first healthy reply.
        printf 'invalid\n' >&5
        sleep 0.1
    fi
    if [ "$scenario" = resume ] && [ "$probes" -gt 1 ]; then return 1; fi
    if [ "$scenario" = restart ] && [ "$probes" -ge 2 ] && [ "$probes" -le 3 ]; then return 1; fi
    return 0
}
supervisor_sleep() { :; }
trim_log() {
    if [ "$scenario" = resume ] && [ "$probes" = 2 ]; then
        # Disconnect after the first failure has been acknowledged.
        [ "$age" = 1 ] && [ "$last_failure" = controller ] || exit 5
        exec 5>&-
    fi
}
run_supervisor manual rust 1
