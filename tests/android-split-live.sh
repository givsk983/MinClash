#!/system/bin/sh
set -eu
umask 077
here=$PWD
case "$here" in /data/local/tmp/minclash-live.????????) ;; *) exit 1 ;; esac
[ "$(readlink /proc/self/ns/mnt)" != "$1" ] && [ "$(readlink /proc/self/ns/net)" != "$2" ] || exit 1
[ -z "$(ip -o link show up)" ] || exit 1
mount -o rprivate none /
mkdir -p adb/ksu/bin adb/modules adb/modules_update adb/minclash
cp /data/adb/ksu/bin/busybox adb/ksu/bin/
printf %s "$here" > adb/witness
mount -o bind "$here/adb" /data/adb
[ "$(cat /data/adb/witness)" = "$here" ] || exit 1
if [ -f standalone.sh ]; then
    # Only the freshly bound lab tree may be rearranged here.
    mv adb/ksu lab-ksu
    rmdir adb/modules
    mkdir standalone
    chmod 700 tun_probe dns
    cd standalone
    echo "$PWD" > /data/adb/minclash/.trial-isolation
    ln -s ../tun_probe tun_probe
    ln -s ../dns rust_root_tun_dns
    ln -s /data/adb/minclash/standalone/bin/meow meow
    ln -s /data/adb/minclash/standalone/bin/libc++_shared.so libc++_shared.so
    exec sh ../standalone.sh "$(sha256sum ../module.zip | cut -d ' ' -f1)"
fi
data=/data/adb/minclash
mod=/data/adb/modules/minclash
pending=/data/adb/modules_update/minclash
rt=$data/runtime
state=$rt/state
bb=/data/adb/ksu/bin/busybox
chmod 700 "$bb" tun_probe dns
echo split-v1 > "$data/.split-lab"
unzip -q legacy.zip -d "$mod"
chmod 755 "$mod"/*.sh "$mod"/bin/*
unzip -q split.zip -d "$pending"
cp trial.yaml "$data/config.yaml"
cat >> "$data/config.yaml" <<'EOF'
rules: ['DST-PORT,43893,TrialSocks', 'IP-CIDR,192.0.2.77/32,DIRECT,no-resolve', 'IP-CIDR6,2001:db8:ffff::77/128,DIRECT,no-resolve', 'MATCH,REJECT']
proxies:
  - name: TrialSocks
    type: socks5
    server: 192.0.2.77
    port: 43892
    udp: true
  - name: LoopSocks
    type: socks5
    server: localhost
    port: 43894
proxy-groups:
  - name: TrialLock
    type: select
    proxies: [TrialPick]
  - name: TrialPick
    type: select
    proxies: [TrialSocks, DIRECT]
EOF
ctl() { sh "$mod/control.sh" "$@"; }
deploy() { (cd "$data"; sh "$mod/bootstrap/deploy.sh" "$@"); }
task() { (cd "$data"; sh "$mod/bootstrap/task.sh" "$@"); }
cleanup() {
    rc=$?
    trap - EXIT
    set +e
    if [ "$rc" != 0 ]; then cat "$state"; ctl status | grep -E '^(state|update_phase|core_running|controller_ready|tun4)='; echo "failure rc=$rc"; fi
    ctl stop >/dev/null 2>&1
    for p in $children ${proxy:-} ${dns_loop:-} ${dns_peer:-} ${probing:-}; do kill "$p" 2>/dev/null; done
    exit "$rc"
}
children=
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
ip link set lo up
unshare -n sleep 290 &
peer=$!
children=$peer
in_peer() { nsenter -t "$peer" -n -- "$@"; }
i=0
while [ "$(readlink /proc/$peer/ns/net)" = "$(readlink /proc/self/ns/net)" ]; do
    i=$((i+1)); [ "$i" -lt 100 ]; sleep 0.02
done
in_peer ip link set lo up
in_peer ip -4 addr add 192.0.2.77/32 dev lo
in_peer ip -6 addr add 2001:db8:ffff::77/128 dev lo nodad
ip link add patha type veth peer name peera
ip link set peera netns "$peer"
ip link set patha up
in_peer ip link set peera up
ip -4 addr add 198.18.1.1/30 dev patha
in_peer ip -4 addr add 198.18.1.2/30 dev peera
ip -6 addr add fd73:1::1/64 dev patha nodad
in_peer ip -6 addr add fd73:1::2/64 dev peera nodad
routes() {
    ip -4 route "$1" default via 198.18.1.2 dev patha metric 50
    ip -6 route "$1" default via fd73:1::2 dev patha metric 50
}
routes add
mkdir peer-home peer-http
echo 'Root TUN proxy payload' > peer-http/trial
printf 'mode: direct\nallow-lan: true\nbind-address: 192.0.2.77\nsocks-port: 43892\nexternal-controller-unix: %s/peer.sock\n' "$here" > peer-home/config.yaml
nsenter -t "$peer" -n -- ./tun_probe serve > peer.log 2>&1 &
children="$children $!"
nsenter -t "$peer" -n -- "$bb" httpd -f -p 192.0.2.77:43893 -h "$here/peer-http" &
children="$children $!"
nsenter -t "$peer" -n -- env LD_LIBRARY_PATH="$mod/bin" "$mod/bin/meow" -d "$here/peer-home" >proxy.log 2>&1 &
proxy=$!
download() {
    curl -fsS --max-time 3 --unix-socket "$here/peer.sock" http://localhost/minclash/statistics |
        sed -n 's/.*"downloadTotal":\([0-9][0-9]*\).*/\1/p'
}
traffic() {
    ip route get 192.0.2.77 | grep -q 'dev minclash0 '
    ./tun_probe baseline
    ./dns
    total=$(download)
    [ "$(curl -fsS --max-time 3 --noproxy '*' http://192.0.2.77:43893/trial)" = 'Root TUN proxy payload' ]
    [ "$(download)" -gt "$total" ]
}
choose_uid() {
    # Same unique, Internet-capable system UID selection as rust-root-tun-check.sh.
    set -- $(awk '$2 >= 10000 && $2 < 20000 {
        count[$2]++; names[$2]=$1; inet[$2]=($6 ~ /(^|,)3003(,|$)/)
    } END {for (uid in count) if (count[uid]==1 && inet[uid] && names[uid] ~ /^com\.android\./)
        print names[uid], uid}' /data/system/packages.list)
    app_uid=
    while [ "$#" -gt 1 ]; do
        if ./tun_probe uid "$2" allow >uid-probe.log 2>&1; then
            app_package=$1 app_uid=$2
            break
        fi
        shift 2
    done
    [ -n "$app_uid" ]
}
if [ -f client.sh ]; then
    . ./client.sh
    (
        export stage="$here/client-stage" MODDIR="$mod" ACTIVE_PROP="$mod/module.prop"
        mkdir "$stage"
        cp split.zip "$stage/module.zip"
        sh CHECK_STAGE.sh
        [ -z "$(sh MANAGER_STATUS.sh)" ] || exit 1
        touch "$pending/.unknown"
        if sh CHECK_STAGE.sh >/dev/null; then exit 1; fi
        rm "$pending/.unknown"
    )
    client_stage old
fi
echo 'Starting old module'
ctl start
i=0
until ctl status | grep -qx state=running; do i=$((i+1)); [ "$i" -lt 40 ]; sleep 0.25; done
traffic
identity=$(cat "$data/core.pid")
abort() { echo "$*" >&2; exit 1; }
ui_print() { echo "$*"; }
export MODPATH=$pending BOOTMODE=true
( . "$pending/customize.sh" )
if [ -f client.sh ]; then
    if stage="$here/client-stage" sh CHECK_STAGE.sh >/dev/null; then exit 1; fi
    MODDIR="$mod" ACTIVE_PROP="$mod/module.prop" sh MANAGER_STATUS.sh | grep -qx 'pending=1.3.3-test'
    echo 'PASS: client distinguishes incomplete extraction and staged update'
fi
# Reproduce KernelSU's staging behavior, then replace the staged package.
cp "$pending/module.prop" "$mod/module.prop"
touch "$mod/update"
mv "$pending" first-stage
unzip -q split.zip -d "$pending"
( . "$pending/customize.sh" )
rm "$pending/customize.sh"
[ "$(cat "$data/core.pid")" = "$identity" ]
traffic
echo 'PASS: preparation preserved old service'
if [ -f migration ]; then
    choose_uid
    digest=$(ctl protection-get | sed -n 's/.*"digest":"\([0-9a-f]*\)".*/\1/p')
    [ "${#digest}" = 64 ]
    printf '{"expected":"%s","policy":{"version":1,"apps":[{"package":"%s","uid":%s,"target":"TrialLock"}]}}\n' "$digest" "$app_package" "$app_uid" | ctl protection-set
    i=0
    until ctl status | grep -qx state=running; do i=$((i+1)); [ "$i" -lt 50 ]; sleep 0.2; done
    ctl status | grep -qx protection_armed=1
    ./tun_probe uid "$app_uid" proxy
    ctl boot-off
fi
ctl stop
if [ -f client.sh ]; then client_stage pending; fi
mv "$mod" old
mv "$pending" "$mod"
if [ -f migration ]; then
    # The candidate was intact at preparation. Damage only the private copy.
    bad=$(cut -d ' ' -f1 "$mod/bootstrap/runtime.sha256")
    [ "${#bad}" = 64 ]
    chmod 600 "$rt/versions/$bad/bin/meow"
    ctl protection-early
    ./tun_probe uid "$app_uid" deny
    deploy takeover
    grep -qx phase=rollback "$state"
    grep -qx "failed=$bad" "$state"
    ctl boot
    [ ! -e "$data/core.pid" ]
    ./tun_probe uid "$app_uid" deny
    ctl boot-on
    ctl boot
    i=0
    until ctl status | grep -qx state=running; do i=$((i+1)); [ "$i" -lt 50 ]; sleep 0.25; done
    ctl status | grep -qx running_revision=44
    ctl status | grep -qx protection_armed=1
    ./tun_probe uid "$app_uid" proxy
    traffic
    echo 'PASS: 1.3.2 fallback, latest boot preference and early UID protection'
    exit 0
fi
deploy takeover
deploy takeover
field() { sed -n "s/^$1=//p" "$state"; }
key() { sha256sum "$1" | cut -d ' ' -f1; }
stamp() { sha256sum "$mod/module.prop" "$mod/install-id" /proc/sys/kernel/random/boot_id "$data/config.yaml"; }
before=$(stamp)
check() {
    [ "$(field phase)" = confirmed ] && [ "$(field good)" = "$1" ] && [ "$(field selected)" = "$1" ] || exit 1
    read -r pid rest < "$data/core.pid"
    [ "$(readlink /proc/$pid/exe)" = "$rt/versions/$1/bin/meow" ]
    [ ! -e "$pending" ] && [ "$(stamp)" = "$before" ] || exit 1
    ctl status | grep '^core_session='
    traffic
    echo "PASS: confirmed $1"
}
first=$(field candidate)
ctl boot
check "$first"
if [ -f client.sh ]; then
    ctl stop
    client_stage split
    exit 0
fi
# A manager-only bootstrap fix must preserve the running version and transaction.
initial=$(key "$state")
identity=$(cat "$data/core.pid")
unzip -q split.zip -d "$pending"
( . "$pending/customize.sh" )
cmp "$pending/install-id" "$mod/install-id"
[ "$(key "$state")" = "$initial" ] && [ "$(cat "$data/core.pid")" = "$identity" ] || exit 1
mv "$pending" repair-stage
echo 'PASS: bootstrap repair preserves state and core'
ctl mode-rule
curl -fsS --unix-socket "$data/control.sock" -X PUT -H 'Content-Type: application/json' -d '{"name":"DIRECT"}' http://localhost/proxies/TrialPick >/dev/null
CLASSPATH="$mod/bootstrap/session.dex" app_process /system/bin io.minclash.app.SessionCheck capture >/dev/null
submit() {
    job=$(key /proc/sys/kernel/random/uuid)
    task submit "$job" "$@" >/dev/null
    i=0
    while :; do
        result=$(task query "$job")
        case "$result" in
            *task_status=done*) break ;;
            *task_status=running*) i=$((i+1)); [ "$i" -lt 150 ]; sleep 0.15 ;;
            *) echo "$result"; exit 1 ;;
        esac
    done
}
prepare() {
    id=$(key /proc/sys/kernel/random/uuid)
    mkdir -p "$rt/inbox/$id"
    cp "$1.zip" "$rt/inbox/$id/runtime.zip"
    cp "$1.sha256" "$rt/inbox/$id/c.sha256"
    (exec 8<"$rt/update.lock"; flock -n 0 <&8) || { echo 'update lock leaked'; exit 1; }
    task submit "$id" update "$(field transaction)" "$(key "$1.zip")" "$(key "$1.sha256")" >/dev/null
    i=0
    until task query "$id" | grep -qx task_status=done; do
        i=$((i+1)); [ "$i" -lt 60 ] || { task query "$id"; exit 1; }; sleep 0.2
    done
    [ "$(field phase)" = prepared ]
}
if [ -f recovery ]; then
    # All state mutations below are confined to the disposable mount.
    [ "$(cat /data/adb/witness)" = "$PWD" ] || exit 1
    ctl stop
    prepare second
    saved=$(key "$state")
    touch "$mod/disable"
    if ctl start; then exit 1; fi
    [ ! -e "$data/core.pid" ] && [ "$(key "$state")" = "$saved" ] || exit 1
    rm "$mod/disable"
    routes del
    ctl start
    [ "$(field phase)" = verifying ] && [ "$(field result)" = offline ] || exit 1
    # Preserve the real verifying snapshot and simulate a different boot ID.
    ctl stop
    [ ! -e "$data/core.pid" ]
    routes add
    sed -i "s/^boot=.*/boot=$(key /proc/sys/kernel/random/uuid)/" "$state"
    cp "$state" interrupted
    touch "$data/boot-off"
    ctl boot
    [ "$(field phase)" = rollback ] && [ "$(field good)" = "$first" ] || exit 1
    [ ! -e "$data/core.pid" ]
    rm "$data/boot-off"
    cp interrupted "$state"
    ctl boot
    [ "$(field phase)" = rollback ] && [ "$(field result)" = interrupted ] || exit 1
    [ "$(field good)" = "$first" ]
    read -r pid rest < "$data/core.pid"
    [ "$(readlink /proc/$pid/exe)" = "$rt/versions/$first/bin/meow" ]
    traffic
    echo "PASS: simulated reboot during verification honors latest boot preference"
    ctl stop
    cp interrupted "$state"
    other=$(field candidate)
    [ "$other" = "$(key second.zip)" ]
    chmod 600 "$rt/versions/$first/bin/meow" "$rt/versions/$other/bin/meow"
    if ctl boot; then exit 1; fi
    [ "$(field phase)" = repair ] && [ ! -e "$data/core.pid" ] || exit 1
    ctl status | grep -qx update_phase=repair
    if ctl start; then exit 1; fi
    if deploy restore "$(field transaction)"; then exit 1; fi
    [ "$(field phase)" = repair ] && [ ! -e "$data/core.pid" ] || exit 1
    # Simulate restoring the verified good file, then request explicit repair.
    chmod 755 "$rt/versions/$first/bin/meow"
    submit restore "$(field transaction)"
    [ "$(field phase)" = stable ] && [ ! -e "$data/core.pid" ] || exit 1
    ctl start
    i=0
    until ctl status | grep -qx state=running; do i=$((i+1)); [ "$i" -lt 60 ]; sleep 0.25; done
    traffic
    echo "PASS: failed pair stops, refuses invalid recovery and resumes after explicit repair"
    exit 0
fi
if [ -f switching.zip ]; then
    for phase in switching fault verifying; do
        rm -f adb/wake adb/waiting
        prepare "$phase"
        job=$(key /proc/sys/kernel/random/uuid)
        task submit "$job" apply "$id" >/dev/null
        i=0
        if [ "$phase" = fault ]; then
            until grep -q ' restoring ' "$rt/tasks/$job/progress"; do
                i=$((i+1)); [ "$i" -lt 800 ]; sleep 0.05
            done
            [ "$(field phase)" = switching ]
        else
            until [ -e adb/waiting ]; do
                i=$((i+1)); [ "$i" -lt 500 ]; sleep 0.1
            done
            [ "$(field phase)" = "$phase" ]
        fi
        worker=$(task query "$job" | sed -n 's/^worker_pid=//p')
        case "$worker" in ''|0|1|*[!0-9]*) exit 1 ;; esac
        [ "$(readlink "/proc/$worker/ns/net")" = "$(readlink /proc/self/ns/net)" ]
        [ "$(readlink "/proc/$worker/ns/mnt")" = "$(readlink /proc/self/ns/mnt)" ]
        tr '\000' '\n' < "/proc/$worker/cmdline" | grep -qx "$job"
        kill -KILL "$worker"
        touch adb/wake
        i=0
        until task query "$job" | grep -qx task_status=interrupted; do
            i=$((i+1)); [ "$i" -lt 60 ]; sleep 0.1
        done
        deploy watch
        deploy watch
        if [ "$phase" != verifying ]; then
            [ "$(field phase)" = rollback ] && [ "$(field good)" = "$first" ] || exit 1
            traffic
        else
            check "$(key verifying.zip)"
        fi
        echo "PASS: worker interrupted in $phase and recovered twice"
    done
    exit 0
fi
if [ -f protection-check.sh ]; then
    control=$mod/control.sh
    socket=$data/control.sock
    trial_data=$data
    log=$data/core.log
    no_go=1
    cp "$data/config.yaml" app-profile.yaml
    ln -s dns rust_root_tun_dns
    ln -s "$here/old/bin/meow" meow
    export LD_LIBRARY_PATH=$here/old/bin
    started() { ctl status | grep -qx controller_ready=1; }
    start_rust() { ctl start; }
    send_profile() { { wc -c < "$2"; cat "$2"; } | ctl "$1"; }
    reload_profile() (
        exec 4<"$rt/update.lock"
        flock -s -n 0 <&4
        dir=$(ctl runtime-dir)
        bytes=$(wc -c < "$1")
        { printf '%s\n%s\n%s\n' "$bytes" "$bytes" "$(key "$data/config.yaml")"; cat "$1" "$1"; } |
            "$dir/bin/live-profile" "$mod" "$data" "$bb" 4>&-
    )
    choose_uid
    protected_switch() {
        prepare "$1"
        before_packets=$(direct_packets)
        (
            while [ ! -e "$here/probes.done" ]; do
                ./tun_probe uid "$app_uid" proxy >>probe.log 2>&1 || :
                sleep 0.05
            done
        ) &
        probing=$!
        submit apply "$id"
        touch probes.done
        wait "$probing"
        probing=
        rm probes.done
        [ "$(field phase)" = "$2" ]
        [ "$(direct_packets)" = "$before_packets" ]
        ./tun_probe uid "$app_uid" proxy
        echo "PASS: protected switch $2"
    }
    curl -fsS --unix-socket "$socket" -X PUT -H 'Content-Type: application/json' -d '{"name":"TrialSocks"}' http://localhost/proxies/TrialPick >/dev/null
    . ./protection-check.sh
    exit 0
fi
for label in second third; do
    identity=$(cat "$data/core.pid")
    prev=$(field good)
    prepare "$label"
    [ "$(cat "$data/core.pid")" = "$identity" ]
    submit apply "$id"
    [ "$(field previous)" = "$prev" ]
    check "$(key "$label.zip")"
    curl -fsS --unix-socket "$data/control.sock" http://localhost/proxies/TrialPick | grep -q '"now":"DIRECT"'
done
echo 'PASS: two live updates'
ctl stop
submit rollback "$(field transaction)"
[ ! -e "$data/core.pid" ]
submit cancel "$(field transaction)"
[ "$(field phase)" = stable ]
submit rollback "$(field transaction)"
[ ! -e "$data/core.pid" ]
ctl start
check "$(key second.zip)"
echo 'PASS: stopped rollback, cancellation and next start'
ctl stop
submit rollback "$(field transaction)"
routes del
ctl start
[ "$(field phase)" = verifying ] && [ "$(field result)" = offline ] || exit 1
[ "$(field good)" = "$(key second.zip)" ]
routes add
i=0
until ctl status | grep -qx state=running; do i=$((i+1)); [ "$i" -lt 40 ]; sleep 0.25; done
deploy watch
check "$(key third.zip)"
echo 'PASS: offline resume'
prepare fault
submit apply "$id"
[ "$(field phase)" = rollback ] && [ "$(field failed)" = "$(key fault.zip)" ] || exit 1
[ "$(field good)" = "$(key third.zip)" ]
traffic
echo 'PASS: real service restored after rejected start'
(
    exec 8<"$rt/update.lock"
    flock -n 0 <&8
    if ctl mode-direct; then exit 1; fi
)
ctl mode-rule
ctl stop
touch "$mod/remove"
sh "$mod/uninstall.sh"
[ ! -e "$state" ] && [ -s "$data/config.yaml" ] || exit 1
echo 'PASS: uninstall preserved config'
