# The caller supplies a verified module.zip and root-env.sh from APK assets.
mc_help() {
    local output
    mc_tool "$2" || return 1
    if [ "$1" = magisk ]; then
        output=$(timeout 3 "$2" -h 2>&1) || :
        case "$output" in *--install-module*) ;; *) return 1 ;; esac
        timeout 3 "$2" -v >/dev/null 2>&1 || return 1
    else
        output=$(timeout 3 "$2" module --help 2>&1) || return 1
        printf '%s\n' "$output" | grep -Eq '(^|[[:space:]])install([[:space:]]|$)' || return 1
    fi
}

mc_pick() {
    local family="$1" file preferred=
    shift
    # Bind mounts and symlinks can expose the same daemon under several
    # names. Prefer the one backing su over an earlier, stale executable.
    if [ -n "$su_id" ]; then
        for file in "$@"; do
            [ -f "$file" ] && [ "$(stat -Lc %d:%i "$file")" = "$su_id" ] || continue
            preferred=$file
            break
        done
    fi
    for file in "$preferred" "$@"; do
        [ -n "$file" ] && mc_help "$family" "$file" || continue
        if [ -n "$manager" ] && [ "$manager" != "$family" ]; then
            echo '检测到多个可用的 Root 管理器，无法确认当前来源。请导出 ZIP 交给当前管理器安装。' >&2
            return 1
        fi
        manager=$family
        installer=$file
        break
    done
    return 0
}

mc_select() {
    local family su_id su_path
    family=$(mc_family)
    su_path=$(mc_su) && su_id=$(stat -Lc %d:%i "$su_path") || su_id=
    manager=
    installer=
    case "$family" in
        ksu|unknown) mc_pick ksu /data/adb/ksud /data/adb/ksu/bin/ksud "$(command -v ksud)" || return 1 ;;
    esac
    case "$family" in
        ap|unknown) mc_pick ap /data/adb/apd /data/adb/ap/bin/apd "$(command -v apd)" || return 1 ;;
    esac
    case "$family" in
        magisk|unknown) mc_pick magisk "$(command -v magisk)" /sbin/magisk /debug_ramdisk/magisk /data/adb/magisk/magisk || return 1 ;;
    esac
    if [ -z "$installer" ]; then
        echo '未确认当前 Root 管理器支持安装模块。请导出 ZIP 交给支持模块的管理器安装。仅提供 su 的 SKRoot 可使用独立模式。' >&2
        return 1
    fi
}

# Only accept a fresh receipt tied to this ZIP. A manager can move it
# into modules before returning. An earlier active installation is not proof.
mc_receipt() (
    p=/data/adb/modules_update/minclash
    if [ ! -e "$p" ] && [ ! -L "$p" ]; then p=/data/adb/modules/minclash; fi
    rt=/data/adb/minclash/runtime
    [ -d "$p" ] && [ ! -L "$p" ] && [ ! -L "$p/bootstrap" ] &&
        [ -f "$p/$marker" ] && [ ! -L "$p/$marker" ] &&
        [ -f "$p/install-id" ] && [ ! -L "$p/install-id" ] &&
        [ ! -e "$p/disable" ] && [ ! -e "$p/remove" ] || exit 1
    id=$(cat "$p/install-id") || exit 1
    case "$id" in *[!0-9a-f]*) exit 1 ;; esac
    [ "${#id}" = 64 ] && [ "$id" != "$prior_id" ] &&
        [ -f "$p/bootstrap/files.sha256" ] && [ ! -L "$p/bootstrap/files.sha256" ] &&
        cmp -s "$stage/expected" "$p/bootstrap/files.sha256" &&
        { [ "$(cat "$rt/latest-install")" = "$id" ] ||
          [ "$(cut -d ' ' -f1 "$rt/next-install")" = "$id" ]; } &&
        grep -qx "transaction=$id" "$rt/prepare-$id" &&
        grep -qx "candidate=$candidate" "$rt/prepare-$id"
)

mc_install() {
    mc_select || return 1
    prior_id=
    if [ -n "$marker" ]; then
        active=/data/adb/modules/minclash
        if [ -e "$active/install-id" ] || [ -L "$active/install-id" ]; then
            [ -f "$active/install-id" ] && [ ! -L "$active/install-id" ] || return 1
            prior_id=$(cat "$active/install-id") || return 1
        fi
        unzip -p "$stage/module.zip" bootstrap/files.sha256 > "$stage/expected" || return 1
    fi
    # Never try another manager after an installation has been attempted.
    if [ "$manager" = magisk ]; then
        "$installer" --install-module "$stage/module.zip" || return 1
    else
        "$installer" module install "$stage/module.zip" || return 1
    fi
    if [ -n "$marker" ]; then
        mc_receipt || { echo '未确认本次安装记录，请在 Root 管理器中核对模块状态。' >&2; return 1; }
    fi
}
