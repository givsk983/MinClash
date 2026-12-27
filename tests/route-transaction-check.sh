#!/system/bin/sh
# Production installers and cleanup, fake ip. No live Android route writes.
set -eu
CONTROL=$1 SUPERVISOR=$2
MODDIR=${CONTROL%/*}
DATA=$(mktemp -d)
trap 'rm -f "$DATA"/*; rmdir "$DATA"' EXIT
IP=mock_ip IFACE=minclash0 TABLE=20882 BOOT_ID=fixture FIRST_RULE=8800 LAST_RULE=8810
TETHER_DNS_RULE=8795 FORWARD_RULE=8799
. "$MODDIR/runtime.sh"
. "$MODDIR/hotspot.sh"
. "$MODDIR/../experiments/rust-core/module-trial.sh"
eval "$(awk '/^owned_priorities\(\)/ {copy=1} /^stop_core\(\)/ {copy=0} copy' "$CONTROL")"
log() { :; }
wait_lock_fd() { [ "$1" = 6 ]; }
failure= denied= game_compat=0 game_ids=
mock_ip() {
    local family=$1 file key op
    case "$*" in
        '-o link show dev minclash0') echo '<UP>'; return ;;
        -[46]' route show table 20882') return 0 ;;
        -[46]' route replace default dev minclash0 table 20882') [ "$failure" != "$1 route" ]; return ;;
    esac
    file="$DATA/rules${family#-}"
    shift
    if [ "$*" = 'rule show' ]; then cat "$file"; return; fi
    [ "$1" = rule ] && [ "$3" = pref ] && [ "$#" -gt 4 ] || { echo "$*" > "$DATA/unsafe"; return 1; }
    op=$2
    shift 3
    key="$1: from all"
    shift
    key="$key $*"
    case "$op" in
        add)
            [ "$failure" != "$family $key" ] || return 1
            printf '%s\n' "$key" >> "$file" ;;
        del)
            [ "$denied" != "$family $key" ] || return 1
            awk -v key="$key" '$0!=key' "$file" > "$file.tmp" && mv "$file.tmp" "$file" ;;
        *) return 1 ;;
    esac
}
empty() {
    [ ! -s "$DATA/rules4" ] && [ ! -s "$DATA/rules6" ] &&
        [ ! -e "$DATA/routes-owned" ] && [ ! -e "$DATA/routes-intent" ] &&
        [ ! -e "$DATA/unsafe" ]
}
dual='-4 wlan0 via main
-6 wlan0 via main'
: > "$DATA/rules4"
: > "$DATA/rules6"
for failure in '-4 8810: from all nop' '-4 8800: from all fwmark 0x1000000/0x1000000 goto 8810' \
               '-4 8801: from all iif lo lookup 20882' '-4 route' \
               '-6 8801: from all iif lo lookup 20882' '-6 route'; do
    begin_route_session rust
    if rust_trial_routes "$dual"; then exit 1; fi
    clean_routes
    empty || exit 2
done
failure=
begin_route_session rust
rust_trial_routes '-4 wlan0 via main'
rust_trial_routes "$dual"
[ "$(wc -l < "$DATA/routes-intent")" -eq 7 ]
mv "$DATA/routes-intent" "$DATA/saved"
if clean_routes; then exit 12; fi
[ -s "$DATA/rules4" ] && [ -s "$DATA/rules6" ] && [ ! -e "$DATA/unsafe" ] || exit 13
mv "$DATA/saved" "$DATA/routes-intent"
denied='-4 8801: from all iif lo lookup 20882'
if clean_routes; then exit 3; fi
[ -s "$DATA/routes-intent" ] && [ -s "$DATA/routes-owned" ] || exit 4
denied=
clean_routes
empty || exit 5
# A new foreign selector in our range is never deleted by priority.
begin_route_session rust
rust_trial_routes "$dual"
echo '8801: from all lookup 999' >> "$DATA/rules4"
if clean_routes; then exit 6; fi
[ "$(cat "$DATA/rules4")" = '8801: from all lookup 999' ]
[ ! -e "$DATA/unsafe" ]
: > "$DATA/rules4"
clean_routes
empty || exit 7
# A recorded game binding must remain removable after an interrupted setup.
begin_route_session rust
game_ids='10236 10361' game_compat=1
record_tun_rules game "$game_ids"
game_rules add
rust_trial_routes "$dual"
game_ids=
clean_routes
empty || exit 8
# Failed journaling cannot be followed by untracked writes.
begin_route_session rust
echo 'v1 previous-boot' > "$DATA/routes-intent"
if rust_trial_routes "$dual"; then exit 9; fi
[ ! -s "$DATA/rules4" ] && [ ! -s "$DATA/rules6" ] || exit 10
if clean_routes; then exit 11; fi
echo 'PASS: partial installs, late IPv6, cleanup retry, foreign selector, game UID and stale journal.'
