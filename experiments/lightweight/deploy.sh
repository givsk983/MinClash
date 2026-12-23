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
flock -n 0 <&8 || { task_error=busy; exit 1; }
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
# The payload is removed after preparation. Recheck the remaining bootstrap.
(
    cd "$mod"
    # KernelSU consumes customize.sh after the installer returns.
    if [ "$1" != prepare ] && absent customize.sh; then
        sed '/  payload\/runtime.zip$/d; /  customize\.sh$/d' bootstrap/files.sha256
    else
        sed '/  payload\/runtime.zip$/d' bootstrap/files.sha256
    fi | sha256sum -c - >/dev/null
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
check_install() {
    regular "$1/install-id"
    tx=$(cat "$1/install-id")
    digest "$tx"
    regular "$rt/latest-install"
    current=$(cat "$rt/latest-install")
    digest "$current"
    if [ "$current" != "$tx" ]; then
        [ "$operation" = takeover ] && regular "$rt/next-install" || exit 1
        read -r next prior snapshot_hash < "$rt/next-install"
        [ "$next" = "$tx" ] && [ "$prior" = "$current" ] && digest "$snapshot_hash" || exit 1
    fi
    prepared=$rt/prepare-$tx
    regular "$prepared"
    a=$(sed -n 's/^good=//p' "$rt/prepare-$tx")
    case "$a" in
        -|"$(file_digest "$boot/a.sha256")"|"$(file_digest "$boot/a40.sha256")"|"$(file_digest "$boot/a42.sha256")"|"$(file_digest "$boot/a43.sha256")") ;;
        *) exit 1 ;;
    esac
    record | cmp - "$rt/prepare-$tx"
}
# Authenticate the active package independently of the incoming runtime.
# Managers may already have mirrored the incoming module.prop.
check_active() (
    b=$original
    check_install "$active"
    cd "$active"
    for name in bootstrap/runtime.sha256 bootstrap/b.sha256 module.prop; do
        regular "$name"
        if [ "$name" = module.prop ] && cmp -s module.prop "$mod/module.prop"; then continue; fi
        grep -Fqx "$(file_digest "$name")  $name" bootstrap/files.sha256
    done
    grep -qx layout=split-v1 module.prop
    grep -qx bootstrapApi=1 module.prop
)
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
        reason="Active split installation or identity invalid. Enable the original module and check its installation records."
        available "$active" && [ ! -L "$active" ] && [ ! -L "$active/bootstrap" ] || exit 1
        regular "$active/split-only-test"
        regular "$active/bootstrap/files.sha256"
        regular "$active/bootstrap/runtime.sha256"
        original=$(cut -d ' ' -f1 "$active/bootstrap/runtime.sha256")
        digest "$original"
        check_active
        prior=$(cat "$active/install-id")
        reason="Runtime or rollback verification failed. Check installed components and protection policy in MinClash."
        # The old built-in B will lose its bootstrap manifest on promotion.
        if [ "$original" != "$b" ]; then
            if absent "$rt/$original.sha256"; then
                cp "$active/bootstrap/b.sha256" "$tmp/original"
                mv "$tmp/original" "$rt/$original.sha256"
            else
                regular "$rt/$original.sha256"
                cmp "$active/bootstrap/b.sha256" "$rt/$original.sha256"
            fi
        else
            cmp "$active/bootstrap/b.sha256" "$boot/b.sha256"
        fi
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
    elif [ "$lab" = 1 ] && [ -d "$old" ] && [ ! -L "$old" ] && available "$old" &&
        extra=$(find "$old" -mindepth 1 ! -name module.prop ! -name update -print) && [ -z "$extra" ] &&
        { absent "$old/module.prop" || { regular "$old/module.prop" && cmp -s "$old/module.prop" "$mod/module.prop"; }; } &&
        { absent "$old/update" || regular "$old/update"; }; then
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
            { echo "$size"; cat "$data/config.yaml"; } |
                /system/bin/sh "$rt/versions/$key/control.sh" validate 8>&- >/dev/null
        done
    fi
    reason="Cannot save installation record. Check free space and retry."
    if [ "$upgrade" = 1 ]; then a=-; fi
    tx=$(file_digest /proc/sys/kernel/random/uuid)
    digest "$tx"
    record > "$tmp/prepared"
    mv "$tmp/prepared" "$rt/prepare-$tx"
    # A cancelled manager update can leave a preparation behind. Only the
    # latest complete record is eligible, even if an old directory reappears.
    if [ "$upgrade" = 1 ]; then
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
    check_install "$mod"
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
