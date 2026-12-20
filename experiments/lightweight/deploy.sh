#!/system/bin/sh
# Explicit isolated fixture only. The host authenticates the whole input before extraction.
set -eu
umask 077
. "${0%/*}/paths.sh"
case "$1" in
    prepare) mod=$pending ;;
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
available "$mod" || { task_error=disabled; exit 1; }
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
    trap 'rm -rf -- "$tmp"' EXIT
    task_progress() { :; }
fi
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
    regular "$rt/latest-install" && [ "$(cat "$rt/latest-install")" = "$tx" ] || exit 1
    prepared=$rt/prepare-$tx
    regular "$prepared"
    a=$(sed -n 's/^good=//p' "$rt/prepare-$tx")
    case "$a" in
        -|"$(file_digest "$boot/a.sha256")"|"$(file_digest "$boot/a40.sha256")"|"$(file_digest "$boot/a42.sha256")"|"$(file_digest "$boot/a43.sha256")") ;;
        *) exit 1 ;;
    esac
    record | cmp - "$rt/prepare-$tx"
}
# Same-API bootstrap repair through the manager. Keep the existing install
# identity and pointers only if both the original payload and recovery match.
if [ "$1" = prepare ] && [ "$lab" = 1 ] && regular "$rt/state"; then
    state=$rt/state
    read_state || exit 1
    case "$phase" in confirmed|stable|rollback) ;; *) exit 1 ;; esac
    available "$active" && regular "$active/split-only-test" && regular "$active/install-id" || exit 1
    absent "$mod/install-id" && regular "$active/module.prop" && cmp "$mod/module.prop" "$active/module.prop" || exit 1
    check_install "$active"
    (cd "$mod" && sha256sum -c bootstrap/runtime.sha256 >/dev/null)
    verify_key "$good" || exit 1
    previous=$(field previous)
    if [ "$previous" != - ]; then verify_key "$previous" || exit 1; fi
    printf %s "$tx" > "$mod/install-id"
    rm "$mod/payload/runtime.zip"
    sync
    exit 0
fi
if [ "$1" = prepare ]; then
    absent "$rt/state" && absent "$mod/install-id" && { [ "$lab" = 1 ] || absent "$active"; } || exit 1
    (cd "$mod" && sha256sum -c bootstrap/runtime.sha256 >/dev/null)
    mkdir "$tmp/b"
    if absent "$old"; then
        a=-
    else
        available "$old" && [ ! -L "$old" ] && [ ! -L "$old/bin" ] || exit 1
        for mark in bin/mihomo .app-managed rust-only-test split-only-test; do absent "$old/$mark" || exit 1; done
        regular "$old/module.prop"
        prop=$old/module.prop
        # KernelSU mirrors the pending descriptor into the active directory.
        # On a replacement only use a previously authenticated recovery copy.
        if [ "$lab" = 1 ] && cmp -s "$prop" "$mod/module.prop"; then
            regular "$rt/latest-install"
            prior=$(cat "$rt/latest-install")
            digest "$prior"
            regular "$rt/prepare-$prior"
            saved=$(sed -n 's/^good=//p' "$rt/prepare-$prior")
            digest "$saved"
            verify_key "$saved" || exit 1
            prop=$rt/versions/$saved/module.prop
        fi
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
    unzip -q "$mod/payload/runtime.zip" -d "$tmp/b"
    publish b "$b"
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
    tx=$(file_digest /proc/sys/kernel/random/uuid)
    digest "$tx"
    record > "$tmp/prepared"
    mv "$tmp/prepared" "$rt/prepare-$tx"
    # A cancelled manager update can leave a preparation behind. Only the
    # latest complete record is eligible, even if an old directory reappears.
    printf %s "$tx" > "$tmp/latest"
    mv "$tmp/latest" "$rt/latest-install"
    printf %s "$tx" > "$mod/install-id"
    rm "$mod/payload/runtime.zip"
    if [ "$lab" = 1 ]; then sync; fi
else
    check_install "$mod"
    state=$rt/state
    if ! absent "$state"; then regular "$state" && read_state || exit 1; exit 0; fi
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
