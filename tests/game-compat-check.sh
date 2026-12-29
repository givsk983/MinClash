#!/system/bin/sh
# Only selected owner UIDs reach the Android VPN rules. No live network changes.
set -eu
CONTROL=${1:?Pass module/control.sh}
SUPERVISOR=${2:-${CONTROL%/*}/bin/live-profile}
DATA=$(mktemp -d)
trap 'rm -f "$DATA/game-on" "$DATA/game-active" "$DATA/ops"; rmdir "$DATA"' EXIT
IP=mock_ip IFACE=minclash0 FIRST_RULE=8800 LAST_RULE=8810 TABLE=20882
. "${CONTROL%/*}/runtime.sh"
. "${CONTROL%/*}/../experiments/rust-core/module-trial.sh"
log() { :; }
game_package_stamp() { echo "$generation"; }
protection_command() {
    [ "$1" = game-uids ] && [ -n "$binding" ] || return 1
    echo "$binding"
}
mock_ip() {
    case "$*" in
        '-o link show dev minclash0') echo '<UP>' ;;
        -[46]' rule show')
            if [ "$failure" = dirty ]; then echo '8801: from all iif lo uidrange 10236-10236 goto 8810'
            elif [ "$failure" = none ]; then
                for id in $game_ids; do
                    [ "$1-$id" = "${missing:-}" ] || echo "8801: from all iif lo uidrange $id-$id goto 8810"
                done
            fi ;;
        -[46]' route show table 20882') ;;
        -[46]' rule add '*|-[46]' rule del '*|-[46]' route replace default dev minclash0 table 20882')
            echo "$*" >> "$DATA/ops"
            if [ "$failure" != none ] && [ "$*" = '-6 rule add pref 8801 iif lo uidrange 10236-10236 goto 8810' ]; then return 1; fi ;;
        *) echo "Unexpected command $*" >&2; exit 1 ;;
    esac
}
generation=1 failure=none binding='10361 10236'
: > "$DATA/ops"
prepare_game
[ "$game_compat" = 0 ] && [ ! -s "$DATA/ops" ] || exit 1
: > "$DATA/game-on"
for invalid in '' '10361 10361' '10361 99910236' '10361 10236 1000'; do
    binding=$invalid
    prepare_game
    [ "$game_compat" = 0 ] && [ ! -s "$DATA/ops" ] || exit 1
done
binding='10361 10236 11919 10037'
prepare_game
[ -f "$DATA/game-active" ] && [ "$game_compat" = 1 ] || exit 1
rust_trial_routes '-4 wlan0'
rust_trial_routes '-4 wlan0
-6 wlan0'
for f in -4 -6; do
    grep -Fqx -- "$f rule add pref 8801 iif lo uidrange 10361-10361 goto 8810" "$DATA/ops"
    grep -Fqx -- "$f rule add pref 8801 iif lo uidrange 10236-10236 goto 8810" "$DATA/ops"
    grep -Fqx -- "$f rule add pref 8802 iif lo lookup 20882" "$DATA/ops"
done
[ "$(grep -c uidrange "$DATA/ops")" = 8 ]
# A firmware rewrite removed exactly one IPv6 exemption.
: > "$DATA/ops"
missing=-6-11919
rust_trial_routes '-4 mobile
-6 mobile'
[ "$(grep uidrange "$DATA/ops")" = '-6 rule add pref 8801 iif lo uidrange 11919-11919 goto 8810' ]
missing=
# Never append a rule on an ambiguous vendor slot or a partial plan.
: > "$DATA/ops"
if ensure_game_rules -6 '8801: vendor' blocked ||
   ensure_game_rules -6 '' 1 || ensure_game_rules -6 '' 01000; then exit 1; fi
[ ! -s "$DATA/ops" ]
# A lookalike jump target cannot satisfy the authorized UID.
(
    game_ids=10236
    if ensure_game_rules -6 '8801: from all iif lo uidrange 10236-10236 goto 88100'; then exit 1; fi
    [ ! -s "$DATA/ops" ]
    ensure_game_rules -6 '7801: from all iif lo uidrange 10236-10236 goto 8810'
    grep -Fqx -- '-6 rule add pref 8801 iif lo uidrange 10236-10236 goto 8810' "$DATA/ops"
)
# A new VPN/default route doesn't change package bindings or cause a restart.
: > "$DATA/ops"
check_game_binding
generation=2
check_game_binding
[ ! -s "$DATA/ops" ] && [ -f "$DATA/game-active" ] || exit 1
generation=3 binding='10101 10236'
check_game_binding
[ ! -f "$DATA/game-active" ] && [ "$(grep -c 'rule del' "$DATA/ops")" = 8 ] || exit 1
grep -Fq 'uidrange 10361-10361' "$DATA/ops"
failure=partial
prepare_game
[ "$game_compat" = 0 ] && [ ! -f "$DATA/game-active" ] || exit 1
failure=dirty
if prepare_game; then echo 'Unsafe partial rules accepted'; exit 1; fi
failure=none
rm -f "$DATA/game-on"
: > "$DATA/ops"
prepare_game
rust_trial_routes '-4 wlan0'
grep -Fqx -- '-4 rule add pref 8801 iif lo lookup 20882' "$DATA/ops"
if grep -q uidrange "$DATA/ops"; then exit 1; fi
echo 'PASS: game UID routing, late IPv6, rebinding, partial failures and disabled capture.'
