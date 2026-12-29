#!/system/bin/sh
# Manager update and cancellation are not uninstalls.
set -eu
mod=${0%/*}
[ "$mod" = /data/adb/modules/minclash ] || exit 0
cd /data/adb/minclash
. "$mod/bootstrap/paths.sh"
[ "$lab" = 1 ] && [ -f "$mod/remove" ] && [ ! -e "$pending" ] && [ ! -L "$pending" ] || exit 0
[ -d "$rt" ] && [ ! -L "$rt" ] && [ ! -L "$rt/versions" ] && [ ! -L "$rt/update.lock" ] || exit 1
. "$mod/bootstrap/state.sh"
state=$rt/state
[ -f "$state" ] && [ ! -L "$state" ] && read_state || exit 1
id=$(cat "$mod/install-id")
digest "$id"
[ -f "$rt/prepare-$id" ] && [ "$(cat "$rt/latest-install")" = "$id" ] || exit 1
control() { /system/bin/sh "$mod/control.sh" "$1"; }
control stop
# Keep the recovery files on failure, but always attempt both cleanups.
cleanup_status=0
control hotspot-off || cleanup_status=1
control protection-off || cleanup_status=1
[ "$cleanup_status" = 0 ] || exit 1
exec 8<"$rt/update.lock"
flock -n 0 <&8
[ ! -e "$pending" ] && [ ! -e "$data/core.pid" ] && [ ! -e "$data/daemon.pid" ] || exit 1
for dir in "$rt"/versions/*; do
    key=${dir##*/}
    digest "$key" && [ -d "$dir" ] && [ ! -L "$dir" ] && [ ! -L "$dir/.owned" ] &&
        [ "$(cat "$dir/.owned")" = "$key" ] || continue
    rm -rf -- "$dir"
    rm -f "$rt/$key.sha256"
done
rm -f "$state" "$rt/latest-install" "$rt/prepare-$id" "$rt/stop-request"
