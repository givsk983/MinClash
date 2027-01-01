#!/system/bin/sh
# Ordinary shell only, in a directory containing the extracted test files.
set -eu
DATA=$(mktemp -d "$PWD/status.XXXXXXXX")
trap 'rm -f "$DATA"/daemon.pid "$DATA"/core.pid "$DATA"/state "$DATA"/hotspot-owned "$DATA"/ops; rmdir "$DATA"' EXIT
BOOT_ID=test
eval "$(sed -n '/^process_stamp()/,/^owned_priorities()/p' control.sh | sed '$d')"
eval "$(sed -n '/^status_processes()/,/^}/p' control.sh)"
compare() {
    SUPERVISOR=./live-profile
    got=$("$SUPERVISOR" --supervisor process-status "$DATA" "$BOOT_ID")
    [ "$got" = "$1" ] || { echo "unexpected status $got"; exit 1; }
    for SUPERVISOR in ./live-profile ./absent; do
        status_processes
        [ "$state $status_backend $core_session" = "$1" ] || exit 1
    done
}
compare 'stopped - -'
echo test > "$DATA/hotspot-owned"
compare 'orphaned - -'
echo old > "$DATA/hotspot-owned"
save_pid daemon "$$" rust
compare 'starting rust -'
echo running > "$DATA/state"
save_pid core "$$"
session="test:$$:$(process_stamp "$$")"
compare "running rust $session"
echo "$$ 1 old rust" > "$DATA/daemon.pid"
compare "orphaned - $session"
echo "$$ 1 test" > "$DATA/core.pid"
compare 'stopped - -'
# A record written before the backend field existed belongs to the Rust core.
printf '%s %s %s\n' "$$" "$(process_stamp "$$")" "$BOOT_ID" > "$DATA/daemon.pid"
echo waiting_network > "$DATA/state"
compare 'waiting_network rust -'
echo 'PASS: Rust and fallback status agree on PID reuse, backend, session, boot, ownership and offline.'
. ./runtime.sh
. ./module-trial.sh
IP=mock_ip TABLE=20882 IFACE=minclash0 FIRST_RULE=8800 LAST_RULE=8810
mock_ip() {
    case "$*" in
        '-o link show dev minclash0') echo '<UP>' ;;
        -[46]' rule show') printf '%s\n' "$rows" ;;
        -[46]' rule add '*) echo "$1 $5" >> "$DATA/ops" ;;
        -[46]' route show table 20882') echo 'default dev minclash0' ;;
        *) exit 1 ;;
    esac
}
for rows in '' '8800: vendor' '8801: existing
8810: existing' '8800: jump
8801: capture
8810: nop'; do
    for SUPERVISOR in ./live-profile ./absent; do
        : > "$DATA/ops"
        rust_trial_routes '-4 wlan0
-6 wlan0'
        if [ "$SUPERVISOR" = ./live-profile ]; then
            expected=$(cat "$DATA/ops")
            if [ -z "$rows" ]; then
                [ "$expected" = '-4 8810
-4 8800
-4 8801
-6 8810
-6 8800
-6 8801' ] || exit 1
            fi
        else
            [ "$expected" = "$(cat "$DATA/ops")" ] || exit 1
        fi
    done
done
plan=$(printf '%s\n' '8801: from all iif lo uidrange 10236-10236 goto 8810' |
    ./live-profile --supervisor missing-rules 8810 8800 8802 '10361 10236')
[ "$plan" = 111:10 ]
echo 'PASS: native and fallback TUN repairs issue identical ordered writes.'
