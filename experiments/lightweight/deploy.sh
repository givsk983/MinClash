#!/system/bin/sh
# Explicit isolated fixture only. The host authenticates the whole input before extraction.
set -eu
umask 077
. "${0%/*}/paths.sh"
reason="Unsafe installation paths or standalone conflict. Check manager and standalone installations."
case "$1" in
    prepare) mod=$pending
        trap 'if [ "$?" != 0 ]; then echo "MinClash: $reason" >&2; fi' EXIT ;;
    start|boot|watch|apply|restore|takeover|update|retry|cancel|rollback|recover) mod=$active ;;
    *) exit 1 ;;
esac
absent() { [ ! -e "$1" ] && [ ! -L "$1" ]; }
regular() { [ -f "$1" ] && [ ! -L "$1" ] && [ "$(stat -c %h "$1")" = 1 ]; }
available() { absent "$1/disable" && absent "$1/remove"; }
file_digest() { sha256sum "$1" | cut -d ' ' -f1; }
digest() {
    case "$1" in *[!0-9a-f]*) return 1 ;; esac
    [ "${#1}" = 64 ]
}
if [ "$lab" = 1 ] && [ "$1" = prepare ]; then
    absent "$rt" || { [ -d "$rt" ] && [ ! -L "$rt" ]; } || exit 1
    mkdir -p "$rt/versions" "$rt/staging"
fi
for dir in "$mod" "$mod/bootstrap" "$data" "$rt" "$rt/versions" "$rt/staging"; do
    [ -d "$dir" ] && [ ! -L "$dir" ] || exit 1
done
regular "$mod/split-only-test" && absent "$data/standalone" || exit 1
reason="Module disabled or marked for removal. Enable it and cancel removal first."
available "$mod" || { task_error=disabled; exit 1; }
reason="Update lock unavailable. Wait for the current operation and retry."
absent "$rt/update.lock" || regular "$rt/update.lock" || exit 1
# Android mksh may close descriptors above 2 on exec. Lock a duplicate of
# the same open file description while the parent retains descriptor 8.
exec 8>"$rt/update.lock"
# Session starts outlast short shared holders such as App control requests
# (M17). Toybox flock has no timeout, so poll for about 8 seconds. Update
# tasks keep failing fast and report busy through their receipt.
tries=1
case "$1" in start|boot|watch) [ "${0##*/}" = task.sh ] || tries=80 ;; esac
# The watchdog found no supervisor. A protection change restarts it while the
# bootstrap holds a shared lock, and the new one runs before that lock is
# released. Taking the exclusive lock anyway failed the App's next command (M23).
supervisor_alive() (
    regular "$data/daemon.pid" && read -r pid stamp started backend < "$data/daemon.pid" || exit 1
    case "$pid$stamp" in ''|*[!0-9]*) exit 1 ;; esac
    [ -n "$pid" ] && [ -n "$stamp" ] || exit 1
    read -r boot_now < /proc/sys/kernel/random/boot_id && [ "$started" = "$boot_now" ] &&
        read -r info 2>/dev/null < "/proc/$pid/stat" || exit 1
    set -- ${info##*) }
    [ "$#" -ge 20 ] && [ "$1" != Z ] && [ "${20}" = "$stamp" ]
)
# Only where watch would just restart a lost session. While an update is
# switching or verifying, it resumes or rolls back a trial that runs with a
# live supervisor.
restart_done() {
    [ "$1" = watch ] && regular "$rt/state" &&
        grep -Eqx 'phase=(stable|confirmed|rollback|prepared)' "$rt/state" && supervisor_alive
}
until flock -n 0 <&8; do
    if restart_done "$1"; then exit 0; fi
    tries=$((tries-1))
    if [ "$tries" -le 0 ]; then
        task_error=busy
        case "$1" in start|boot|watch) printf 'MinClash: %s\nMINCLASH_BUSY\n' "$reason" >&2 ;; esac
        exit 1
    fi
    sleep 0.1
done
# The restart may have finished just before the lock was released.
if restart_done "$1"; then exit 0; fi
if [ "${0##*/}" = task.sh ]; then
    # The job lock protects this private scratch directory across attempts.
    mkdir "$job/work"
    tmp=$job/work
else
    tmp=$(mktemp -d "$rt/staging/version.XXXXXXXX")
    cleanup() {
        if [ "$?" != 0 ] && [ "$operation" = prepare ]; then echo "MinClash: $reason" >&2; fi
        rm -rf -- "$tmp"
    }
    operation=$1
    trap cleanup EXIT
    task_progress() { :; }
fi
reason="Package integrity check failed. Re-export the full split ZIP."
task_progress checking
boot=$mod/bootstrap
# A manager staging the next package copies its module.prop over the active
# one until reboot. Only accept that exact copy. These operations never read
# the active descriptor, and every other active file is still checked.
# Image-mode managers unmount the staged package before returning (M20).
# Its prepare left a copy of the incoming descriptor beside next-install.
# Only accept that copy while the upgrade is still waiting for takeover.
# The manager commits the image after prepare returns, so an image older
# than the copy is left over from an earlier install or failed commit.
image_mirror() (
    absent "$pending" && regular "$staged_image" && regular "$mod/update" &&
        regular "$rt/latest-install" && regular "$rt/next-install" || exit 1
    read -r staged prior rest < "$rt/next-install" || exit 1
    digest "$staged" && [ "$prior" = "$(cat "$rt/latest-install")" ] &&
        regular "$rt/descriptor-$staged" && [ ! "$rt/descriptor-$staged" -nt "$staged_image" ] &&
        cmp -s "$mod/module.prop" "$rt/descriptor-$staged"
)
mirrored=0
if [ "$1" != prepare ] && [ ! -L "$pending" ] && regular "$mod/module.prop"; then
    if regular "$pending/module.prop" && cmp -s "$mod/module.prop" "$pending/module.prop"; then
        mirrored=1
    elif image_mirror; then
        mirrored=1
    fi
fi
# The payload is removed after preparation. Recheck the remaining bootstrap.
(
    cd "$mod"
    # KernelSU consumes customize.sh after the installer returns.
    if [ "$1" != prepare ] && absent customize.sh; then
        sed '/  payload\/runtime.zip$/d; /  customize\.sh$/d' bootstrap/files.sha256
    else
        sed '/  payload\/runtime.zip$/d' bootstrap/files.sha256
    fi | if [ "$mirrored" = 1 ]; then sed '/  module\.prop$/d'; else cat; fi | sha256sum -c - >/dev/null
)
b=$(cut -d ' ' -f1 "$boot/runtime.sha256")
digest "$b"
a=$(file_digest "$boot/a.sha256")
digest "$a"
. "$boot/state.sh"
manifest_dir=$boot
verify_version() (
    dir=$rt/versions/$2
    [ -d "$dir" ] && [ ! -L "$dir" ] && [ ! -L "$dir/bin" ] || exit 1
    regular "$dir/.owned" && [ "$(cat "$dir/.owned")" = "$2" ] || exit 1
    cd "$dir" || exit 1
    # This function also runs in conditionals where errexit is suppressed.
    count=0
    while read -r sum name; do
        regular "$name" || exit 1
        case "$name" in
            *.so) mode=644 ;;
            *.sh|bin/*) mode=755 ;;
            *) mode=644 ;;
        esac
        [ "$(stat -c %a "$name")" = "$mode" ] || exit 1
        count=$((count + 1))
    done < "$manifest_dir/$1.sha256"
    # Only the bin directory and .owned are outside the manifest.
    [ "$(find . -mindepth 1 | wc -l)" -eq $((count + 2)) ] || exit 1
    sha256sum -c "$manifest_dir/$1.sha256" >/dev/null || exit 1
    [ "$(bin/live-profile --protocol)" = 1 ] || exit 1
    bin/protection "$data" policy > "$tmp/$1.policy" || exit 1
    cmp "$tmp/expected.policy" "$tmp/$1.policy"
)
publish() {
    stage=$tmp/$1
    (cd "$stage" && sha256sum -c "$manifest_dir/$1.sha256" >/dev/null)
    chmod 644 "$stage"/*.* "$stage"/rust-default "$stage"/rust-standalone "$stage"/bin/*
    chmod 755 "$stage/bin" "$stage"/*.sh "$stage"/bin/meow "$stage"/bin/socket-request "$stage"/bin/live-profile "$stage"/bin/protection
    printf %s "$2" > "$stage/.owned"
    if absent "$rt/versions/$2"; then mv "$stage" "$rt/versions/$2"; fi
    verify_version "$1" "$2"
}
record() {
    printf 'format=1\nphase=%s\nselected=%s\ngood=%s\nprevious=-\ncandidate=%s\nfailed=%s\ntransaction=%s\nboot=-\nsession=-\ngeneration=-\nintent=stop\nresult=%s\n' \
        "${1:-prepared}" "$a" "$a" "${2:-$b}" "${3:--}" "$tx" "${4:-none}"
}
verify_key() (
    case "$1" in
        "$(file_digest "$boot/a.sha256")") verify_version a "$1" ;;
        "$(file_digest "$boot/a40.sha256")") verify_version a40 "$1" ;;
        "$(file_digest "$boot/a42.sha256")") verify_version a42 "$1" ;;
        "$(file_digest "$boot/a43.sha256")") verify_version a43 "$1" ;;
        "$b") verify_version b "$b" ;;
        *)
            digest "$1" && regular "$rt/$1.sha256" || exit 1
            manifest_dir=$rt
            verify_version "$1" "$1" ;;
    esac
)
if [ "$1" = prepare ]; then chmod 755 "$boot/protection"; fi
reason="Cannot read protection policy. Check protection settings and logs before retrying."
"$boot/protection" "$data" policy > "$tmp/expected.policy"
case "$1" in
    start|boot|watch|apply|restore)
        [ "$lab" = 1 ] || exit 1
        . "$boot/session.sh"
        exit 0 ;;
    prepare|takeover) ;;
    *) . "$boot/offline.sh"; exit 0 ;;
esac
placeholder() {
    [ -d "$1" ] && [ ! -L "$1" ] && available "$1" || return 1
    extra=$(find "$1" -mindepth 1 ! -name module.prop ! -name update ! -name skip_mount -print) || return 1
    [ -z "$extra" ] || return 1
    for marker in update skip_mount; do
        absent "$1/$marker" || { regular "$1/$marker" && [ ! -s "$1/$marker" ]; } || return 1
    done
    absent "$1/module.prop" && return 0
    regular "$1/module.prop" || return 1
    cmp -s "$1/module.prop" "$mod/module.prop" && return 0
    # Exact published split descriptors 1.3.3 through 1.3.13. These are
    # only metadata. check_install and released_manifest still verify state.
    # Add every published descriptor here, including pre-releases (M10).
    case "$(file_digest "$1/module.prop")" in
        baed5cdd0830df2562155afc602d9a66e1ce1d95128c565474f94c103ed1c7f1|\
        44e1951582d24b6555d82812a28d90b70734bac5946288404c9fa8cfecdf2d97|\
        6d87e16fe1027809f347fe456d349c7849de2be51f4de4e70c3a50dd0fe05de2|\
        779aa575894f662b25c1ef7dfb08c94bc356a213e0e445ccb66d4f97356e766e|\
        d51c9adf194fc641ae80891c5019a7e4c298462908ea16cb9580cce7d01dffe9|\
        1be9504f47804dd124954351f8345f5873abdd10fafcb20dcac514f91013e7e3|\
        d46b7e2fec6d7fbabde84d6838b7562c8fa2ce069e0aaec7afc80db6b031e6c6|\
        ecd9598a72511c91cbaec9243b9608a1b2aab96ab6c4484f196231864bbe8edc|\
        6910970d255871e34d1b88016f58fecd6be68683f4703979fc6c2ce584f88a1a|\
        471d9d469187d0d8aaff336d5d6037feabb04f5d6eb75f84ce3ad8ec346291b2|\
        1a3afafe5ea06ef3e09799fa5763ed2d083a4a8cbca28e12ee965b2ccce0da23) return 0 ;;
        *) return 1 ;;
    esac
}
# A removed bootstrap cannot clean up PID files on the next boot. Accept
# only complete save_pid records that provably belong to another boot.
absent_or_prior_boot() (
    absent "$1" && exit 0
    regular "$1" && [ "$(stat -c %s "$1")" -le 96 ] || exit 1
    read -r pid stamp recorded backend < "$1" || exit 1
    case "$pid" in ''|0*|*[!0-9]*) exit 1 ;; esac
    case "$stamp" in ''|*[!0-9]*) exit 1 ;; esac
    case "$backend" in ''|rust|go) ;; *) exit 1 ;; esac
    printf '%s %s %s%s\n' "$pid" "$stamp" "$recorded" "${backend:+ $backend}" | cmp -s - "$1" || exit 1
    read -r running < /proc/sys/kernel/random/boot_id || exit 1
    uuid='[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'
    printf '%s\n' "$running" | grep -Eqx "$uuid" || exit 1
    printf '%s\n' "$recorded" | grep -Eqx "$uuid" || exit 1
    [ "$recorded" != "$running" ]
)
check_install() {
    reason="I01 latest-install 缺失或无效"
    regular "$rt/latest-install"
    current=$(cat "$rt/latest-install")
    digest "$current"
    if [ "$1" = - ]; then
        tx=$current
    else
        reason="I02 原模块 install-id 缺失或无效"
        regular "$1/install-id"
        tx=$(cat "$1/install-id")
        digest "$tx"
    fi
    reason="I03 install-id 与最新安装记录不符"
    if [ "$current" != "$tx" ]; then
        [ "$operation" = takeover ] && regular "$rt/next-install" || exit 1
        read -r next prior snapshot_hash < "$rt/next-install"
        [ "$next" = "$tx" ] && [ "$prior" = "$current" ] && digest "$snapshot_hash" || exit 1
    fi
    reason="I04 缺少有效的 prepare 安装记录"
    prepared=$rt/prepare-$tx
    regular "$prepared"
    if [ "$1" = - ]; then
        reason="I05 prepare 中的 candidate 无效"
        original=$(sed -n 's/^candidate=//p' "$prepared")
        digest "$original"
    else
        original=$2
    fi
    reason="I06 prepare 中的恢复版本不受支持"
    a=$(sed -n 's/^good=//p' "$rt/prepare-$tx")
    case "$a" in
        -|"$(file_digest "$boot/a.sha256")"|"$(file_digest "$boot/a40.sha256")"|"$(file_digest "$boot/a42.sha256")"|"$(file_digest "$boot/a43.sha256")") ;;
        *) exit 1 ;;
    esac
    reason="I07 prepare 内容与安装记录不符"
    record prepared "$original" | cmp - "$prepared"
}
# Authenticate the active package independently of the incoming runtime.
# Managers may already have mirrored the incoming module.prop.
check_active() {
    reason="A03 原模块标记缺失或无效"
    check_source_marker || exit 1
    reason="A04 原模块 files.sha256 缺失或无效"
    regular "$active/bootstrap/files.sha256"
    reason="A05 原模块 runtime.sha256 缺失或无效"
    regular "$active/bootstrap/runtime.sha256"
    original=$(cut -d ' ' -f1 "$active/bootstrap/runtime.sha256")
    digest "$original"
    check_install "$active" "$original"
    for name in bootstrap/runtime.sha256 bootstrap/b.sha256 module.prop; do
        reason="A06 原模块 $name 校验失败"
        regular "$active/$name"
        if [ "$name" = module.prop ] && cmp -s "$active/module.prop" "$mod/module.prop"; then continue; fi
        grep -Fqx "$(file_digest "$active/$name")  $name" "$active/bootstrap/files.sha256"
    done
    reason="A07 原模块布局或 bootstrapApi 不兼容"
    grep -qx layout=split-v1 "$active/module.prop"
    grep -qx bootstrapApi=1 "$active/module.prop"
}
check_pointers() {
    for key in "$good" "$(field previous)" "$candidate"; do
        if [ "$key" != - ]; then verify_key "$key" || exit 1; fi
    done
}
# A cancelled update must leave latest-install and the active state usable.
# Only the matching promoted bootstrap may consume next-install.
upgrade=0
if [ "$1" = prepare ]; then
    reason="Invalid staging directory or payload. Re-export the split ZIP and retry."
    absent "$mod/install-id"
    (cd "$mod" && sha256sum -c bootstrap/runtime.sha256 >/dev/null)
    mkdir "$tmp/b"
    state=$rt/state
    if ! absent "$state"; then
        reason="Invalid runtime state. Check runtime recovery in MinClash before flashing."
        [ "$lab" = 1 ] && regular "$state" && read_state || exit 1
        case "$phase" in
            confirmed|stable|rollback) digest "$good" ;;
            prepared) ;;
            switching|verifying) reason="Runtime trial in progress. Finish verification or restore in MinClash first."; exit 1 ;;
            *) exit 1 ;;
        esac
        reason="A01 原模块目录或 bootstrap 路径异常"
        [ ! -L "$active" ] && [ ! -L "$active/bootstrap" ] || exit 1
        reason="A02 请先启用原模块并取消卸载"
        available "$active"
        if absent "$active" || placeholder "$active"; then
            reason="R01 core.pid 或 daemon.pid 属于本次开机或记录异常，请先停止服务并检查运行状态"
            absent_or_prior_boot "$data/core.pid" && absent_or_prior_boot "$data/daemon.pid" || exit 1
            check_install -
            original_manifest=$boot/b.sha256
            if [ "$original" != "$b" ]; then
                reason="R02 无法验证原安装版本的发布清单"
                original_manifest=$tmp/released.sha256
                released_manifest "$original" > "$original_manifest"
            fi
        else
            check_active
            original_manifest=$active/bootstrap/b.sha256
        fi
        prior=$tx
        reason="R03 原版本清单冲突或无法保存"
        # The old built-in B will lose its bootstrap manifest on promotion.
        if [ "$original" != "$b" ]; then
            if absent "$rt/$original.sha256"; then
                cp "$original_manifest" "$tmp/original"
                mv "$tmp/original" "$rt/$original.sha256"
            else
                regular "$rt/$original.sha256"
                cmp "$original_manifest" "$rt/$original.sha256"
            fi
        else
            cmp "$original_manifest" "$boot/b.sha256"
        fi
        reason="Runtime or rollback verification failed. Check installed components and protection policy in MinClash."
        check_pointers
        if [ "$candidate" != - ] && [ "$candidate" != "$b" ] &&
            { [ "$candidate" != "$original" ] || [ "$(field transaction)" != "$prior" ]; }; then
            reason="Another runtime is prepared. Apply or cancel it in MinClash first."
            exit 1
        fi
        reason="Refusing downgrade or failed candidate. Use runtime management in MinClash to roll back or retry."
        [ "$(field failed)" != "$b" ]
        revision=$(sed -n 's/^revision=//p' "$mod/module.prop")
        for key in "$good" "$candidate"; do
            [ "$key" != - ] || continue
            [ "$(sed -n 's/^revision=//p' "$rt/versions/$key/module.prop")" -le "$revision" ]
        done
        upgrade=1
        a=$good
    elif absent "$old"; then
        a=-
    elif [ "$lab" = 1 ] && placeholder "$old"; then
        # Empty manager placeholder, including a repeated pre-reboot install.
        a=-
    else
        reason="Unsupported or modified legacy module. Enable an intact Rust r40, r42, r43 or r44 first. Back up before changing installation type."
        available "$old" && [ ! -L "$old" ] && [ ! -L "$old/bin" ] || exit 1
        for mark in bin/mihomo .app-managed rust-only-test split-only-test; do absent "$old/$mark" || exit 1; done
        regular "$old/module.prop"
        prop=$old/module.prop
        # KernelSU mirrors the pending descriptor into the active directory.
        # On a replacement only use a previously authenticated recovery copy.
        if [ "$lab" = 1 ] && cmp -s "$prop" "$mod/module.prop"; then
            reason="Manager mirrored module.prop but no verified recovery copy was found. Restore the original Rust module before migrating."
            regular "$rt/latest-install"
            prior=$(cat "$rt/latest-install")
            digest "$prior"
            regular "$rt/prepare-$prior"
            saved=$(sed -n 's/^good=//p' "$rt/prepare-$prior")
            digest "$saved"
            verify_key "$saved" || exit 1
            prop=$rt/versions/$saved/module.prop
        fi
        reason="Legacy files do not match a supported release. Restore the original unmodified Rust module before migrating."
        case "$(sed -n 's/^revision=//p' "$prop")" in
            40) suffix=40 ;;
            42) suffix=42 ;;
            43) suffix=43 ;;
            44) suffix= ;;
            *) exit 1 ;;
        esac
        a=$(file_digest "$boot/a$suffix.sha256")
        digest "$a"
        mkdir -p "$tmp/a/bin"
        while read -r sum name; do
            regular "$old/$name" || exit 1
            if [ "$name" = module.prop ]; then cp "$prop" "$tmp/a/$name"
            else cp "$old/$name" "$tmp/a/$name"
            fi
        done < "$boot/recovery$suffix.sha256"
        (cd "$tmp/a" && sha256sum -c "$boot/recovery$suffix.sha256" >/dev/null)
        mv "$tmp/a/control.sh" "$tmp/a/legacy-control.sh"
        cp "$boot/legacy-control.sh" "$tmp/a/control.sh"
        if [ -n "$suffix" ]; then mv "$tmp/a" "$tmp/a$suffix"; fi
        publish "a$suffix" "$a"
    fi
    reason="Runtime verification failed. Check free space, ZIP integrity and protection policy."
    unzip -q "$mod/payload/runtime.zip" -d "$tmp/b"
    publish b "$b"
    reason="Existing configuration failed validation. Check the profile in MinClash before retrying."
    if [ "$lab" = 1 ] && [ -s "$data/config.yaml" ]; then
        regular "$data/config.yaml"
        size=$(wc -c < "$data/config.yaml")
        [ "$size" -le 2097152 ]
        for key in "$a" "$b"; do
            [ "$key" != - ] || continue
            # SukiSU Nova can create the active directory only after prepare.
            # Released runtimes map absolute versions/* paths to that directory.
            # Run only the offline validator locally when it doesn't exist yet.
            reason="A02 请先启用模块并取消卸载"
            available "$mod" && available "$active" && [ ! -L "$active" ] || exit 1
            reason="V01 已保存的配置校验失败，请查看上方错误。"
            { echo "$size"; cat "$data/config.yaml"; } | (
                if absent "$active"; then
                    cd "$rt/versions/$key" || exit 1
                    /system/bin/sh ./control.sh validate
                else
                    /system/bin/sh "$rt/versions/$key/control.sh" validate
                fi
            ) 8>&- >/dev/null
        done
    fi
    reason="A02 请先启用模块并取消卸载"
    available "$mod" && available "$active" && [ ! -L "$active" ] || exit 1
    reason="Cannot save installation record. Check free space and retry."
    if [ "$upgrade" = 1 ]; then a=-; fi
    tx=$(file_digest /proc/sys/kernel/random/uuid)
    digest "$tx"
    record > "$tmp/prepared"
    mv "$tmp/prepared" "$rt/prepare-$tx"
    # A cancelled manager update can leave a preparation behind. Only the
    # latest complete record is eligible, even if an old directory reappears.
    if [ "$upgrade" = 1 ]; then
        # An image-mode manager mirrors this descriptor into the active module
        # and hides the staged copy until reboot. Keep the exact copy first.
        cp "$mod/module.prop" "$tmp/descriptor"
        mv "$tmp/descriptor" "$rt/descriptor-$tx"
        printf '%s %s %s\n' "$tx" "$prior" "$(file_digest "$state")" > "$tmp/latest"
        absent "$rt/next-install" || regular "$rt/next-install" || exit 1
        mv "$tmp/latest" "$rt/next-install"
    else
        absent "$rt/latest-install" || regular "$rt/latest-install" || exit 1
        printf %s "$tx" > "$tmp/latest"
        mv "$tmp/latest" "$rt/latest-install"
    fi
    printf %s "$tx" > "$mod/install-id"
    rm "$mod/payload/runtime.zip"
    if [ "$lab" = 1 ]; then sync; fi
else
    check_install "$mod" "$b"
    state=$rt/state
    if ! absent "$state"; then
        regular "$state" && read_state || exit 1
        [ "$current" != "$tx" ] || exit 0
        check_pointers
        # Never overwrite intervening state. Replaying after a power loss
        # between the two renames also lands here with a different digest.
        if [ "$(file_digest "$state")" = "$snapshot_hash" ] && [ "$good" != "$b" ] &&
            { [ "$candidate" != "$b" ] || [ "$(field transaction)" = "$current" ]; } && verify_version b "$b"; then
            sed -e 's/^phase=.*/phase=prepared/' -e "s/^candidate=.*/candidate=$b/" \
                -e "s/^transaction=.*/transaction=$tx/" -e 's/^result=.*/result=none/' "$state" > "$tmp/state"
            (state=$tmp/state; read_state)
            mv "$tmp/state" "$state"
            sync
        fi
        printf %s "$tx" > "$tmp/latest"
        mv "$tmp/latest" "$rt/latest-install"
        sync
        exit 0
    fi
    [ "$current" = "$tx" ] || exit 1
    if [ "$a" != - ] && ! verify_key "$a"; then
        a=-
        record repair - "$b" invalid > "$tmp/state"
    elif verify_version b "$b"; then
        record > "$tmp/state"
    elif [ "$a" = - ]; then
        record repair - "$b" invalid > "$tmp/state"
    else
        record rollback - "$b" invalid > "$tmp/state"
    fi
    available "$mod" && [ "$(cat "$mod/install-id")" = "$tx" ] || exit 1
    mv "$tmp/state" "$rt/state"
    if [ "$lab" = 1 ]; then sync; fi
fi
