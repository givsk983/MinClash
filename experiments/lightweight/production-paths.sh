# Only the canonical root-owned installation can run a production session.
base=$(pwd -P)
[ "$base" = /data/adb/minclash ] && [ "$(id -u)" = 0 ] &&
    [ ! -L "$base" ] && [ "$(stat -c %u "$base")" = 0 ] || exit 1
live=1
data=$base
active=/data/adb/modules/minclash
pending=/data/adb/modules_update/minclash
old=$active
rt=$data/runtime

# A pre-45 runtime cannot isolate dynamic names during provider updates.
compatible_mix() {
    [ -s "$data/config.yaml" ] || return 0
    if grep -Eq 'MC[0-9a-f]{16}::' "$data/config.yaml"; then
        grep -Eq '^capabilities=(.*,)?multi-subscription(,.*)?$' "$rt/versions/$1/runtime.prop"
    fi
}
