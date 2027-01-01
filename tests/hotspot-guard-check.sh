#!/bin/sh
# Lifecycle of the hotspot blocking rules in the packaged scripts. The native
# firewall is replaced by a recorder. Nothing outside DATA is touched.
#   sh tests/hotspot-guard-check.sh module/control.sh
set -eu
CONTROL=$1
MODDIR=${CONTROL%/*}
DATA=$(mktemp -d)
trap 'rm -rf "$DATA"' EXIT
BOOT_ID=fixture IP=/system/bin/ip IFACE=minclash0 TABLE=20882
PROFILE=$DATA/profile SOCKET=$DATA/sock SOCKET_REQUEST=$DATA/missing SUPERVISOR=/bin/sh
. "$MODDIR/runtime.sh"
. "$MODDIR/hotspot.sh"
dispatch=$(sed -n '/^status_processes()/,$p' "$CONTROL")
clock=100 links=ap0 guard_reply=ready takeover_fails=0 busy=0
fail() { echo "fail: $*" >> "$DATA/calls"; exit 1; }
log() { echo "log" >> "$DATA/calls"; }
read_pid() { return 1; }
enabled() { :; }
start() { echo start >> "$DATA/calls"; }
tun_ready() { return 1; }
tun6_ready() { return 1; }
protection_available() { return 1; }
protection_command() { :; }
restore_reply=0
restore_protection() { echo restore >> "$DATA/calls"; return "$restore_reply"; }
webrtc_status() { :; }
keepalive_status() { :; }
status_processes() { state=stopped core_session=- status_backend=- hotspot_enabled= sent= received= controller_ready=; }
lock_fd() { [ "$1" = 9 ]; }
wait_lock_fd() { echo "wait $*" >> "$DATA/locks"; [ "$busy" = 0 ]; }
hotspot_preflight() { :; }
hotspot_offload() { :; }
hotspot_ensure_offload() { bpf_state=false; }
hotspot_bpf_ready() { :; }
restore_hotspot_offload() { :; }
hotspot_now() { echo "$clock"; }
hotspot_publish() { echo "$1" > "$DATA/hotspot-state"; }
hotspot_plan() { # The real table is covered by Rust tests.
    case "$1" in
        disabled) step=restore target=off ;; offline) step=clean target=waiting_network ;;
        empty) step=clean target=waiting ;; enabled) step=keep target=waiting ;; changed) step=repair target=waiting ;;
        ipv4) step=keep target=active_ipv4 ;; *) step=keep target=error ;;
    esac; cause=none
}
hotspot_firewall() {
    case "$1" in scan|counters) ;; *) echo "$1 $(printf '%s' "$2" | tr '\n' ,)" >> "$DATA/calls" ;; esac
    case "$1" in
        scan) printf '%s' "$links" ;;
        guard)
            [ "$guard_reply" != error ] || return 1
            [ "$2" = - ] || printf '%s\n' "$2" > "$DATA/hotspot-guard-interfaces"
            echo "$BOOT_ID $guard_reply" > "$DATA/hotspot-guard-state"; echo "$guard_reply" ;;
        unguard) rm -f "$DATA/hotspot-guard-interfaces" "$DATA/hotspot-guard-state" ;;
        ready) if [ -f "$DATA/hotspot-owned" ]; then echo ipv4; else echo changed; fi ;;
        install) echo "$BOOT_ID" > "$DATA/hotspot-owned"; echo ipv4 ;;
        clean) [ "$takeover_fails" = 0 ] || return 1; rm -f "$DATA/hotspot-owned" ;;
    esac
}
call() ( eval "$dispatch" )
calls() { tr '\n' ';' < "$DATA/calls"; : > "$DATA/calls"; }
expect() { got=$(calls); [ "$got" = "$1" ] || { echo "line $2: expected '$1', got '$got'"; exit 1; }; }
status() { view=$(call status); printf '%s\n' "$view" | grep -qx "hotspot_guard=$1" &&
    printf '%s\n' "$view" | grep -qx "hotspot_guard_state=$2" || { echo "line $3: wrong status"; printf '%s\n' "$view"; exit 1; }; }
: > "$DATA/calls"

# Off by default. Existing sharing behavior issues no guard call at all.
call hotspot-on; sync_hotspot '-4 wlan0'
expect 'ready ap0;install ap0;' "${LINENO:-?}"
status 0 off "${LINENO:-?}"

# Enabling while sharing is active covers the current downstream at once.
call hotspot-guard-on; expect 'guard ap0;' "${LINENO:-?}"
status 1 ready "${LINENO:-?}"

# The guard is confirmed before a new takeover and rechecked every 15 seconds.
rm "$DATA/hotspot-owned"
sync_hotspot '-4 wlan0'; expect 'guard -;guard ap0;ready ap0;install ap0;' "${LINENO:-?}"
clock=105; sync_hotspot '-4 wlan0'; expect 'ready ap0;' "${LINENO:-?}"
links='ap0
rndis0'
clock=106; sync_hotspot '-4 wlan0'; expect 'guard ap0,rndis0;ready ap0,rndis0;' "${LINENO:-?}"
clock=121; sync_hotspot '-4 wlan0'; expect 'guard -;ready ap0,rndis0;' "${LINENO:-?}"

# Uplink loss, a closed hotspot and session cleanup remove takeover only.
clock=122; sync_hotspot ''; expect 'clean -;' "${LINENO:-?}"
links=; clock=123; sync_hotspot '-4 wlan0'; expect '' "${LINENO:-?}"
echo "$BOOT_ID" > "$DATA/hotspot-owned"
with_hotspot_lock 1 clean_hotspot; expect 'clean -;' "${LINENO:-?}"
[ -f "$DATA/hotspot-guard-state" ]

# Known names are restored at boot, even when TUN does not start by itself.
unset hotspot_guard_checked; : > "$DATA/boot-off"; call boot; expect 'restore;guard -;' "${LINENO:-?}"
# Boot stops when the application protection cannot be restored (P09).
restore_reply=1
if call boot 2>/dev/null; then echo 'Boot went on without the protection'; exit 1; fi
expect 'restore;fail: 无法恢复防泄漏规则。;' "${LINENO:-?}"
restore_reply=0
# A start waits briefly for a protection repair by the watchdog instead of
# failing at once (M24).
: > "$DATA/locks"; call start; expect 'start;' "${LINENO:-?}"
grep -qx 'wait 9 30' "$DATA/locks" || { echo 'start did not wait for the lock'; cat "$DATA/locks"; exit 1; }
busy=1
if call start 2>/dev/null; then echo 'start went on without the lock'; exit 1; fi
expect 'fail: Another MinClash operation is in progress or flock is unavailable.;' "${LINENO:-?}"
busy=0

# Partial protection is kept and shown. A repeated failure is logged once.
guard_reply=partial; clock=200
if guard_hotspot; then exit 1; fi
clock=220; if guard_hotspot; then exit 1; fi
expect 'guard -;log;guard -;' "${LINENO:-?}"
status 1 partial "${LINENO:-?}"
guard_reply=error; clock=240; if guard_hotspot; then exit 1; fi
status 1 error "${LINENO:-?}"; : > "$DATA/calls"

# A record from another boot proves nothing.
echo 'older ready' > "$DATA/hotspot-guard-state"; status 1 waiting "${LINENO:-?}"

# Turning sharing off removes both sets, even if takeover cleanup fails.
guard_reply=ready; guard_hotspot_now; : > "$DATA/calls"
echo "$BOOT_ID" > "$DATA/hotspot-owned"; takeover_fails=1
if call hotspot-off; then exit 1; fi
case "$(calls)" in *'unguard -;'*) ;; *) echo 'guard left behind'; exit 1 ;; esac
[ ! -f "$DATA/hotspot-guard-state" ]
takeover_fails=0; call hotspot-off; expect 'clean -;' "${LINENO:-?}"
status 1 off "${LINENO:-?}"

# The saved choice applies when sharing is enabled again.
links=ap0; call hotspot-on; expect 'guard ap0;' "${LINENO:-?}"
call hotspot-guard-off; expect 'unguard -;' "${LINENO:-?}"
status 0 off "${LINENO:-?}"
[ -f "$DATA/hotspot-on" ]

# With no protection at all, enabling fails and restores the previous choice.
guard_reply=error; if call hotspot-guard-on; then exit 1; fi
[ ! -f "$DATA/hotspot-guard-on" ] && [ ! -f "$DATA/hotspot-guard-state" ]
echo 'Hotspot guard checks passed'
