# Sourced by share-module-check.sh and share-import-check.sh. Runs the packaged
# module scripts of two versions, A and B, on an empty tree over /data/adb.
ln -s runtime/bin/meow meow; ln -s runtime/bin/libc++_shared.so libc++_shared.so
. ./share-lab.sh
fake_settings
echo 0 > settings/global.tether_offload_disabled

# The real installation is hidden behind an empty tree before any script runs.
D=/data/adb/minclash MANAGER=/data/adb/modules/minclash
mkdir -p adb/modules/minclash adb/minclash/runtime/versions
if [ -x /data/adb/ksu/bin/busybox ]; then mkdir -p adb/ksu/bin; cp /data/adb/ksu/bin/busybox adb/ksu/bin/; fi
echo "$PWD" > adb/witness
mount -o bind "$PWD/adb" /data/adb
[ "$(cat /data/adb/witness)" = "$PWD" ] && [ ! -e $D/config.yaml ] || exit 2
A=$D/runtime/versions/$(printf '%064d' 1) B=$D/runtime/versions/$(printf '%064d' 2)
for dir in "$A" "$B"; do cp -R runtime "$dir"; chmod 700 "$dir"/*.sh "$dir"/bin/*; done
S=$D/share
ctl() { version=$1; shift; /system/bin/sh "$version/control.sh" "$@"; }
get() { ctl "$A" status | sed -n "s/^share_$1=//p"; }
bail() {
    { ctl "$A" status | grep '^share\|^state'; tail -n 8 "$S/core.log"; tail -n 8 $D/core.log; ip rule; } >&2 2>/dev/null || :
    fail "$*"
}
finish_share() {
    rm -f "$S/on"
    for file in "$S/daemon.pid" "$S/core.pid" $D/daemon.pid $D/core.pid; do
        if [ -f "$file" ]; then kill -KILL "$(cut -d' ' -f1 "$file")" 2>/dev/null || :; fi
    done
}
trap 'finish_share; cleanup' EXIT
if [ -n "$(ip6tables -w 2 -t nat -S 2>/dev/null)" ]; then UP=active; else UP=active_ipv4 CLIENT_ENV='env FLOW_IPV4=1'; fi
until_is() { # key value tries
    n=0
    while [ "$(get "$1")" != "$2" ]; do n=$((n+1)); [ "$n" -lt "${3:-60}" ] || bail "$1 is not $2"; sleep 0.1; done
}
refused() { # text, then the command
    text=$1; shift
    if out=$("$@" 2>&1 </dev/null); then bail "accepted: $*"; fi
    case "$out" in *"$text"*) ;; *) bail "wrong refusal: $out" ;; esac
}
