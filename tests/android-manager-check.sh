#!/system/bin/sh
# Run in nova-check's private mount tree. No manager install command is called.
set -eu
case "$PWD" in /data/local/tmp/minclash-nova.????????|/data/local/tmp/minclash-reinstall.????????) ;; *) exit 1 ;; esac
[ "$(cat /data/adb/witness)" = "$PWD" ] && [ "$(stat -c %d:%i adb)" = "$(stat -c %d:%i /data/adb)" ] || exit 1
unset KSU APATCH MAGISK_VER_CODE MINCLASH_BUSYBOX_SHELL
mc_probe_only=1
. ./root-env.sh
. ./manager_install.sh
timeout() {
    if [ "$2" = /system/bin/su ]; then echo "$identity"; return; fi
    /system/bin/timeout "$@"
}
mkdir -p adb/ap/bin adb/magisk
cp adb/ksu/bin/busybox adb/ap/bin/
cp adb/ksu/bin/busybox adb/magisk/
cat > adb/ksud <<'EOF'
#!/system/bin/sh
[ "$*" = 'module --help' ] || exit 1
echo '  install  Install module <ZIP>'
EOF
cp adb/ksud adb/apd
cp adb/ksud adb/ksu/bin/ksud
cat > adb/magisk/magisk <<'EOF'
#!/system/bin/sh
case "$*" in -h) echo '  --install-module ZIP'; exit 1 ;; -v) echo '30:MAGISK' ;; *) exit 1 ;; esac
EOF
chmod 755 adb/ksud adb/apd adb/ksu/bin/ksud adb/magisk/magisk adb/ap/bin/busybox adb/magisk/busybox
export PATH=/data/adb/magisk:/system/bin
check() {
    identity=$1
    mc_select
    [ "$installer" = "$2" ] && [ "$(mc_busybox "$manager")" = "$3" ] || { echo "FAIL $identity $installer"; exit 1; }
}
for v in KernelSU KernelSU-Next SukiSU-Nova SukiSU-Ultra BakaSU ReSukiSU KOWSU RKSU MKSU YukiSU FinaSU KazeSU SakiSU XECKernel; do
    check "3.3:$v" /data/adb/ksud /data/adb/ksu/bin/busybox
done
for v in APatch Aster FolkPatch; do check "$v" /data/adb/apd /data/adb/ap/bin/busybox; done
for v in MAGISK Magisk-Alpha Kitsune; do check "$v" /data/adb/magisk/magisk /data/adb/magisk/busybox; done
echo 'PASS simultaneous KSU/AP/Magisk CLI and BusyBox fixtures'
(
    mc_su() { echo /data/adb/ksu/bin/ksud; }
    KSU=true
    check KernelSU /data/adb/ksu/bin/ksud /data/adb/ksu/bin/busybox
)
echo 'PASS same-family stale daemon bypassed by su file identity'
identity=unknown
if mc_select 2>/dev/null; then exit 1; fi
identity=SKRoot
if mc_select 2>/dev/null; then exit 1; fi
echo '#!/system/bin/sh
echo "  uninstall  Uninstall module"' > adb/ksud
check KernelSU /data/adb/ksu/bin/ksud /data/adb/ksu/bin/busybox
mv adb/ksu/bin/ksud adb/ksu/bin/disabled
if mc_select 2>/dev/null; then exit 1; fi
cp adb/ksud adb/ap/bin/busybox
if mc_busybox ap; then exit 1; fi
echo 'PASS conflicts, su only, unavailable install, CLI fallback, invalid BusyBox'
mv adb/ap ap-mock
mv adb/magisk magisk-mock
mv adb/ksud ksud-mock
mv adb/apd apd-mock
