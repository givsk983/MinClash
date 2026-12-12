#!/system/bin/sh
set -eu
CONTROL=${1:?Pass the control.sh path}
DATA=$(mktemp -d)
PROFILE="$DATA/config.yaml"
LOG="$DATA/core.log"
events="$DATA/events"
LIMIT=2097152
BOOT_ID=test
BB=mock_busybox
CORE="$DATA/mock-core"
MODDIR="$DATA/module"
cleanup() {
    rm -f "$MODDIR/bin"/* "$MODDIR/rust-default" "$MODDIR/rust-trial.sh"
    rmdir "$MODDIR/bin" "$MODDIR" "$DATA/rust-trial" 2>/dev/null || :
    rm -f "$DATA"/*
    rmdir "$DATA"
}
trap cleanup EXIT

printf 'old config\n' > "$PROFILE"
previous=$(sha256sum "$PROFILE")
previous=${previous%% *}
export events
printf '#!%s\n' "$(command -v sh)" > "$CORE"
cat >> "$CORE" <<'SCRIPT'
printf 'validate %s\n' "$(cat "$5")" >> "$events"
! grep -q invalid "$5"
SCRIPT
chmod +x "$CORE"

enabled() { :; }
fail() { printf '%s\n' "$*" >&2; exit 1; }
read_pid() { [ "$observed_session" = running ] && [ "$1" = daemon ]; }
has_applet() { [ "$1" = timeout ]; }
has_timeout() { :; }
lock_fd() { [ "$1" = 7 ]; }
wait_lock_fd() { [ "$1" = 9 ]; }
run_with_timeout() {
    shift
    "$@"
    result=$?
    if [ "${change_during_validation:-}" = protection ]; then
        printf '{}\n' > "$DATA/protection.json"
    fi
    if [ "${change_during_validation:-}" = ownership ]; then
        : > "$DATA/protection-owned"
    fi
    if [ "${change_during_validation:-}" = stop ]; then
        observed_session=stopped
    fi
    return "$result"
}
mock_busybox() {
    [ "$1" = timeout ] || exit 1
    shift 4
    "$@"
}
trim_log() { :; }
stop() {
    [ "$(cat "$PROFILE")" = 'old config' ] || fail 'TUN stopped after config was overwritten'
    printf 'stop\n' >> "$events"
    [ "$stop_ok" = yes ]
}
eval "$(awk '/^check_profile\(\)/ { copy=1 } /^case "\$\{1:-\}"/ { copy=0 } copy' "$CONTROL")"

packet() { printf '%s\n%s\n%s' "${#1}" "$2" "$1"; }

observed_session=running
stop_ok=yes
if packet 'new config' wrong | (check_profile replace-profile) 2>/dev/null; then
    fail 'stale installed profile accepted'
fi
[ ! -e "$events" ] || fail 'stale candidate changed runtime'

if packet invalid "$previous" | (check_profile replace-profile) 2>/dev/null; then
    fail 'invalid candidate accepted'
fi
[ "$(cat "$events")" = 'validate invalid' ] || fail 'invalid candidate stopped TUN'

observed_session=stopped
if packet 'new config' "$previous" | (check_profile replace-profile) 2>/dev/null; then
    fail 'staged replace accepted after an explicit stop'
fi

observed_session=running
stop_ok=no
if packet 'new config' "$previous" | (check_profile replace-profile) 2>/dev/null; then
    fail 'staged replace accepted after stop failed'
fi
[ "$(cat "$PROFILE")" = 'old config' ] || fail 'failed stop replaced current configuration'

stop_ok=yes
for change_during_validation in protection stop; do
    : > "$events"
    if packet 'new config' "$previous" | (check_profile replace-profile) 2>/dev/null; then
        fail "staged replace accepted after $change_during_validation changed during validation"
    fi
    [ "$(cat "$PROFILE")" = 'old config' ] || fail 'stale validation replaced the config'
    [ "$(cat "$events")" = 'validate new config' ] || fail 'stale validation stopped the core'
done
unset change_during_validation
: > "$events"
packet 'new config' "$previous" | (check_profile replace-profile)
actual=$(cat "$events")
expected='validate new config
stop'
[ "$actual" = "$expected" ] || fail 'validation must run exactly once and precede stop'
[ "$(cat "$PROFILE")" = 'new config' ] || fail 'the exact staged candidate was not committed'

mkdir -p "$MODDIR/bin"
. "${CONTROL%/*}/protection.sh"
. "${CONTROL%/*}/../experiments/rust-core/module-trial.sh"
cp "$CORE" "$MODDIR/bin/meow"
: > "$MODDIR/bin/libc++_shared.so"
: > "$MODDIR/rust-default"
printf '#!%s\n' "$(command -v sh)" > "$MODDIR/rust-trial.sh"
cat >> "$MODDIR/rust-trial.sh" <<'SCRIPT'
[ "$3" = "${MINCLASH_PROTECTION_FILE%/*}/rust-trial" ] && [ -d "$3" ] || exit 1
printf 'rust validate %s\n' "$(cat "$5")" >> "$events"
! grep -q invalid "$5"
SCRIPT
chmod +x "$MODDIR/rust-trial.sh"
rm -f "$DATA/protection.json"
printf 'old config\n' > "$PROFILE"
: > "$events"
printf '9\nnew value' | (check_profile validate)
[ "$(cat "$events")" = 'validate new value' ] || fail 'Go validator was not used when available'
mv "$CORE" "$CORE.hidden"

observed_session=stopped
: > "$events"
printf '9\nnew value' | (check_profile validate)
[ "$(cat "$events")" = 'rust validate new value' ] || fail 'Rust validator was not used without Go'
[ "$(cat "$PROFILE")" = 'old config' ] || fail 'validation changed the saved profile'
for state in protection.json protection-owned; do
    : > "$DATA/$state"
    if printf '9\nnew value' | (check_profile import) 2>/dev/null; then
        fail "Rust-only import accepted saved $state"
    fi
    rm "$DATA/$state"
done
# Rust supports sharing. A saved preference is safe while stopped, but a
# current-boot ownership record still indicates an unclean session.
: > "$DATA/hotspot-on"
printf '%s\n' "$BOOT_ID" > "$DATA/hotspot-owned"
if printf '9\nnew value' | (check_profile import) 2>/dev/null; then
    fail 'Rust-only import ignored active hotspot ownership'
fi
printf 'previous-boot\n' > "$DATA/hotspot-owned"
if printf '7\ninvalid' | (check_profile import) 2>/dev/null; then
    fail 'Rust-only import accepted an invalid profile'
fi
[ "$(cat "$PROFILE")" = 'old config' ] || fail 'rejected Rust import changed the saved profile'
printf '9\nnew value' | (check_profile import)
[ "$(cat "$PROFILE")" = 'new value' ] || fail 'Rust import did not save the validated profile'
[ -f "$DATA/hotspot-on" ] || fail 'Rust import cleared the hotspot preference'
rm "$DATA/hotspot-on" "$DATA/hotspot-owned"

printf 'old config\n' > "$PROFILE"
observed_session=running
change_during_validation=ownership
: > "$events"
if packet 'new config' "$previous" | (check_profile replace-profile) 2>/dev/null; then
    fail 'Rust replacement ignored protection ownership created during validation'
fi
[ "$(cat "$events")" = 'rust validate new config' ] || fail 'blocked Rust replacement stopped TUN'
[ "$(cat "$PROFILE")" = 'old config' ] || fail 'blocked Rust replacement changed the saved profile'
unset change_during_validation
rm "$DATA/protection-owned"
: > "$events"
packet 'new config' "$previous" | (check_profile replace-profile)
[ "$(cat "$events")" = "rust $expected" ] || fail 'Rust validation did not precede TUN stop'
[ "$(cat "$PROFILE")" = 'new config' ] || fail 'Rust replacement did not save the validated profile'
[ -z "$(find "$DATA" -name 'import.*' -print)" ] || fail 'staged files were left behind'
echo 'PASS: Go and Rust profile validation, import, replacement and concurrent protection checks.'
