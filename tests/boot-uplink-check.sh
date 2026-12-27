#!/system/bin/sh
# Run with a POSIX shell and pass module/control.sh.
set -eu
CONTROL=${1:?Pass the control.sh path}
SUPERVISOR=${2:-${CONTROL%/*}/bin/live-profile}
[ -x "$SUPERVISOR" ] || { echo "Pass the compiled supervisor as the second argument." >&2; exit 1; }
IFACE=minclash0
TABLE=20882
IP=mock_ip
standby4=1

mock_ip() {
    if [ "$2" = rule ]; then
        printf '%s\n' '8804: from all fwmark 0x0/0xffff iif lo lookup 20882' \
            "29040: from all fwmark 0x0/0xffff iif lo uidrange 10146-10146 lookup $uid_table" \
            "23000: from all fwmark $net_id/0x1ffff iif lo lookup 1016"
        if [ "$1" = -6 ]; then
            printf '%s\n' '16000: from all fwmark 0xd0065/0xdffff iif lo lookup ims'
            [ "${public_ims:-0}" = 0 ] || printf '%s\n' '16000: from all fwmark 0x10065/0x1ffff iif lo lookup ims'
        fi
        case "$1" in
            -4) [ -z "$default4" ] || {
                    [ "${empty_default:-0}" = 0 ] || printf '30900:\tfrom all fwmark 0x0/0xffff iif lo lookup empty_tbl\n'
                    [ "${unreachable:-0}" = 0 ] || printf '30950:\tfrom all fwmark 0x0/0xffff iif lo unreachable\n'
                    printf '31000:\tfrom all fwmark 0x0/0xffff iif lo lookup %s\n' "$default4"
                } ;;
            -6) [ -z "$default6" ] || printf '22000:\tfrom all fwmark 0x40000/0x4ffff iif lo lookup %s\n' "$default6" ;;
        esac
        return
    fi
    if [ "$1" = -4 ]; then
        cat <<'ROUTES'
default via 192.0.2.1 dev wlan0 table 1016 proto static
default dev minclash0 table 20882
default dev dummy0 table dummy0
default dev lo table local
default via 192.0.2.2 dev eth0 table eth0 linkdown
unreachable default table 98
ROUTES
        [ "$standby4" = 0 ] || printf 'default dev rmnet0 table 1017\n'
    else
        [ "${ipv6_route:-1}" = 0 ] || printf 'default via fe80::1 dev rmnet0 table rmnet0 proto ra expires %ss\n' "$lifetime"
        [ "${wifi6:-0}" = 0 ] || printf 'default via fe80::3 dev wlan0 table wifi_v6\n'
        [ "${ims_route:-0}" = 0 ] || printf 'default via fe80::2 dev rmnet1 table ims\n'
    fi
}

log() { :; }
enabled() { [ "$polls" -lt 5 ]; }
. "${CONTROL%/*}/runtime.sh"
supervisor_sleep() { polls=$((polls + 1)); }

functions=$(awk '/^uplink_routes\(\)/ { copy=1 } /^trim_log\(\)/ { copy=0 } copy' "$CONTROL")
eval "$functions"
expected='-4 rmnet0 - 1017
-4 wlan0 192.0.2.1 1016
-6 rmnet0 fe80::1 rmnet0'
default4= default6= uid_table=wlan0 net_id=0x64
lifetime=20
[ "$(uplink_snapshot)" = "$expected" ] || { echo 'Route filtering failed'; exit 1; }
lifetime=16
[ "$(uplink_snapshot)" = "$expected" ] || { echo 'RA expiry changed the route signature'; exit 1; }

# Both route tables stay present. Only Android's system-wide lookup changes.
default4=1016 default6=rmnet0 uid_table=wlan0 net_id=0x64
baseline=$(uplink_snapshot)
[ "$baseline" = '-4 wlan0 192.0.2.1 1016
default-rule -4 0x0/0xffff 1016 0x64/0x1ffff
-6 rmnet0 fe80::1 rmnet0
default-rule -6 0x40000/0x4ffff rmnet0' ] || { echo 'Default rule parsing failed'; exit 1; }
standby4=0
[ "$(uplink_snapshot)" = "$baseline" ] || { echo 'Standby IPv4 route changed the uplink'; exit 1; }
standby4=1
uid_table=rmnet0
[ "$(uplink_snapshot)" = "$baseline" ] || { echo 'UID-specific lookup changed the uplink'; exit 1; }
default4=1017
[ "$(uplink_snapshot)" != "$baseline" ] || { echo 'Default table switch was missed'; exit 1; }
[ "$(default4= default6= uplink_snapshot)" = "$expected" ] || { echo 'Test changed the physical routes'; exit 1; }
default4=1016
[ "$(uplink_snapshot)" = "$baseline" ] || { echo 'Restored default table was missed'; exit 1; }
net_id=0x65
changed_net_id=$(uplink_snapshot)
[ "$changed_net_id" != "$baseline" ] || { echo 'Network ID change was missed'; exit 1; }
default6=wlan0
ipv4_wifi=$(uplink_snapshot)
[ "$ipv4_wifi" != "$changed_net_id" ] || { echo 'IPv6 lookup change was missed'; exit 1; }
if printf '%s\n' "$ipv4_wifi" | grep -q '^-6 '; then
    echo 'IPv4-only Wi-Fi borrowed standby cellular IPv6'; exit 1
fi
printf '%s\n' "$ipv4_wifi" | grep -q '^-4 wlan0 ' || { echo 'IPv4-only Wi-Fi lost IPv4 uplink'; exit 1; }
default6=
# A missing IPv6 policy cannot turn the only standby route into a default.
[ "$(uplink_snapshot)" = "$ipv4_wifi" ] || { echo 'Missing IPv6 policy selected standby cellular'; exit 1; }
wifi6=1
[ "$(uplink_snapshot)" = "$ipv4_wifi
-6 wlan0 fe80::3 wifi_v6" ] || { echo 'IPv6 did not recover on the selected Wi-Fi interface'; exit 1; }
default4=1017
mobile=$(uplink_snapshot)
printf '%s\n' "$mobile" | grep -q '^-6 rmnet0 ' || { echo 'Mobile IPv6 did not recover on handoff'; exit 1; }
if printf '%s\n' "$mobile" | grep -q '^-6 wlan0 '; then echo 'Standby Wi-Fi selected after handoff'; exit 1; fi
default4=1016
wifi6=0
[ "$(uplink_snapshot)" = "$ipv4_wifi" ] || { echo 'Cellular IPv6 survived return to Wi-Fi'; exit 1; }
(
    # Replay the supervisor's route-change branch without touching real sockets.
    branch=$(awk '/^    if .*handoff_pending/ {copy=1}
        copy {print} copy && /^    fi$/ {exit}' "$CONTROL")
    [ -n "$branch" ]
    backend=rust last_uplink= handoff_pending=0 child=123 calls=0
    SOCKET_REQUEST=mock_handoff SUPERVISOR=
    mock_handoff() {
        [ "$1" = --wifi-handoff ] && [ "$2" = "$child" ] || exit 1
        calls=$((calls + 1))
    }
    uplink=$mobile; eval "$branch"
    [ "$calls" = 0 ]
    uplink=$ipv4_wifi; eval "$branch"
    [ "$calls" = 1 ] # Immediate, no cooldown
    eval "$branch"; eval "$branch"
    [ "$calls" = 2 ] # One bounded follow-up for pending dials
    uplink=$mobile; eval "$branch"
    uplink='-6 wlan0 fe80::3 wifi_v6'; eval "$branch"
    [ "$calls" = 3 ]
    uplink=$mobile; eval "$branch"
    [ "$calls" = 3 ] # Cancel follow-up on return to cellular
)
empty_default=1
uplink_snapshot | grep -q '^-4 wlan0 ' || { echo 'Earlier empty default rule blocked live fallback rule'; exit 1; }
empty_default=0
unreachable=1
if uplink_snapshot | grep -q '^-4 '; then
    echo 'Terminal unreachable rule failed to block IPv4 fallback'; exit 1
fi
unreachable=0
default4= default6=
[ "$(uplink_snapshot)" = "$expected" ] || { echo 'Route-only fallback failed'; exit 1; }
default4=unknown
[ "$(uplink_snapshot)" = '-6 rmnet0 fe80::1 rmnet0' ] || { echo 'Unmatched default rule borrowed standby routes'; exit 1; }
default4=

# A permission-only IMS route must not be a fallback or make IPv6 required.
ims_route=1
ipv6_route=0
if uplink_snapshot | grep -q '^-6 '; then echo 'IMS counted as a public IPv6 uplink'; exit 1; fi
public_ims=1
uplink_snapshot | grep -q ' rmnet1 ' || { echo 'Public explicit rule was ignored'; exit 1; }

# The first available network may start the core.
uplink_snapshot() {
    case "$polls" in
        1) printf 'mobile\n' ;;
    esac
}
polls=0
wait_boot_uplink
[ "$polls" -eq 1 ] || { echo 'Usable network was unnecessarily rechecked'; exit 1; }

# No network yet. Disabling the module stops the wait without spawning the core.
uplink_snapshot() { :; }
polls=0
if wait_boot_uplink; then echo 'Missing route accepted'; exit 1; fi
[ "$polls" -eq 5 ] || exit 1

echo 'PASS: prompt boot, default-route handoffs, restricted-route filtering, and public route fallback.'
