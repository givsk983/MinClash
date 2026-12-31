# Only a disposable Android system with a root-owned opt-in may use live paths.
base=$(pwd -P)
lab=0
case "$base" in
    /data/local/tmp/minclash-split.????????)
        data=$base/data
        active=$base/active
        pending=$base/pending
        staged_image=$base/modules_update.img
        old=$base/old ;;
    /data/adb/minclash)
        [ "$(id -u)" = 0 ] && [ ! -L "$base" ] &&
            [ -f "$base/.split-lab" ] && [ ! -L "$base/.split-lab" ] &&
            [ "$(stat -c %u:%a "$base/.split-lab")" = 0:600 ] &&
            [ "$(cat "$base/.split-lab")" = split-v1 ] || exit 1
        lab=1
        data=$base
        active=/data/adb/modules/minclash
        pending=/data/adb/modules_update/minclash
        staged_image=/data/adb/ksu/modules_update.img
        old=$active ;;
    *) exit 1 ;;
esac
rt=$data/runtime

check_source_marker() {
    regular "$active/split-only-test"
}
