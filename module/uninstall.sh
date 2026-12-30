#!/system/bin/sh
MODDIR=${0%/*}
/system/bin/sh "$MODDIR/control.sh" stop || :
if ! /system/bin/sh "$MODDIR/control.sh" hotspot-off; then
    rm -f /data/adb/minclash/share/on /data/adb/minclash/hotspot-on /data/adb/minclash/hotspot-owned /data/adb/minclash/hotspot-guard-on /data/adb/minclash/tether-dns-owned
fi
/system/bin/sh "$MODDIR/control.sh" protection-off || :
