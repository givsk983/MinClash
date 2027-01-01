#!/system/bin/sh
set -eu
boot=${0%/*}
data=/data/adb/minclash
state=$data/runtime/state
repair() {
    case "$1" in
        status|status-notification) echo state=stopped; echo update_phase=repair; exit 0 ;;
        *) echo 'MinClash runtime unavailable' >&2; exit 1 ;;
    esac
}
case "$1" in
    start-go|start-rust|run|bypass|bypass-*|stack|stack-*) exit 1 ;;
    stop|hotspot-off|protection-off|status|status-notification) ;;
    *) [ ! -e "$boot/disable" ] && [ ! -e "$boot/remove" ] || exit 1 ;;
esac
if [ "$1" = protection-early ]; then
    [ -e "$data/protection.json" ] || [ -L "$data/protection.json" ] ||
        [ -e "$data/protection-owned" ] || [ -L "$data/protection-owned" ] || exit 0
    exec "$boot/bootstrap/protection" "$data" hold
fi
[ ! -L "$data/runtime" ] && [ ! -L "$data/runtime/versions" ] &&
    [ -f "$state" ] && [ ! -L "$state" ] || repair "$1"
[ -f "$boot/bootstrap/state.sh" ] && [ ! -L "$boot/bootstrap/state.sh" ] || repair "$1"
. "$boot/bootstrap/state.sh"
locked=0
if [ -f "$boot/split-only-test" ] && [ -f "$data/.split-lab" ]; then
    case "$1" in
        status|status-notification|start|stop|boot|protection-watch|runtime-dir) ;;
        # Notification markers live in the data directory only and arrive every
        # few seconds. Holding the update lock made a concurrent start fail (M17).
        notification-heartbeat|notification-on|notification-off) ;;
        *)
            exec 4<"$data/runtime/update.lock"
            # Watchdog checks and session starts hold the update lock for a
            # moment. Wait briefly, then report busy instead of failing
            # without a message (M23).
            tries=25
            until flock -s -n 0 <&4; do
                tries=$((tries-1))
                if [ "$tries" -le 0 ]; then echo MINCLASH_BUSY >&2; exit 1; fi
                sleep 0.1
            done
            locked=1 ;;
    esac
fi
read_state || repair "$1"
case "$1" in
    status|status-notification)
        for key in selected previous candidate failed; do
            value=$(field "$key")
            if [ "$value" != - ]; then echo "${key}_id=$value"; fi
        done ;;
esac
if [ -f "$boot/split-only-test" ] && [ -f "$data/.split-lab" ]; then
    case "$1" in
        start|boot)
            cd "$data"
            exec /system/bin/sh "$boot/bootstrap/deploy.sh" "$1" ;;
        stop)
            : > "$data/runtime/stop-request" ;;
        # This bootstrap still starts while a manager has a package staged (M16),
        # including image-mode managers that hide the staged copy (M20).
        status|status-notification) echo split_lab=1; echo staged_start=1; echo staged_image_start=1 ;;
    esac
fi
case "$phase" in
    repair)
        case "$1" in
            status|status-notification) echo state=stopped; echo update_phase=repair
                echo "transaction_id=$(field transaction)"; exit 0 ;;
            stop|hotspot-off|protection-off) ;;
            *) repair "$1" ;;
        esac ;;
    stable|prepared|confirmed|rollback) ;;
    switching|verifying)
        case "$1" in
            status|status-notification|stop) ;;
            protection-watch) exec /system/bin/sh "$boot/control.sh" protection-early ;;
            # An update is switching or verifying the runtime.
            *) echo MINCLASH_BUSY >&2; exit 1 ;;
        esac ;;
    *) repair "$1" ;;
esac
resolve() {
    digest "$1" || return 1
    dir=$data/runtime/versions/$1
    [ -d "$dir" ] && [ ! -L "$dir" ] && [ ! -L "$dir/.owned" ] &&
        [ "$(cat "$dir/.owned")" = "$1" ] || return 1
    printf '%s\n' "$dir"
}
if [ "$phase" = prepared ] && [ "$selected" = - ]; then
    case "$1" in
        status|status-notification)
            dir=$(resolve "$candidate") || repair "$1"
            /system/bin/sh "$dir/control.sh" "$1" || repair "$1"
            echo rust_standalone=1
            echo update_phase=prepared
            echo "transaction_id=$(field transaction)"
            sed -n 's/^revision=/candidate_revision=/p' "$dir/module.prop"
            exit ;;
        runtime-dir)
            [ -f "$boot/split-only-test" ] && [ -f "$data/.split-lab" ] || exit 1
            resolve "$candidate"
            exit ;;
        import|validate|boot-on|boot-off|protection-get|protection-policy)
            dir=$(resolve "$candidate") || exit 1
            regular_control="$dir/control.sh"
            [ -f "$regular_control" ] && [ ! -L "$regular_control" ] || exit 1
            if [ "$locked" = 1 ]; then /system/bin/sh "$dir/control.sh" "$@" 4>&-; exit; fi
            exec /system/bin/sh "$dir/control.sh" "$@" ;;
        *) exit 1 ;;
    esac
fi
runtime=$(resolve "$selected") || repair "$1"
[ -f "$runtime/control.sh" ] && [ ! -L "$runtime/control.sh" ] || repair "$1"
case "$1" in
    runtime-dir) printf '%s\n' "$runtime"; exit ;;
    status|status-notification)
        report=$(/system/bin/sh "$runtime/control.sh" "$1") || repair "$1"
        printf '%s\n' "$report" "update_phase=$phase" "transaction_id=$(field transaction)" "last_error=$(field result)"
        echo rust_standalone=1
        revision=$(sed -n 's/^revision=//p' "$runtime/module.prop") || exit 0
        echo "runtime_revision=$revision"
        if printf '%s\n' "$report" | grep -qx core_running=1; then
            read -r pid rest < "$data/core.pid" || exit 0
            case "$pid" in ''|*[!0-9]*) exit 0 ;; esac
            if [ "$(readlink "/proc/$pid/exe")" = "$runtime/bin/meow" ]; then echo "running_revision=$revision"; fi
        fi
        for name in previous candidate; do
            dir=$(resolve "$(field "$name")") || continue
            sed -n "s/^revision=/${name}_revision=/p" "$dir/module.prop"
        done
        exit ;;
esac
# A policy change can restart the supervisor. Only this parent owns the
# shared lock, so the new daemon cannot block future upgrades indefinitely.
if [ "$locked" = 1 ]; then
    /system/bin/sh "$runtime/control.sh" "$@" 4>&-
    exit
fi
exec /system/bin/sh "$runtime/control.sh" "$@"
