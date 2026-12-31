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
    [ ! -L /data/adb/modules_update ] && [ ! -L "$p" ] || exit 1
    # A manager can move the prepared directory and recreate an empty one.
    # Never look past a partial extraction, hidden marker or symlink.
    if [ ! -e "$p" ]; then
        p=/data/adb/modules/minclash
    elif [ -d "$p" ]; then
        entries=$(find "$p" -mindepth 1 -maxdepth 1 -print) || exit 1
        [ -n "$entries" ] || p=/data/adb/modules/minclash
    fi
    mc_dir_receipt "$p" && exit 0
    [ "$p" = /data/adb/modules/minclash ] && mc_image_receipt
)

mc_dir_receipt() (
    p=$1
    rt=/data/adb/minclash/runtime
    [ -d "$p" ] && [ ! -L "$p" ] && [ ! -L "$p/bootstrap" ] &&
        [ -f "$p/$marker" ] && [ ! -L "$p/$marker" ] &&
        [ -f "$p/install-id" ] && [ ! -L "$p/install-id" ] &&
        [ ! -e "$p/disable" ] && [ ! -L "$p/disable" ] &&
        [ ! -e "$p/remove" ] && [ ! -L "$p/remove" ] || exit 1
    id=$(cat "$p/install-id") || exit 1
    case "$id" in *[!0-9a-f]*) exit 1 ;; esac
    [ "${#id}" = 64 ] && [ "$id" != "$prior_id" ] &&
        [ -f "$p/bootstrap/files.sha256" ] && [ ! -L "$p/bootstrap/files.sha256" ] &&
        cmp -s "$stage/expected" "$p/bootstrap/files.sha256" &&
        [ -d "$rt" ] && [ ! -L "$rt" ] &&
        [ -f "$rt/prepare-$id" ] && [ ! -L "$rt/prepare-$id" ] &&
        [ -f "$rt/latest-install" ] && [ ! -L "$rt/latest-install" ] &&
        { [ "$(cat "$rt/latest-install")" = "$id" ] ||
          { [ -f "$rt/next-install" ] && [ ! -L "$rt/next-install" ] &&
            [ "$(cut -d ' ' -f1 "$rt/next-install")" = "$id" ]; }; } &&
        grep -qx "transaction=$id" "$rt/prepare-$id" &&
        grep -qx "candidate=$candidate" "$rt/prepare-$id"
)

# KernelSU up to 1.0.5 and the KernelSU Next overlayfs build up to 1.1.1
# stage into an ext4 image that is unmounted before the CLI returns (M20).
# The staged files are then unreadable until reboot. Accept only an image
# and installation record written during this command, plus the descriptor
# the installer mirrors after customize.sh succeeds.
mc_image_receipt() (
    img=/data/adb/ksu/modules_update.img
    a=/data/adb/modules/minclash
    rt=/data/adb/minclash/runtime
    [ "${manager:-}" = ksu ] && [ -f "$img" ] && [ ! -L "$img" ] &&
        [ ! "$stage/module.zip" -nt "$img" ] &&
        [ -d "$a" ] && [ ! -L "$a" ] &&
        [ -f "$a/update" ] && [ ! -L "$a/update" ] &&
        [ -f "$a/module.prop" ] && [ ! -L "$a/module.prop" ] &&
        cmp -s "$stage/module.prop" "$a/module.prop" &&
        [ ! -e "$a/disable" ] && [ ! -L "$a/disable" ] &&
        [ ! -e "$a/remove" ] && [ ! -L "$a/remove" ] &&
        [ -d "$rt" ] && [ ! -L "$rt" ] &&
        [ -f "$rt/latest-install" ] && [ ! -L "$rt/latest-install" ] || exit 1
    latest=$(cat "$rt/latest-install") || exit 1
    if [ "$latest" != "${prior_latest:-}" ]; then
        # A first installation issues a new latest-install.
        id=$latest
    else
        # An upgrade issues next-install and keeps latest-install.
        [ -f "$rt/next-install" ] && [ ! -L "$rt/next-install" ] &&
            read -r id prior snapshot < "$rt/next-install" &&
            [ "$id" != "${prior_next:-}" ] && [ "$prior" = "$latest" ] || exit 1
    fi
    case "$id" in *[!0-9a-f]*) exit 1 ;; esac
    [ "${#id}" = 64 ] && [ "$id" != "$prior_id" ] &&
        [ -f "$rt/prepare-$id" ] && [ ! -L "$rt/prepare-$id" ] &&
        [ ! "$stage/module.zip" -nt "$rt/prepare-$id" ] &&
        [ ! "$rt/prepare-$id" -nt "$img" ] &&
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
        unzip -p "$stage/module.zip" module.prop > "$stage/module.prop" || return 1
        # Image-mode managers leave only the installation record readable.
        local record=/data/adb/minclash/runtime
        prior_latest=
        prior_next=
        if [ -f "$record/latest-install" ] && [ ! -L "$record/latest-install" ]; then
            prior_latest=$(cat "$record/latest-install") || return 1
        fi
        if [ -f "$record/next-install" ] && [ ! -L "$record/next-install" ]; then
            prior_next=$(cut -d ' ' -f1 "$record/next-install") || return 1
        fi
    fi
    # App Root output is capped at 32 KiB. Keep the last messages instead
    # of losing the diagnosis behind a verbose extraction listing. The
    # caller's private stage and its EXIT trap own the temporary log.
    local rc=0 log="$stage/installer.log"
    if [ "$manager" = magisk ]; then
        "$installer" --install-module "$stage/module.zip" >"$log" 2>&1 || rc=$?
    else
        "$installer" module install "$stage/module.zip" >"$log" 2>&1 || rc=$?
    fi
    # Never retry via a second manager, including after a partial success.
    if [ "$rc" != 0 ]; then
        tail -c 8192 "$log" >&2 || :
        printf '\n管理器安装命令（%s）退出码 %s。' "$manager" "$rc" >&2
        if [ -n "$marker" ] && mc_receipt 2>/dev/null; then
            echo '已核实本次安装记录，请先在 Root 管理器中核对待生效模块，勿重复安装。' >&2
        else
            echo '未确认本次安装记录，请查看管理器完整安装日志。' >&2
        fi
        return "$rc"
    fi
    if [ -n "$marker" ] && ! mc_receipt; then
        tail -c 8192 "$log" >&2 || :
        printf '\n管理器安装命令（%s）退出码 0，但未确认本次安装记录，请在 Root 管理器中核对模块状态。\n' "$manager" >&2
        return 1
    fi
}
