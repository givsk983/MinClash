# Also packaged as an APK asset. Only the installer probes daemon commands.
mc_su() {
    local file
    for file in /system/bin/su /system/xbin/su /sbin/su "$(command -v su)"; do
        [ -n "$file" ] && mc_tool "$file" || continue
        echo "$file"
        return 0
    done
    return 1
}

mc_family() {
    local k=0 a=0 version su_path
    case "${KSU:-}" in true|1) k=1 ;; esac
    case "${APATCH:-}" in true|1) a=1 ;; esac
    # Some APatch installers also export Magisk compatibility variables.
    case "$k$a" in
        10) echo ksu; return ;;
        01) echo ap; return ;;
    esac
    su_path=$(mc_su) && version=$(timeout 2 "$su_path" -v 2>/dev/null) || version=
    case "$version" in
        *APatch*|*APATCH*|*FolkPatch*|*Aster*) echo ap ;;
        *KernelSU*|*KSU*|*SukiSU*|*YukiSU*|*BakaSU*|*FinaSU*|*KazeSU*|*SakiSU*|*KOWSU*|*XECKernel*) echo ksu ;;
        *MAGISK*|*Magisk*|*Kitsune*) echo magisk ;;
        *SKRoot*|*SkRoot*|*SKROOT*|*skroot*) echo standalone ;;
        *)
            if [ "$k$a" = 11 ]; then echo conflict
            elif [ -n "${MAGISK_VER_CODE:-}" ]; then echo magisk
            else echo unknown; fi ;;
    esac
}

# PATH aliases must resolve to a root-controlled executable, never a file
# in an app's storage, a module's staging tree or /data/local/tmp.
mc_tool() {
    local real mode
    [ -f "$1" ] && [ -x "$1" ] || return 1
    real=$(readlink -f "$1") || return 1
    case "$real" in
        /data/adb/ksud|/data/adb/apd|/data/adb/ksu/bin/*|/data/adb/ap/bin/*|/data/adb/magisk/*|/system/bin/*|/system/xbin/*|/sbin/*|/debug_ramdisk/*) ;;
        *) return 1 ;;
    esac
    mode=$(stat -c %u:%a "$real") || return 1
    case "$mode" in 0:*[2367]?|0:*[2367]) return 1 ;; 0:*) return 0 ;; *) return 1 ;; esac
}

mc_busybox() {
    local bb list applet
    case "$1" in
        ksu) bb=/data/adb/ksu/bin/busybox ;;
        ap) bb=/data/adb/ap/bin/busybox ;;
        magisk) bb=/data/adb/magisk/busybox ;;
        *) return 1 ;;
    esac
    mc_tool "$bb" || return 1
    list=$(timeout 2 "$bb" --list 2>/dev/null | tr '\n' ' ') || return 1
    for applet in sh nohup sha256sum mktemp stat cmp awk sort head tail; do
        case " $list " in *" $applet "*) ;; *) return 1 ;; esac
    done
    timeout 2 "$bb" sh -c ':' >/dev/null 2>&1 || return 1
    echo "$bb"
}

if [ "${mc_probe_only:-}" != 1 ]; then
    BB=/system/bin/toybox
    if [ ! -f "${MODDIR:-.}/.app-managed" ]; then
        if [ "${MINCLASH_BUSYBOX_SHELL:-}" = 1 ]; then
            case "$(readlink /proc/$$/exe)" in
                /data/adb/ksu/bin/busybox|/data/adb/ap/bin/busybox|/data/adb/magisk/busybox)
                    BB=$(readlink /proc/$$/exe) ;;
            esac
        fi
        if [ "$BB" = /system/bin/toybox ]; then
            BB=$(mc_busybox "$(mc_family)") || BB=/system/bin/toybox
        fi
    fi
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
