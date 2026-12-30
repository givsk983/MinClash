#!/usr/bin/env bash
# Actual session transitions with disposable files and simulated Android commands.
set -eu
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
rt=$work/rt
tmp=$work/tmp
data=$work/data
mod=$work/mod
pending=$work/pending
state=$rt/state
mkdir -p "$tmp" "$data" "$mod" "$rt/versions"
echo profile > "$data/config.yaml"
a=$(printf '%064d' 1)
b=$(printf '%064d' 2)
tx=$(printf '%064d' 3)
tr -d '\r' < experiments/lightweight/state.sh > "$work/state.sh"
. "$work/state.sh"
echo simulated-boot > "$work/boot-id"
sed -e "s|/proc/sys/kernel/random/boot_id|$work/boot-id|g" -e 's|/system/bin/sh |simulate |g' -e 's|    CLASSPATH=.*|    echo "{}"|' experiments/lightweight/session.sh | tr -d '\r' > "$work/session.sh"
ip() { echo "1: lo: <UP>"; }
regular() { [ -f "$1" ]; }
absent() { [ ! -e "$1" ]; }
available() { absent "$mod/disable"; }
verify_key() { [ "$1" = "$a" ] || [ "$1" = "$b" ]; }
file_digest() { if [[ $1 = /proc/* ]]; then echo "$tx"; else sha256sum "$1" | cut -d ' ' -f1; fi; }
sync() { :; }
timeout() { echo "HTTP/1.0 200 OK"; }
readlink() { echo "$rt/versions/$(cat "$data/live")/bin/meow"; }
simulate() {
    case "$2" in
        validate) read -r size; [ "$(wc -c)" -eq "$size" ] ;;
        protection-early) touch "$data/guard" ;;
        stop) [ -f "$data/guard" ] || exit 1; rm -f "$data/live" "$data/core.pid" ;;
        start)
            if [[ $1 = */"$b"/* && -e $data/reject ]]; then return 1; fi
            basename "$(dirname "$1")" > "$data/live"
            echo '42 stamp' > "$data/core.pid" ;;
        status)
            if [ ! -e "$data/live" ]; then echo state=stopped
            elif [ -e "$data/offline" ]; then echo state=waiting_network
            elif [ -e "$data/starting" ]; then rm "$data/starting"; echo state=starting
            elif [ -e "$data/failed" ]; then rm "$data/failed"; echo state=error
            else printf 'state=running\ncore_running=1\ncore_session=boot:42:stamp\ntun4=1\ncontroller_ready=1\n'; fi ;;
    esac
}
trial() ( . "$work/session.sh" )
prepare() {
    printf 'format=1\nphase=prepared\nselected=%s\ngood=%s\nprevious=-\ncandidate=%s\nfailed=-\ntransaction=%s\nboot=-\nsession=-\ngeneration=-\nintent=stop\nresult=none\n' "$a" "$a" "$b" "$tx" > "$state"
    simulate "$rt/versions/$a/control.sh" start
}
prepare_first() {
    prepare
    sed -i 's/^selected=.*/selected=-/; s/^good=.*/good=-/' "$state"
    rm "$data/live" "$data/core.pid"
}
prepare_first
trial start
grep -qx phase=confirmed "$state"
grep -qx "good=$b" "$state"
grep -qx previous=- "$state"
[ -f "$data/guard" ]
echo "PASS: first protected start without a selected runtime"
prepare
trial apply "$tx"
grep -qx phase=confirmed "$state"
grep -qx "previous=$a" "$state"
# Any kind of sharing must be closed first. Nothing is stopped or committed.
mkdir "$data/share"
for name in hotspot-on share/on; do
    prepare
    touch "$data/$name"
    if trial apply "$tx"; then exit 1; fi
    grep -qx phase=prepared "$state"
    grep -qx "$a" "$data/live"
    rm "$data/$name"
done
echo 'PASS: refused while sharing'
prepare
touch "$data/reject"
trial apply "$tx"
grep -qx phase=rollback "$state"
grep -qx "failed=$b" "$state"
grep -qx "$a" "$data/live"
rm "$data/reject"
prepare
touch "$data/offline"
trial start
grep -qx result=offline "$state"
rm "$data/offline"
trial watch
grep -qx phase=confirmed "$state"
echo 'PASS: live apply, failed start rollback, offline resume'

for setup in prepare prepare_first; do
    "$setup"
    touch "$data/offline"
    trial start
    trial watch
    grep -qx phase=verifying "$state"
    grep -qx result=offline "$state"
    rm "$data/offline"
    touch "$data/starting"
    trial watch
    grep -qx phase=confirmed "$state"
    grep -qx "good=$b" "$state"
    grep -qx "$b" "$data/live"
done
echo 'PASS: offline resume through starting on upgrade and first install'

rm "$data/live"
trial watch
grep -qx "$b" "$data/live"
rm "$data/live"
touch "$rt/stop-request"
if trial watch; then exit 1; fi
[ ! -e "$data/live" ]
rm "$rt/stop-request"
echo other-boot > "$work/boot-id"
if trial watch; then exit 1; fi
[ ! -e "$data/live" ]
echo 'PASS: lost supervisor, manual stop, prior boot'

prepare
touch "$data/offline"
trial start
rm "$data/offline"
touch "$data/failed"
trial watch
grep -qx phase=rollback "$state"
grep -qx "failed=$b" "$state"
grep -qx "$a" "$data/live"
echo 'PASS: explicit failure on offline resume rolls back immediately'
