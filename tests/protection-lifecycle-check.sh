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
race_error='protection firewall has lost priority or is held'
protection_command() {
    echo "$1" >> "$events"
    # The helper prints nothing useful on stdout; it must not reach callers.
    if [ -e "$DATA/noisy" ]; then echo "$1 stdout"; fi
    # Vendor jumps landing during activation fail it a few times (P09).
    # Attempts run in $(...), so the count of lost races lives in a file.
    if [ "$1" = activate ] && [ -s "$DATA/race" ] && [ "$(cat "$DATA/race")" -gt 0 ]; then
        echo $(($(cat "$DATA/race") - 1)) > "$DATA/race"
        printf 'iptables: chain pushed down\n%s\n' "$race_error" >&2
        return 1
    fi
    [ "$1" != "$failure" ] || { printf '%s failed: application UID changed\nreselect it\n' "$1" >&2; return 1; }
}
stop() { echo stop >> "$events"; }
start() { echo start >> "$events"; }
fail() { echo "$*" >&2; exit 1; }
log() { echo "$*" >> "$DATA/log"; }
sleep() { echo "sleep $*" >> "$events"; }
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
: > "$DATA/noisy"
out=$(restore_protection)
[ -z "$out" ] || { echo "Helper stdout leaked: $out"; exit 1; }
expect 'hold activate '
[ ! -e "$DATA/log" ] || { echo 'A clean activation logged a retry'; exit 1; }
echo 2 > "$DATA/race"
out=$(restore_protection)
[ -z "$out" ] || { echo "Helper stdout leaked: $out"; exit 1; }
expect 'hold activate hold sleep 1 hold activate hold sleep 1 hold activate '
[ "$(grep -c '^Retrying the application protection (attempt [12]): iptables: chain pushed down$' "$DATA/log")" = 2 ] &&
    grep -qx 'Restored the application protection on attempt 3.' "$DATA/log" || { cat "$DATA/log"; exit 1; }
rm "$DATA/log"
for race_error in 'protection HOLD must precede activation' 'unexpected protection firewall rules'; do
    echo 1 > "$DATA/race"
    restore_protection >/dev/null
    expect 'hold activate hold sleep 1 hold activate '
    rm "$DATA/log"
done
race_error='protection firewall has lost priority or is held'
# A race that never ends gives up after 10 attempts and leaves HOLD on top.
echo 20 > "$DATA/race"
if error=$(restore_protection 2>&1 >/dev/null); then echo 'An endless race was accepted'; exit 1; fi
[ "$error" = "$(printf 'iptables: chain pushed down\n%s' "$race_error")" ] || { echo "The race error was lost: $error"; exit 1; }
expected=
for _ in 1 2 3 4 5 6 7 8 9; do expected="${expected}hold activate hold sleep 1 "; done
expect "${expected}hold activate hold "
[ "$(grep -c '^Retrying the application protection' "$DATA/log")" = 9 ] &&
    grep -qx 'Could not restore the application protection: iptables: chain pushed down' "$DATA/log" || { cat "$DATA/log"; exit 1; }
rm "$DATA/log"
echo 0 > "$DATA/race"
# Anything else needs the user: one attempt, no wait, the whole error kept.
for failure in hold activate; do
    if error=$(restore_protection 2>&1 >/dev/null); then echo "$failure failure accepted"; exit 1; fi
    [ "$error" = "$(printf '%s failed: application UID changed\nreselect it' "$failure")" ] || { echo "The error was lost: $error"; exit 1; }
    if [ "$failure" = hold ]; then expect 'hold '; else expect 'hold activate '; fi
    grep -qx "Could not restore the application protection: $failure failed: application UID changed" "$DATA/log" &&
        ! grep -q '^Retrying' "$DATA/log" || { cat "$DATA/log"; exit 1; }
    rm "$DATA/log"
done
failure=
rm "$DATA/noisy"

# start() uses the same restore unless the caller already restored it; the
# first boot after flashing a package starts through it (P09 review).
eval "$(awk '/^start\(\) \{/ { copy=1 } copy { print } copy && /^}$/ { exit }' "$CONTROL" | grep -v '/dev/tun')"
enabled() { :; }
PROFILE=$DATA/profile IP=/bin/sh
echo profile > "$PROFILE"
rust_trial_allowed() { echo trial >> "$events"; return 1; }
echo 1 > "$DATA/race"
if (start manual) 2>/dev/null; then echo 'start went past the stub'; exit 1; fi
expect 'hold activate hold sleep 1 hold activate trial '
rm "$DATA/log"
echo 0 > "$DATA/race"
if (start boot prepared) 2>/dev/null; then echo 'start went past the stub'; exit 1; fi
expect 'trial '
failure=activate
if error=$( (start manual) 2>&1); then echo 'start accepted a failed activation'; exit 1; fi
expect 'hold activate '
case "$error" in *'reselect it'*'无法建立完整防泄漏保护'*) ;; *) echo "start hid the error: $error"; exit 1 ;; esac
failure=
echo 'PASS: block before stop, activation before restart, failures retain blocks, explicit recovery, hotspot conflict, race-only bounded retries and start.'
