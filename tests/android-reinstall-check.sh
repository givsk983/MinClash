#!/system/bin/sh
# Run exclusively under android-reinstall-check.py. Only the mock CLI below
# is reachable from mc_install. No service, reboot or real manager commands.
set -eu
base=$PWD
case "$base" in /data/local/tmp/minclash-reinstall.????????) ;; *) exit 1 ;; esac
[ "$(id -u)" = 0 ] && [ -n "$1" ] && [ -n "$2" ] || exit 1
for ns in mnt net; do
    here=$(readlink /proc/self/ns/$ns)
    [ -n "$here" ] && [ "$here" != "$(readlink /proc/1/ns/$ns)" ] &&
        [ "$here" != "$1" ] && [ "$here" != "$2" ] || exit 1
done
mount -o rprivate none /
if grep -q ' shared:' /proc/self/mountinfo; then exit 2; fi
mkdir -p adb/modules adb/modules_update adb/ksu/bin
cp /data/adb/ksu/bin/busybox adb/ksu/bin/busybox
chmod 700 adb/ksu/bin/busybox
echo "$base" > adb/witness
mount -o bind "$base/adb" /data/adb
guard() {
    [ "$(cat /data/adb/witness)" = "$base" ] &&
        [ "$(stat -c %d:%i adb)" = "$(stat -c %d:%i /data/adb)" ] || exit 3
}
guard
active=/data/adb/modules/minclash
pending=/data/adb/modules_update/minclash
data=/data/adb/minclash
rt=$data/runtime
export base
export PATH=/system/bin
export BOOTMODE=true MODPATH=$pending
cat > mock-manager <<'EOF'
#!/system/bin/sh
set -e
[ "$(cat /data/adb/witness)" = "$base" ] && [ "$MODPATH" = /data/adb/modules_update/minclash ] || exit 3
case "$1" in
    --install-module) zip=$2 ;;
    module) [ "$2" = install ] || exit 4; zip=$3 ;;
    *) exit 5 ;;
esac
echo "$1" >> "$base/calls"
echo '- Extracting module files'
case "$behavior" in
    quiet) echo '  inflating: split-production'; exit 23 ;;
    verbose) yes 'inflating: bootstrap/fixture' | head -n 2000; echo 'MinClash: V01 fixture'; exit 17 ;;
esac
unzip -oq "$zip" -d "$MODPATH"
[ "$behavior" != noreceipt ] || exit 0
if [ "$engine" = busybox ]; then
    ASH_STANDALONE=1 /data/adb/ksu/bin/busybox sh "$base/source-customize"
else
    /system/bin/sh "$base/source-customize"
fi
if [ "$behavior" = late ]; then exit 19; fi
if [ "$behavior" = promote ]; then
    mv "$MODPATH" /data/adb/modules/minclash
    mkdir "$MODPATH"
fi
EOF
cat > source-customize <<'EOF'
abort() { echo "$*" >&2; exit 1; }
ui_print() { echo "$*"; }
. "$MODPATH/customize.sh"
EOF
chmod 700 mock-manager
export engine=system behavior=normal KSU=true
mc_probe_only=1
. ./root-env.sh
. ./manager_install.sh
# Pin a private executable even if the device has a second manager on PATH.
mc_select() { installer=$base/mock-manager; manager=$family; }
stage=$base
marker=split-production
candidate=$(unzip -p module.zip bootstrap/runtime.sha256 | cut -d ' ' -f1)
attempt() (
    guard
    . ./CHECK_STAGE.sh
    mc_install
)
expect_error() {
    if attempt > report 2>&1; then echo "unexpected success $1"; exit 6; else status=$?; fi
    [ "$status" = "${2:-1}" ] || { echo "unexpected exit: $status"; exit 20; }
    grep -q "$1" report || { tail -c 480 report; exit 7; }
}
family=ksu
if [ "${3:-}" = diagnostics ]; then
    /system/bin/sh manager-test.sh
    behavior=quiet
    expect_error '退出码 23' 23
    behavior=verbose
    expect_error 'V01 fixture' 17
    [ "$(wc -c <report)" -lt 30000 ]
    behavior=noreceipt
    expect_error '安装记录'
    [ "$(wc -l <calls)" -eq 3 ]
    mv "$pending" "$base/no-receipt"
    behavior=promote
    attempt
    [ -f "$active/install-id" ] && [ -d "$pending" ] || exit 8
    prior_id=
    touch "$pending/.unexpected"
    if mc_receipt; then exit 21; fi
    rm "$pending/.unexpected"
    for flag in disable remove; do
        ln -s missing "$active/$flag"
        if mc_receipt; then exit 28; fi
        rm "$active/$flag"
    done
    prior_id=$(cat "$active/install-id")
    if mc_receipt; then exit 9; fi
    mv "$active" "$base/promoted"
    mv "$data" "$base/first-data"
    rmdir "$pending"
    behavior=late
    expect_error '已核实本次安装记录' 19
    [ -s "$pending/install-id" ] || exit 22
    echo 'PASS: nonzero exit after valid receipt still reported'
    echo 'PASS: quiet error, verbose tail, missing receipt, early promotion and stale receipt'
    exit 0
fi
cat > profile <<'YAML'
mode: rule
allow-lan: false
ipv6: true
tun:
  enable: true
  device: minclash0
  stack: mips
  mtu: 1500
  auto-route: true
  auto-detect-interface: true
  auto-redirect: false
  strict-route: true
  inet6-address: ['fdfe:dcba:9876::1/126']
  iproute2-table-index: 20882
  iproute2-rule-index: 8800
  dns-hijack: ['any:53', 'tcp://any:53']
rules: ['MATCH,REJECT']
YAML
for rev in 51 49 50; do
    guard
    family=ksu engine=system
    unset MAGISK_VER_CODE
    export KSU=true
    if [ "$rev" = 49 ]; then
        family=magisk engine=busybox
        unset KSU
        export MAGISK_VER_CODE=30000
        mkdir -p adb/magisk
        cp adb/ksu/bin/busybox adb/magisk/busybox
    fi
    if [ "$rev" = 50 ]; then engine=busybox; fi
    echo "CASE r$rev $family $engine"
    # ZIP order puts five manifests and deploy.sh before files.sha256.
    mkdir -p "$pending/bootstrap"
    for name in a.sha256 a40.sha256 a42.sha256 a43.sha256 b.sha256 deploy.sh; do
        unzip -p "r$rev.zip" "bootstrap/$name" > "$pending/bootstrap/$name"
        if ! ( . ./CHECK_STAGE.sh ); then echo "r$rev blocked after $name"; exit 30; fi
        ASH_STANDALONE=1 stage="$base" marker=split-production /data/adb/ksu/bin/busybox sh ./CHECK_STAGE.sh
    done
    touch "$pending/.unknown"
    if ( . ./CHECK_STAGE.sh ) >/dev/null; then exit 31; fi
    rm "$pending/.unknown"
    unzip -p module.zip bootstrap/deploy.sh > "$pending/bootstrap/deploy.sh"
    if ( . ./CHECK_STAGE.sh ) >/dev/null; then exit 32; fi
    mv "$pending" "$base/early-$rev"
    # Interrupted extraction of the prior published package, before its
    # install-id was issued. Never remove these files on the App side.
    unzip -q "r$rev.zip" -d "$pending"
    rm "$pending/uninstall.sh"
    if ! ( . ./CHECK_STAGE.sh ); then echo "Retry of r$rev extraction blocked"; exit 25; fi
    for name in install-id .hidden disable remove; do
        touch "$pending/$name"
        if ( . ./CHECK_STAGE.sh ) >/dev/null; then exit 26; fi
        rm "$pending/$name"
    done
    cp "$pending/bootstrap/files.sha256" saved-manifest
    echo invalid >> "$pending/bootstrap/files.sha256"
    if ( . ./CHECK_STAGE.sh ) >/dev/null; then exit 29; fi
    cp saved-manifest "$pending/bootstrap/files.sha256"
    cp "$pending/module.prop" saved-prop
    echo modified >> "$pending/module.prop"
    if ( . ./CHECK_STAGE.sh ) >/dev/null; then exit 27; fi
    cp saved-prop "$pending/module.prop"
    mv "$pending" "$base/partial-$rev"
    mkdir -m 700 "$data"
    printf '%s\n' '{"version":1,"apps":[],"strictDns":false,"dnsProxy":"","bootstrap":false}' > policy
    cp policy "$data/protection.json"
    ./mock-manager module install "$base/r$rev.zip"
    mv "$pending" "$active"
    (cd "$data" && /system/bin/sh "$active/bootstrap/deploy.sh" takeover)
    key=$(sed -n 's/^candidate=//p' "$rt/state")
    [ "${#key}" = 64 ] || exit 10
    sed -e 's/^phase=prepared/phase=confirmed/' -e "s/^selected=-/selected=$key/" \
        -e "s/^good=-/good=$key/" -e 's/^candidate=.*/candidate=-/' "$rt/state" > before
    cp before "$rt/state"
    cp "$rt/latest-install" latest
    mv "$active" "$base/removed-$rev"
    if [ "$rev" != 50 ]; then
        mkdir "$active"
        cp "removed-$rev/module.prop" "$active"
        touch "$active/skip_mount"
    fi
    cp profile "$data/config.yaml"
    if [ "$rev" = 51 ]; then
        echo invalid > "$data/config.yaml"
        expect_error V01
        [ ! -e "$pending/install-id" ] && [ ! -e "$rt/next-install" ] || exit 11
        cmp before "$rt/state" && cmp latest "$rt/latest-install" || exit 12
        mv "$pending" "$base/rejected"
        cp profile "$data/config.yaml"
    fi
    mv "$base/partial-$rev" "$pending"
    attempt || { echo "install failed"; exit 13; }
    if [ "$family" = magisk ]; then
        [ "$(tail -n 1 calls)" = --install-module ] || exit 15
    else
        [ "$(tail -n 1 calls)" = module ] || exit 16
    fi
    cmp profile "$data/config.yaml"
    cmp policy "$data/protection.json"
    cmp before "$rt/state"
    cmp latest "$rt/latest-install"
    cmp "removed-$rev/bootstrap/b.sha256" "$rt/$key.sha256"
    if attempt > report 2>&1; then exit 14; fi
    if [ -d "$active" ]; then mv "$active" "$base/placeholder-$rev"; fi
    mv "$pending" "$active"
    (cd "$data" && /system/bin/sh "$active/bootstrap/deploy.sh" takeover)
    grep -qx "good=$key" "$rt/state"
    grep -qx "candidate=$candidate" "$rt/state"
    cmp "$active/install-id" "$rt/latest-install"
    cmp profile "$data/config.yaml"
    cmp policy "$data/protection.json"
    tx=$(cat "$active/install-id")
    (cd "$data" && /system/bin/sh "$active/bootstrap/deploy.sh" cancel "$tx") >/dev/null
    grep -qx phase=stable "$rt/state"
    grep -qx "selected=$key" "$rt/state"
    grep -qx 'candidate=-' "$rt/state"
    cmp profile "$data/config.yaml"
    cmp policy "$data/protection.json"
    mv "$active" "$base/module-$rev"
    mv "$data" "$base/data-$rev"
    echo "PASS r$rev prepare, receipt, preserved policy/profile and cancellation to verified old runtime"
done
