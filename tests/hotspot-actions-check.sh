#!/system/bin/sh
# Evaluate the packaged control dispatch with all side effects confined to DATA.
set -eu
CONTROL=$1 SUPERVISOR=$2
MODDIR=${CONTROL%/*}
DATA=$(mktemp -d)
trap 'rm -f "$DATA"/*; rmdir "$DATA"' EXIT
BOOT_ID=fixture PROFILE=$DATA/profile SOCKET=$DATA/sock SOCKET_REQUEST=$DATA/missing
. "$MODDIR/runtime.sh"
read_pid() { return 1; }
. "$MODDIR/hotspot.sh"
dispatch=$(sed -n '/^status_processes()/,$p' "$CONTROL")
fail() { exit 1; }
log() { :; }
enabled() { :; }
tun_ready() { return 1; }
tun6_ready() { return 1; }
protection_available() { return 1; }
protection_command() { [ "$1" = check-hotspot ] && [ "$permitted" = 1 ]; }
webrtc_status() { :; }
keepalive_status() { :; }
lock_fd() { [ "$1" = 9 ]; }
wait_lock_fd() { [ "$1" = 9 ] || [ "$busy" = 0 ]; }
hotspot_commands_available() { :; }
hotspot_tables_available() { :; }
hotspot_filter6_available() { :; }
hotspot_native_settings() {
    "$SUPERVISOR" --supervisor hotspot-settings-replay "$1" "$DATA" "$BOOT_ID" "$(hotspot_now)"
}
echo 'mIsBpfEnabled: false' > "$DATA/bpf-live"
hotspot_now() { echo 100; }
hotspot_has_device_config() { :; }
hotspot_iptables() { exit 90; }
hotspot_settings() {
    case "$1" in
        get) cat "$DATA/hardware" ;;
        put) printf '%s\n' "$4" > "$DATA/hardware" ;;
        *) exit 91 ;;
    esac
}
hotspot_device_config() {
    case "$1" in
        get) cat "$DATA/bpf" ;;
        put) [ "$blocked" != "$4" ] && printf '%s\n' "$4" > "$DATA/bpf" ;;
        *) exit 92 ;;
    esac
}
call() ( echo "$blocked" > "$DATA/blocked"; eval "$dispatch" )
check() {
    view=$(call status)
    for item in "enabled=$1" "state=$2" "reason=$3"; do
        printf '%s\n' "$view" | grep -qx "hotspot_$item" || { echo "Missing $item"; exit 1; }
    done
}
echo 0 > "$DATA/hardware"
echo true > "$DATA/bpf"
permitted=0 busy=0 blocked=none
if call hotspot-on; then exit 2; fi
permitted=1 busy=1
if call hotspot-on; then exit 3; fi
busy=0 blocked=false
if call hotspot-on; then exit 4; fi
[ "$(cat "$DATA/hardware")" = 0 ] && [ ! -f "$DATA/hotspot-on" ] || exit 5
blocked=none
call hotspot-on
check 1 waiting none
[ "$(cat "$DATA/hardware")" = 1 ] && [ "$(cat "$DATA/bpf")" = false ] || exit 6
blocked=false
if call hotspot-on; then exit 11; fi
check 1 waiting none
[ -s "$DATA/hotspot-offload" ] && [ "$(cat "$DATA/hardware")" = 1 ] || exit 12
blocked=true
if call hotspot-off; then exit 7; fi
check 0 error offload
[ -s "$DATA/hotspot-offload" ] && [ "$(cat "$DATA/hardware")" = 0 ] || exit 8
# A newer external setting must survive retry.
echo 2 > "$DATA/hardware"
blocked=none
call hotspot-off
check 0 off none
[ "$(cat "$DATA/hardware")" = 2 ] && [ "$(cat "$DATA/bpf")" = true ] || exit 9
[ ! -e "$DATA/hotspot-offload" ]
# Keep the settings recovery path usable if the native helper disappears.
call hotspot-on
call status-notification >/dev/null
grep -Eq '^fixture [0-9]+$' "$DATA/notification-heartbeat"
rm "$DATA/notification-heartbeat"
SUPERVISOR=$DATA/absent
call status-notification >/dev/null
grep -Eq '^fixture [0-9]+$' "$DATA/notification-heartbeat"
call hotspot-off
[ "$(cat "$DATA/hardware")" = 2 ] && [ "$(cat "$DATA/bpf")" = true ] || exit 10
# If setup never claimed NAT66, emergency cleanup must leave it alone.
IP=empty_rules IFACE=minclash0 TABLE=20882
empty_rules() { [ "$2 $3" = "rule show" ]; }
policy_rule() { return 1; }
hotspot_iptables() {
    case "$*" in
        '-6 -t nat '*) exit 93 ;;
        '-4 -t filter -S') [ "$busy" = 0 ] ;;
        *' -S') return 0 ;;
        *) return 1 ;;
    esac
}
echo "$BOOT_ID" > "$DATA/hotspot-owned"
echo ap0 > "$DATA/hotspot-interfaces"
echo pending-ipv4 > "$DATA/hotspot-ipv6-mode"
busy=1
if clean_hotspot; then exit 94; fi
[ -s "$DATA/hotspot-owned" ] && [ -s "$DATA/hotspot-interfaces" ] || exit 95
busy=0
clean_hotspot
[ ! -e "$DATA/hotspot-owned" ] && [ ! -e "$DATA/hotspot-interfaces" ] || exit 96
echo 'PASS: control actions, protection, locking, partial enable, restore retry, later user change, fallback.'
