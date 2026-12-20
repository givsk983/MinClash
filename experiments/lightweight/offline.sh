# Preparation under update.lock never changes a live session.
# The host has authenticated the incoming ZIP and manifest in the fixture envelope.
state=$rt/state
can_prepare() {
    absent "$pending" && { [ "$lab" = 1 ] || { absent "$data/core.pid" && absent "$data/daemon.pid"; }; }
}
regular "$state" && read_state || exit 1
can_prepare || exit 1
regular "$mod/install-id"
installation=$(cat "$mod/install-id")
digest "$installation"
tx=$(field transaction)
previous=$(field previous)
failed=$(field failed)
result=$(field result)
incoming=$base/incoming
if [ "$lab" = 1 ]; then
    [ "$1" != recover ] || exit 1
    incoming=$rt/inbox/${request:--}
fi

# The caller supplies the two trusted digests separately from the inbox.
check_incoming() {
    digest "$1" && digest "$2" && [ ! -L "$incoming" ] &&
        regular "$incoming/runtime.zip" && regular "$incoming/c.sha256" &&
        [ "$(file_digest "$incoming/runtime.zip")" = "$1" ] &&
        [ "$(file_digest "$incoming/c.sha256")" = "$2" ]
}

save_state() {
    printf 'format=1\nphase=%s\nselected=%s\ngood=%s\nprevious=%s\ncandidate=%s\nfailed=%s\ntransaction=%s\nboot=-\nsession=-\ngeneration=-\nintent=stop\nresult=%s\n' \
        "$phase" "$good" "$good" "$previous" "$candidate" "$failed" "$tx" "$result" > "$tmp/state"
    (state=$tmp/state; read_state)
    task_progress committing
    available "$mod" && can_prepare &&
        [ "$(cat "$mod/install-id")" = "$installation" ] || exit 1
    printf '%s\n' "$snapshot" | cmp - "$state"
    if [ "$lab" = 1 ]; then sync; fi
    mv "$tmp/state" "$state"
    if [ "$lab" = 1 ]; then sync; fi
    task_progress committed
}
case "$1" in
    update|retry|rollback)
        digest "$2"
        if [ "$tx" = "$2" ]; then
            # Reconnecting clients can query the outcome without reapplying.
            printf '%s\n' "$snapshot"
            exit 0
        fi
        [ "$3" = "$tx" ] && [ "$candidate" = - ] || exit 1
        case "$phase" in
            stable|confirmed|rollback) verify_key "$good" ;;
            repair)
                [ "$lab" = 1 ] && [ "$1" = retry ] && [ "$good" = - ] &&
                    [ "$failed" = "$4" ] && absent "$data/core.pid" && absent "$data/daemon.pid" || exit 1 ;;
            *) exit 1 ;;
        esac
        if [ "$1" = rollback ]; then
            digest "$previous" && [ "$previous" != "$good" ] || exit 1
            verify_key "$previous"
            candidate=$previous
        else
            check_incoming "$4" "$5" || exit 1
            candidate=$4
            [ "$candidate" != "$good" ] || exit 1
            [ "$candidate" != "$failed" ] || [ "$1" = retry ] || exit 1
            cp "$incoming/runtime.zip" "$tmp/runtime.zip"
            cp "$incoming/c.sha256" "$tmp/c.sha256"
            [ "$(file_digest "$tmp/runtime.zip")" = "$candidate" ]
            [ "$(file_digest "$tmp/c.sha256")" = "$5" ]
            task_progress unpacking
            mkdir "$tmp/c"
            unzip -q "$tmp/runtime.zip" -d "$tmp/c"
            manifest_dir=$tmp
            publish c "$candidate"
            mv "$tmp/c.sha256" "$rt/$candidate.sha256"
        fi
        phase=prepared
        result=none
        tx=$2 ;;
    cancel)
        digest "$2" && [ "$tx" = "$2" ] && [ "$phase" = prepared ] || exit 1
        verify_key "$good"
        phase=stable
        candidate=-
        result=none ;;
    recover)
        if [ -n "${request:-}" ]; then [ "$request" = "$tx" ] || exit 1; fi
        case "$phase" in
            switching|verifying) ;;
            *) printf '%s\n' "$snapshot"; exit 0 ;;
        esac
        # No live session is eligible for takeover in this file-only harness.
        if verify_key "$good"; then
            phase=rollback
        else
            phase=repair
            good=-
        fi
        failed=$candidate
        candidate=-
        if [ "$result" != invalid ]; then result=interrupted; fi ;;
    *) exit 1 ;;
esac
save_state
cat "$state"
