#!/bin/sh
set -eu
CONTROL=${1:?Pass the control.sh path}
DATA=$(mktemp -d)
trap 'rm -f "$DATA"/*; rmdir "$DATA"' EXIT
. "${CONTROL%/*}/protection.sh"
events="$DATA/events"
running=1
failure=
read_pid() { [ "$running" = 1 ]; }
protection_command() {
    echo "$1" >> "$events"
    # Vendor jumps landing during boot activation fail it a few times (P09).
    if [ "$1" = activate ] && [ -s "$DATA/flaky" ]; then
        left=$(cat "$DATA/flaky")
        echo $((left - 1)) > "$DATA/flaky"
        if [ "$left" -gt 0 ]; then echo 'protection firewall has lost priority or is held' >&2; return 1; fi
    fi
    [ "$1" != "$failure" ] || { echo "$1 failed" >&2; return 1; }
}
stop() { echo stop >> "$events"; }
start() { echo start >> "$events"; }
fail() { echo "$*" >&2; exit 1; }
log() { echo "$*" >> "$DATA/log"; }
sleep() { echo sleep >> "$events"; }
expect() { actual=$(tr '\n' ' ' < "$events"); [ "$actual" = "$1" ] || { echo "Unexpected lifecycle: $actual"; exit 1; }; : > "$events"; }
set_protection set
expect 'stage stop activate start '
failure=stage
if (set_protection set) 2>/dev/null; then echo 'Stage failure accepted'; exit 1; fi
expect 'stage '
failure=activate
if (set_protection set) 2>/dev/null; then echo 'Partial activation accepted'; exit 1; fi
expect 'stage stop activate '
failure=
set_protection off
expect 'stop disable start '
running=0
set_protection set
expect 'stage stop activate '
: > "$DATA/hotspot-on"
if (set_protection set) 2>/dev/null; then echo 'Hotspot conflict accepted'; exit 1; fi
expect ''
rm "$DATA/hotspot-on"
boot_protection
expect 'hold activate '
[ ! -e "$DATA/log" ] || { echo 'A clean boot activation logged a retry'; exit 1; }
echo 2 > "$DATA/flaky"
boot_protection
expect 'hold activate sleep hold activate sleep hold activate '
[ "$(grep -c 'Retrying the application protection at boot (attempt [12]): protection firewall has lost priority or is held' "$DATA/log")" = 2 ] &&
    grep -qx 'Restored the application protection at boot on attempt 3.' "$DATA/log" || { cat "$DATA/log"; exit 1; }
rm "$DATA/flaky" "$DATA/log"
for failure in hold activate; do
    if error=$(boot_protection 2>&1); then echo "Persistent $failure failure accepted"; exit 1; fi
    [ "$error" = "$failure failed" ] || { echo "Boot hid the error: $error"; exit 1; }
    if [ "$failure" = hold ]; then attempt='hold '; else attempt='hold activate '; fi
    expected=$attempt
    for _ in 2 3 4 5 6 7 8 9 10; do expected="${expected}sleep $attempt"; done
    expect "$expected"
    [ "$(grep -c '^Retrying the application protection at boot' "$DATA/log")" = 9 ] &&
        grep -qx "Could not restore the application protection at boot: $failure failed" "$DATA/log" || { cat "$DATA/log"; exit 1; }
    rm "$DATA/log"
done
failure=
echo 'PASS: block before stop, activation before restart, failures retain blocks, explicit recovery, hotspot conflict and bounded boot retries.'
