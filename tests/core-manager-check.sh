#!/system/bin/sh
# Only local stand-ins. Never use an installed core, action lock or live route.
set -eu
case "$PWD" in /data/local/tmp/minclash-supervisor.*) ;; *) exit 2 ;; esac
SUPERVISOR=$PWD/live-profile
BOOT_ID=fixture
. ./runtime.sh
eval "$(sed -n '/^process_stamp()/,/^owned_priorities()/p' control.sh | sed '$d')"
eval "$(sed -n '/^stop_core()/,/^api()/p' control.sh | sed '$d')"
log() { echo "$*"; }
if [ "$1" != run-resident ]; then
    DATA=$(mktemp -d "$PWD/manager.XXXXXXXX")
    export DATA
    MODDIR=$DATA/module
    export MODDIR
    mkdir "$MODDIR" "$MODDIR/bin" "$DATA/rust-trial"
    SOCKET=$DATA/control.sock
    trap 'stop_core || :; rm -f "$MODDIR/bin/meow" "$MODDIR/bin/mihomo" "$DATA"/* "$DATA"/.core.pid.*.new 2>/dev/null || :; rmdir "$MODDIR/bin" "$MODDIR" "$DATA/rust-trial" "$DATA"' EXIT
    printf 'com.example.one\ncom.example.two\n' > "$DATA/webrtc-active-apps"
    cat > "$MODDIR/bin/meow" <<'MOCK'
#!/system/bin/sh
set -eu
read -r recorded stamp boot < "$DATA/core.pid"
[ "$recorded" = "$$" ] && [ "$boot" = fixture ] || exit 11
[ "$MINCLASH_WEBRTC_APPS" = "$(cat "$DATA/webrtc-active-apps")" ] || exit 12
[ "$MINCLASH_TCP_KEEPALIVE" = balanced ] || exit 13
[ "$MINCLASH_PROTECTION_FILE" = "$DATA/protection.json" ] || exit 20
[ ! -e /proc/self/fd/5 ] && [ ! -e /proc/self/fd/8 ] || exit 14
case "$0" in
    */meow)
        [ "$*" = "-d $DATA/rust-trial -f $DATA/rust-trial/profile.yaml --ext-ctl-unix $DATA/control.sock" ] || exit 15
        [ "$MINCLASH_DNS_DIR" = "$DATA/rust-trial" ] && [ "$MINCLASH_DNS_HELPER" = "$MODDIR/rust-trial.sh" ] || exit 16
        [ "$MINCLASH_GAME_COMPAT:$MINCLASH_MODULE_TRIAL" = 1:1 ] || exit 17 ;;
    */mihomo)
        [ "$*" = "-d $DATA -f $DATA/config.yaml -ext-ctl-unix $DATA/control.sock" ] || exit 18
        [ "$SKIP_SYSTEM_IPV6_CHECK" = 1 ] || exit 19 ;;
esac
echo "$$" > "$DATA/started"
exec /system/bin/sleep 45
MOCK
    cp "$MODDIR/bin/meow" "$MODDIR/bin/mihomo"
    chmod 700 "$MODDIR/bin/meow" "$MODDIR/bin/mihomo"
    "$SUPERVISOR" --supervisor launch "${TEST_SHELL:-/system/bin/toybox}" "$0" manual rust
    echo 'PASS: committed PID before exec, crash restart, resident loss, fallback, identity and cleanup.'
    exit
fi
CORE=$MODDIR/bin/mihomo SOCKET=$DATA/control.sock LOG=$DATA/core.log
backend=rust game_compat=1 MINCLASH_TCP_KEEPALIVE=balanced
resident_active=1 resident_lost=0 delay=0 uplink= network_wait_pid=
save_pid daemon "$$" rust
wait_started() {
    local tries=0
    until [ "$(cat "$DATA/started" 2>/dev/null || :)" = "$child" ]; do
        tries=$((tries+1))
        [ "$tries" -lt 50 ] || { cat "$LOG"; exit 21; }
        sleep 0.05
    done
    [ "$(read_pid core)" = "$child" ]
    rm "$DATA/started"
}
IFACE=minclash0 TABLE=20882
expect_exit() {
    local tries=0
    while read_pid core >/dev/null; do
        tries=$((tries+1))
        [ "$tries" -lt 50 ] || exit 28
        sleep 0.05
    done
    outcome=invalid
    if resident_begin || [ "$outcome" != "$1" ]; then exit 29; fi
    resident_request complete "$outcome"
}
resident_request complete start
[ "$resident_reply" = 'launch 0' ]
launch_core
[ "$shell_child" = 0 ]
wait_started
if "$SUPERVISOR" --supervisor start-core "$MODDIR" "$DATA" "$BOOT_ID" rust "$$" 1 off; then exit 22; fi
resident_request complete started
started=$(runtime_now)
kill -KILL "$child"
expect_exit early-exit
[ "$resident_reply" = 'clean-startup 0' ]
stop_core
resident_request complete cleaned
[ "$resident_reply" = 'retry 0' ]
recover_core
[ "$outcome" = elapsed ] && [ "$(cat "$DATA/state")" = retrying ]
resident_request complete elapsed
[ "$resident_reply" = 'launch 1' ]
launch_core
wait_started
resident_request complete started
delay=1 started=$(runtime_now)
resident_begin
resident_request observe ok
kill -KILL "$child"
resident_pause
resident_request complete healthy
expect_exit exited
[ "$resident_reply" = 'clean 1' ]
stop_core
resident_request complete cleaned
[ "$resident_reply" = 'retry 1' ]
recover_core
resident_request complete "$outcome"
case "$resident_reply" in 'launch 1'|'launch 2') ;; *) exit 30 ;; esac
launch_core
wait_started
# The committed child must outlive a broken control channel.
if resident_request invalid; then exit 23; fi
[ "$resident_active" = 0 ]
[ "$(read_pid core)" = "$child" ]
touch "$DATA/controller-ready" "$SOCKET" "$DATA/protection-core"
stop_core
for name in core.pid protection-core controller-ready control.sock; do
    [ ! -e "$DATA/$name" ] || exit 24
done
backend=go
save_pid daemon "$$" go
launch_core
wait_started
stop_core
if "$SUPERVISOR" --supervisor start-core "$MODDIR" "$DATA" stale go "$$" 0 off; then exit 25; fi
for flag in disable remove; do
    touch "$MODDIR/$flag"
    if launch_core; then exit 31; fi
    rm "$MODDIR/$flag"
    [ ! -e "$DATA/core.pid" ] || exit 32
done
if "$SUPERVISOR" --supervisor exec-core "$MODDIR" "$DATA" "$BOOT_ID" go </dev/null; then exit 33; fi
touch "$DATA/routes-owned"
if recover_core; then exit 26; fi
rm "$DATA/routes-owned"
# A corrupt record cannot start a replacement directly, but retire clears it
# (along with stale staged temp files) and returns gone so start can recover.
for bad in "corrupt" "123 " ""; do
    printf '%s' "$bad" > "$DATA/core.pid"
    touch "$SOCKET" "$DATA/protection-core" "$DATA/controller-ready" "$DATA/.core.pid.99999.new"
    if "$SUPERVISOR" --supervisor start-core "$MODDIR" "$DATA" "$BOOT_ID" go "$$" 0 off; then exit 27; fi
    [ "$("$SUPERVISOR" --supervisor retire-core "$DATA" "$BOOT_ID")" = gone ] || exit 34
    for name in core.pid protection-core controller-ready control.sock .core.pid.99999.new; do
        [ ! -e "$DATA/$name" ] || exit 35
    done
done
launch_core
wait_started
stop_core
