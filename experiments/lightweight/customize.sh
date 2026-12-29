# Only a provisioned disposable Android lab may stage through the manager.
[ "${BOOTMODE:-false}" = true ] && [ -n "${MODPATH:-}" ] &&
    [ ! -L "${MODPATH%/}" ] && [ ! -L /data/adb/modules_update ] &&
    [ "$(cd -P "$MODPATH" && pwd -P)" = /data/adb/modules_update/minclash ] ||
    abort "MinClash: install the split ZIP in a running Android manager using modules_update/minclash."
(
    set -eu
    MODPATH=/data/adb/modules_update/minclash
    reject() { ui_print "MinClash: $*"; exit 1; }
    cd /data/adb/minclash || exit 1
    . "$MODPATH/bootstrap/paths.sh" || exit 1
    [ "$lab" = 1 ] && [ "$pending" = "$MODPATH" ] && [ ! -L "$pending" ] || exit 1
    case ",$(getprop ro.product.cpu.abilist)," in *,arm64-v8a,*) ;; *) reject "ARM64 Android required. Check the device ABI." ;; esac
    [ "$(getprop ro.build.version.sdk)" -ge 28 ] || reject "Android 9 or newer required."
    [ -c /dev/tun ] || [ -c /dev/net/tun ] || reject "Missing TUN device. Enable kernel TUN support first."
    for tool in flock nohup setsid timeout sha256sum cmp unzip sync; do
        command -v "$tool" >/dev/null || reject "Missing $tool. Check manager BusyBox support."
    done
    [ -s "$pending/bootstrap/session.dex" ] || reject "Incomplete split ZIP. Export it again."
    chmod 444 "$pending/bootstrap/session.dex" || exit 1
    chmod 755 "$pending"/*.sh "$pending/bootstrap/"*.sh "$pending/bootstrap/protection" || exit 1
    ui_print "MinClash: checking runtime, migration and saved profile..."
    report=$(/system/bin/sh "$pending/bootstrap/deploy.sh" prepare 2>&1) || {
        rc=$?
        [ -z "$report" ] || ui_print "$report"
        ui_print "MinClash: migration preflight failed (exit $rc)."
        exit 1
    }
    [ -s "$pending/install-id" ] || reject "Missing installation receipt."
) || abort "MinClash: installation stopped. Check the error above, staging permissions and available storage. Keep the existing module."
ui_print "MinClash: prepared for the next boot."
