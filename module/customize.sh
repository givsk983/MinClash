if [ "${BOOTMODE:-false}" != true ]; then
    abort "Install this module from KernelSU, APatch, or Magisk."
fi

if [ -f "$MODPATH/rust-only-test" ]; then
    abort "The Rust-only test archive runs in the isolated Android test harness."
fi

case ",$(getprop ro.product.cpu.abilist)," in
    *,arm64-v8a,*) ;;
    *) abort "MinClash requires ARM64 (arm64-v8a)." ;;
esac

sdk=$(getprop ro.build.version.sdk)
case "$sdk" in ''|*[!0-9]*) sdk=0 ;; esac
if [ "$sdk" -lt 28 ]; then
    abort "MinClash requires Android 9 or newer."
fi

. "$MODPATH/root-env.sh"
[ -x "$BB" ] || abort "Root manager BusyBox unavailable: $BB"
if ! [ -x /system/bin/flock ] && ! has_applet flock; then
    abort "Neither Android nor the root manager provides flock."
fi
if ! has_timeout; then
    abort "Neither Android nor the root manager provides timeout."
fi
for applet in nohup sha256sum mktemp stat cmp awk sort head tail; do
    if ! has_applet "$applet"; then
        abort "Root manager BusyBox is missing required applet: $applet"
    fi
done

if [ -f "$MODPATH/rust-standalone" ]; then
    for required in rust-default rust-trial.sh bin/meow bin/protection bin/libc++_shared.so; do
        [ -f "$MODPATH/$required" ] || abort "Missing Rust module file: $required"
    done
    [ ! -e "$MODPATH/bin/mihomo" ] || abort "Unexpected Go binary in Rust module."
else
    set_perm "$MODPATH/bin/mihomo" 0 0 0755
fi
set_perm "$MODPATH/bin/socket-request" 0 0 0755
set_perm "$MODPATH/bin/live-profile" 0 0 0755
if [ -f "$MODPATH/rust-trial.sh" ]; then
    set_perm "$MODPATH/bin/protection" 0 0 0755
    set_perm "$MODPATH/rust-trial.sh" 0 0 0755
    set_perm "$MODPATH/bin/meow" 0 0 0755
    set_perm "$MODPATH/bin/libc++_shared.so" 0 0 0644
fi
set_perm "$MODPATH/control.sh" 0 0 0755
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
ui_print "Module installed. Reboot, then open MinClash to import a profile."
