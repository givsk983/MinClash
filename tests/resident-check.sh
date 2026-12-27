#!/system/bin/sh
# Run in an isolated working directory with both helpers and runtime/control.sh.
# This test reads routes but never installs a module or changes any network.
set -eu
if [ "$1" = start ]; then
    exec ./live-profile --supervisor launch "${TEST_SHELL:-/system/bin/toybox}" "$0" manual rust
fi
[ "$1" = run-resident ] && [ "$2" = manual ] && [ "$3" = rust ] || exit 1
. ./runtime.sh
eval "$(sed -n '/^uplink_routes()/,/^wait_boot_uplink()/p' control.sh | sed '$d')"
log() { echo "$*"; }
child=$$ started=$(runtime_now) delay=0 SUPERVISOR=./live-profile IFACE=minclash0 TABLE=20882
IP=/system/bin/ip resident_active=1
DATA=$(mktemp -d "$PWD/pid.XXXXXXXX")
trap 'rm -f "$DATA"/*; rmdir "$DATA"' EXIT
BOOT_ID=test
eval "$(sed -n '/^process_stamp()/,/^read_pid()/p' control.sh | sed '$d')"
printf '%s 0 old\n' "$child" > "$DATA/core.pid"
if resident_begin || [ "$resident_reply" != gone ]; then exit 8; fi
save_pid core "$child"
resident_begin
[ "$tun_verified" = 0 ]
[ "$uplink" = "$(uplink_snapshot)" ] || exit 2
if [ "${TEST_BASELINE:-0}" != 1 ]; then
    resident_request hotspot offline
    [ "$resident_reply" = 'clean waiting_network no_uplink4' ]
    resident_request hotspot-publish off none
    [ "$resident_reply" = published ]
    [ "$(cat "$DATA/hotspot-report")" = "$BOOT_ID 0 off none" ]
    : > "$DATA/notification-on"
    echo running > "$DATA/state"
    resident_request notification
    [ "$resident_reply" = notify ]
    resident_request notification
    [ "$resident_reply" = hold ]
    rm -f "$DATA/notification-attempt"
    notification_heartbeat
    resident_request notification
    [ "$resident_reply" = hold ]
    dd if=/dev/zero of="$DATA/core.log" bs=1024 count=513 2>/dev/null
    printf tail >> "$DATA/core.log"
    exec 7>> "$DATA/core.log"
fi
resident_request observe ok
case "$resident_reply" in "healthy 0 1 "*" 0 ok") ;; *) exit 5 ;; esac
resident_pause
if [ "${TEST_BASELINE:-0}" != 1 ]; then
    [ "$(wc -c < "$DATA/previous.log")" -eq 131072 ]
    [ "$(tail -c 4 "$DATA/previous.log")" = tail ]
    [ ! -s "$DATA/core.log" ]
    printf next >&7
    exec 7>&-
    [ "$(cat "$DATA/core.log")" = next ]
    echo 'PASS: hotspot decision, notification lease, heartbeat and rotation with open appender.'
fi
resident_begin
echo "Second pass native TUN confirmation: $tun_verified"
resident_request observe controller
[ "$resident_reply" = "recheck 0 1 - 1 controller" ]
resident_pause
resident_begin
resident_request observe controller
[ "$resident_reply" = "rebuild 0 1 - 2 controller" ]
resident_request cancel
[ "$resident_reply" = idle ]
started=$(( $(runtime_now) - 46 ))
if [ "$started" -ge 0 ]; then
    delay=4
    resident_begin
    resident_request observe route
    [ "$resident_reply" = "timeout 4 0 - 1 route" ]
    resident_request cancel
    [ "$resident_reply" = idle ]
fi
started=$(runtime_now)
resident_begin
resident_request cancel
[ "$resident_reply" = idle ]
echo 'PASS: resident snapshots, healthy wait, short recheck, rebuild and cancellation.'
# An invalid frame closes only our private worker. The shell must survive
# the disconnect and still be able to obtain a one-shot snapshot.
if resident_request invalid; then exit 3; fi
[ "$resident_active" = 0 ]
if resident_begin; then exit 4; fi
uplink_snapshot >/dev/null
echo 'PASS: worker disconnect yielded to the per-pass supervisor.'
(
    backend=rust was_ready=1 age=0 game_compat=0 game_ids= FIRST_RULE=8800 LAST_RULE=8810
    tun_verified=1
    verified_tun_pass
    if age=1 verified_tun_pass || game_compat=1 verified_tun_pass ||
       was_ready=0 verified_tun_pass || RUST_V6_CLEANUP_PENDING=1 verified_tun_pass ||
       tun_verified=0 verified_tun_pass || LAST_RULE=8900 verified_tun_pass; then exit 7; fi
)
echo 'PASS: recovery and nonstandard routing always require fresh TUN checks.'
