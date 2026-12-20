# Only a provisioned disposable Android lab may stage through the manager.
[ "${BOOTMODE:-false}" = true ] && [ "$MODPATH" = /data/adb/modules_update/minclash ] ||
    abort "MinClash requires isolated same-ID staging."
(
    set -eu
    cd /data/adb/minclash || exit 1
    . "$MODPATH/bootstrap/paths.sh" || exit 1
    [ "$lab" = 1 ] && [ "$pending" = "$MODPATH" ] && [ ! -L "$pending" ] || exit 1
    case ",$(getprop ro.product.cpu.abilist)," in *,arm64-v8a,*) ;; *) exit 1 ;; esac
    [ "$(getprop ro.build.version.sdk)" -ge 28 ] || exit 1
    [ -c /dev/tun ] || [ -c /dev/net/tun ] || exit 1
    for tool in flock nohup setsid timeout sha256sum cmp unzip sync; do
        command -v "$tool" >/dev/null || exit 1
    done
    [ -s "$pending/bootstrap/session.dex" ] || exit 1
    chmod 444 "$pending/bootstrap/session.dex" || exit 1
    chmod 755 "$pending"/*.sh "$pending/bootstrap/"*.sh "$pending/bootstrap/protection" || exit 1
    /system/bin/sh "$pending/bootstrap/deploy.sh" prepare || exit 1
    [ -s "$pending/install-id" ] || exit 1
) || abort "MinClash: isolated migration preflight failed. Keep the existing module."
ui_print "MinClash: prepared for the next boot."
