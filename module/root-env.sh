if [ -f "${MODDIR:-.}/.app-managed" ]; then
    BB=/system/bin/toybox
elif [ "${APATCH:-}" = true ] && [ -x /data/adb/ap/bin/busybox ]; then
    BB=/data/adb/ap/bin/busybox
elif [ "${KSU:-}" = true ] && [ -x /data/adb/ksu/bin/busybox ]; then
    BB=/data/adb/ksu/bin/busybox
elif [ -x /data/adb/ap/bin/busybox ]; then
    BB=/data/adb/ap/bin/busybox
elif [ -x /data/adb/ksu/bin/busybox ]; then
    BB=/data/adb/ksu/bin/busybox
elif [ -x /data/adb/magisk/busybox ]; then
    BB=/data/adb/magisk/busybox
else
    BB=/system/bin/toybox
fi

has_applet() {
    if [ "$BB" = /system/bin/toybox ]; then
        [ -x "/system/bin/$1" ]
    else
        "$BB" --list | grep -qx "$1"
    fi
}

lock_fd() {
    case "${1:-}" in ''|*[!0-9]*) return 1 ;; esac
    if [ -x /system/bin/flock ]; then
        # Android mksh closes exec-opened descriptors across exec unless redirected.
        case "$1" in
            6) /system/bin/flock -n 6 6>&6 ;;
            7) /system/bin/flock -n 7 7>&7 ;;
            8) /system/bin/flock -n 8 8>&8 ;;
            9) /system/bin/flock -n 9 9>&9 ;;
            *) return 1 ;;
        esac
    else
        "$BB" flock -n "$1"
    fi
}

wait_lock_fd() {
    local remaining=$2
    while ! lock_fd "$1"; do
        [ "$remaining" -gt 0 ] || return 1
        remaining=$((remaining - 1))
        sleep 0.1
    done
}

has_timeout() { [ -x /system/bin/timeout ] || has_applet timeout; }

run_with_timeout() {
    if [ -x /system/bin/timeout ]; then
        /system/bin/timeout -s KILL "$@"
    else
        "$BB" timeout -s KILL "$@"
    fi
}
