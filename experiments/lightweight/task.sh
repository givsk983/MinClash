#!/system/bin/sh
# Independent worker. Session commands require the separate Android lab opt-in.
# submit|resume TX update|retry PREVIOUS ZIP_SHA MANIFEST_SHA
# submit|resume TX rollback PREVIOUS   /   submit|resume TX recover
# query TX
set -eu
umask 077
. "${0%/*}/paths.sh"
boot=$active/bootstrap
for dir in "$data" "$rt" "$active" "$boot"; do
    [ -d "$dir" ] && [ ! -L "$dir" ] || exit 1
done
[ -f "$active/split-only-test" ] && [ "$(id -u)" = 0 ] || exit 1
. "$boot/state.sh"
operation=$1
request=$2
digest "$request"
shift 2
jobs=$rt/tasks
job=$jobs/$request
[ ! -L "$jobs" ] && [ ! -L "$job" ] || exit 1
if [ "$operation" != query ]; then mkdir -p "$job"; fi
[ -d "$job" ] && [ ! -L "$job/lock" ] && [ ! -L "$job/progress" ] || exit 1

# A lock held by this worker is authoritative. A stale PID alone never means live.
read_progress() {
    IFS=' ' read -r stored step worker attempt reason extra < "$job/progress" || return 1
    digest "$stored" && digest "$attempt" && [ -z "$extra" ] || return 1
    case "$reason" in none|invalid_state|disabled|busy|validation|commit) ;; *) return 1 ;; esac
    case "$worker" in ''|*[!0-9]*) return 1 ;; esac
    case "$step" in starting|checking|unpacking|committing|committed|switching|verifying|restoring|done|failed) ;; *) return 1 ;; esac
}
query() (
    [ -f "$job/lock" ] && [ -f "$job/progress" ] || exit 1
    exec 6<"$job/lock"
    # Acquire before reading if possible, to observe a terminal write before unlock.
    live=1
    if flock -s -n 0 <&6; then live=0; fi
    read_progress || exit 1
    if [ -n "${fingerprint:-}" ]; then [ "$stored" = "$fingerprint" ] || exit 1; fi
    case "$step" in
        done|failed) status=$step ;;
        *) if [ "$live" = 1 ]; then status=running; else status=interrupted; fi ;;
    esac
    printf 'transaction_id=%s\ntask_status=%s\ntask_step=%s\nworker_pid=%s\n' "$request" "$status" "$step" "$worker"
    echo "attempt_id=$attempt"
    echo "task_error=$reason"
    state=$rt/state
    related=$request
    if [ -f "$job/parent" ] && [ ! -L "$job/parent" ]; then
        related=$(cat "$job/parent")
        digest "$related" || exit 1
    fi
    if [ -f "$state" ] && [ ! -L "$state" ] && read_state && [ "$(field transaction)" = "$related" ]; then
        printf 'update_phase=%s\nlast_error=%s\n' "$phase" "$(field result)"
    fi
    exit 0
)
if [ "$operation" = query ]; then query; exit; fi
# Explicit reconciliation only. If a worker has not published its first receipt,
# seal the ID under its lock. A delayed worker must never take this ID back.
if [ "$operation" = reconcile ]; then
    [ "$lab" = 1 ] && [ "$#" = 0 ] || exit 1
    if [ ! -f "$job/progress" ]; then
        exec 7>"$job/lock"
        flock -n 0 <&7 || exit 1
        if [ ! -f "$job/progress" ]; then
            : > "$job/sealed"
            printf '%s failed %s %s invalid_state\n' "$request" "$$" "$request" > "$job/progress.new"
            mv "$job/progress.new" "$job/progress"
        fi
        exec 7>&-
    fi
    query
    exit
fi
can_recover() (
    # A preparation may already have finished under this very transaction ID.
    # Only its in-flight trial can supersede the old receipt.
    [ "$1" = recover ] && [ "$step" = done ] || exit 1
    state=$rt/state
    [ -f "$state" ] && [ ! -L "$state" ] && read_state || exit 1
    [ "$(field transaction)" = "$request" ] || exit 1
    case "$phase" in switching|verifying) exit 0 ;; *) exit 1 ;; esac
)
case "$1" in
    update|retry) [ "$#" = 4 ] && digest "$3" && digest "$4" || exit 1 ;;
    apply|restore|cancel) [ "$lab" = 1 ] && [ "$#" = 2 ] || exit 1 ;;
    rollback) [ "$#" = 2 ] || exit 1 ;;
    recover) [ "$#" = 1 ] || exit 1 ;;
    *) exit 1 ;;
esac
if [ "$1" != recover ]; then
    [ "$2" = - ] || digest "$2"
    [ "$2" != "$request" ] || exit 1
fi
install_id=$(cat "$active/install-id")
digest "$install_id"
fingerprint=$(printf '%s\n' "$install_id" "$request" "$@" | sha256sum | cut -d ' ' -f1)
digest "$fingerprint"
case "$operation" in
    submit|resume)
        prior=-
        if [ -f "$job/progress" ]; then
            read_progress
            prior=$attempt
            if [ "$stored" = "$fingerprint" ]; then
                if [ "$operation" = submit ] || [ "$step" = done ]; then query; exit; fi
                if query | grep -qx task_status=running; then query; exit; fi
            else
                [ "$operation" = submit ] && can_recover "$1" || exit 1
            fi
        else
            [ "$operation" = submit ] || exit 1
        fi
        # The initiating su session owns no task or update lock. No inherited streams.
        /system/bin/nohup /system/bin/setsid /system/bin/sh "$boot/task.sh" "run-$operation" \
            "$request" "$@" </dev/null >/dev/null 2>&1 &
        tries=0
        while [ "$tries" -lt 100 ]; do
            if [ -f "$job/progress" ] && read_progress && [ "$attempt" != "$prior" ]; then query; exit; fi
            tries=$((tries+1))
            sleep 0.05
        done
        query
        exit ;;
    run-submit|run-resume) ;;
    *) exit 1 ;;
esac

exec 7>"$job/lock"
flock -n 0 <&7
[ ! -e "$job/sealed" ] || exit 1
if [ -f "$job/progress" ]; then
    read_progress
    if [ "$operation" = run-resume ]; then
        [ "$stored" = "$fingerprint" ] && [ "$step" != done ] || exit 1
    else
        [ "$stored" != "$fingerprint" ] && can_recover "$1" || exit 1
    fi
    [ ! -L "$job/work" ] || exit 1
    if [ -d "$job/work" ]; then rm -rf -- "$job/work"; fi
else
    [ "$operation" = run-submit ] || exit 1
fi
attempt=$(sha256sum /proc/sys/kernel/random/uuid | cut -d ' ' -f1)
digest "$attempt"
write_progress() {
    printf '%s %s %s %s %s\n' "$fingerprint" "$1" "$$" "$attempt" "${2:-none}" > "$job/progress.new"
    mv "$job/progress.new" "$job/progress"
}
task_progress() {
    case "$1" in
        starting) task_error=invalid_state ;;
        checking|unpacking) task_error=validation ;;
        committing|committed|switching|verifying|restoring) task_error=commit ;;
    esac
    write_progress "$1"
    # Only the temporary fixture can request a bounded checkpoint for fault tests.
    [ "$lab" = 0 ] || return 0
    gate=$base/pause-$1
    ticks=0
    while [ -f "$gate" ]; do
        if [ -f "$base/interrupt-$1" ]; then
            trap - EXIT
            exit 77
        fi
        ticks=$((ticks+1))
        [ "$ticks" -lt 600 ] || exit 1
        sleep 0.1
    done
}
finish_task() {
    rc=$?
    trap - EXIT
    if [ "$lab" = 1 ] && [ "$rc" = 0 ] && [ ! -L "$rt/inbox" ] &&
        [ ! -L "$rt/inbox/$request" ] && [ -d "$rt/inbox/$request" ]; then
        rm -f "$rt/inbox/$request/runtime.zip" "$rt/inbox/$request/c.sha256"
        rmdir "$rt/inbox/$request" || :
    fi
    if [ -n "${tmp:-}" ]; then rm -rf -- "$tmp"; fi
    if [ "$rc" = 0 ]; then write_progress done; else write_progress failed "$task_error"; fi
    exit "$rc"
}
tmp=
trap finish_task EXIT
case "$1" in
    apply|restore|cancel) digest "$2"; printf %s "$2" > "$job/parent" ;;
esac
task_progress starting
state=$rt/state
[ -f "$state" ] && [ ! -L "$state" ] || exit 1
read_state
if [ "$1" = recover ]; then
    [ "$(field transaction)" = "$request" ] || exit 1
else
    action=$1
    shift
    case "$action" in
        apply|restore|cancel) set -- "$action" "$@" ;;
        *) set -- "$action" "$request" "$@" ;;
    esac
fi
# Source the deployment entry so the task lock and update lock have one owner.
. "$boot/deploy.sh"
