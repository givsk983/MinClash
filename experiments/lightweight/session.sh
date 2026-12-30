# Sourced by deploy.sh under update.lock in the opt-in Android lab.
state=$rt/state
regular "$state" && read_state || exit 1
op=$1
tx=$(field transaction)
last=$(field previous)
failed=$(field failed)
intent=$(field intent)
generation=$(field generation)
session=$(field session)
boot_id=$(file_digest /proc/sys/kernel/random/boot_id)
digest "$boot_id"
case "$op" in
    apply|restore) digest "$2" && [ "$tx" = "$2" ] || exit 1 ;;
esac
enabled() { available "$mod" && absent "$pending" && absent "$rt/stop-request"; }
generation_now() (
    for name in config.yaml protection.json boot-off hotspot-on mode; do
        if absent "$data/$name"; then echo "$name=-"
        else regular "$data/$name" && sha256sum "$data/$name" || exit 1
        fi
    done > "$tmp/config" || exit 1
    file_digest "$tmp/config"
)
commit() {
    printf '%s\n' "$snapshot" | cmp - "$state"
    printf 'format=1\nphase=%s\nselected=%s\ngood=%s\nprevious=%s\ncandidate=%s\nfailed=%s\ntransaction=%s\nboot=%s\nsession=%s\ngeneration=%s\nintent=%s\nresult=%s\n' \
        "$1" "$2" "$good" "$last" "$candidate" "$failed" "$tx" "$boot_id" "$session" "$generation" "$intent" "$3" > "$tmp/state"
    (state=$tmp/state; read_state)
    sync
    mv "$tmp/state" "$state"
    sync
    read_state
}
# Never let a supervisor inherit task or deployment locks.
call() {
    /system/bin/sh "$rt/versions/$1/control.sh" "$2" 7>&- 8>&- || return 1
    case "$2" in
        start|boot)
            if ! absent "$rt/stop-request"; then
                /system/bin/sh "$rt/versions/$1/control.sh" stop 7>&- 8>&- || return 1
                return 1
            fi
            if [ "$2" = start ] || { absent "$data/boot-off" && [ -s "$data/config.yaml" ]; }; then
                cat /proc/sys/kernel/random/boot_id > "$rt/supervised-boot"
            fi ;;
    esac
}
validate_profile() {
    size=$(wc -c < "$data/config.yaml") || return 1
    [ "$size" -gt 0 ] && [ "$size" -le 2097152 ] || return 1
    { printf '%s\n' "$size"; cat "$data/config.yaml"; } | call "$1" validate >/dev/null
}
helper() {
    CLASSPATH="$boot/session.dex" timeout 15 /system/bin/app_process /system/bin io.minclash.app.SessionCheck "$@" 7>&- 8>&-
}
progress() { if [ -n "${request:-}" ]; then task_progress "$1"; fi; }
guard() { /system/bin/sh "$mod/control.sh" protection-early 7>&- 8>&-; }
has() { printf '%s\n' "$report" | grep -qx "$1"; }
health() {
    report=$(call "$1" status) || return 1
    has state=running && has core_running=1 && has tun4=1 && has controller_ready=1 || return 1
    if has tun6_required=1 || has protection_degraded=1; then return 1; fi
    if [ -f "$data/protection-owned" ]; then has protection_armed=1 || return 1; fi
    if [ -f "$data/protection.json" ]; then
        call "$1" protection-get | helper policy || return 1
    fi
    if [ -f "$data/hotspot-on" ]; then
        has hotspot_enabled=1 && { has hotspot_state=active || has hotspot_state=active_ipv4 || has hotspot_state=waiting || has hotspot_state=waiting_network; } || return 1
    fi
    read -r pid rest < "$data/core.pid" || return 1
    case "$pid" in ''|*[!0-9]*) return 1 ;; esac
    [ "$(readlink "/proc/$pid/exe")" = "$rt/versions/$1/bin/meow" ] || return 1
    response=$(printf 'GET /version HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n' |
        timeout 3 "$rt/versions/$1/bin/socket-request" "$data/control.sock") || return 1
    case "$response" in 'HTTP/1.0 200 '*|'HTTP/1.1 200 '*) return 0 ;; *) return 1 ;; esac
}
stop_checked() {
    call "$1" stop || return 1
    report=$(call "$1" status) && has state=stopped || return 1
    # sysfs can belong to the parent network namespace. Query the current one.
    links=$(ip -o link show) || return 1
    [ -n "$links" ] && ! printf '%s\n' "$links" | grep -Eq '^[0-9]+: minclash0[:@]'
}
broken() {
    failed=$candidate
    candidate=-
    intent=stop
    commit repair "$good" invalid
    exit 1
}
restore() {
    progress restoring
    guard || broken
    if ! enabled; then intent=stop; fi
    if digest "$good" && verify_key "$good"; then
        if [ "$intent" != start ] || ! health "$good"; then
            stop_checked "$good" || broken
            if [ "$intent" = start ] && enabled; then
                call "$good" start || broken
                attempts=0
                until health "$good" || has state=waiting_network; do
                    if ! enabled || [ "$attempts" -ge 60 ]; then
                        stop_checked "$good" || :
                        broken
                    fi
                    attempts=$((attempts+1))
                    sleep 0.25
                done
            fi
        fi
    else
        if verify_key "$candidate"; then stop_checked "$candidate" || broken; fi
        broken
    fi
    if [ "$intent" = start ] && ! has state=waiting_network && [ "$generation" = "$(generation_now)" ]; then
        helper verify "$tx" || broken
    fi
    failed=$candidate
    candidate=-
    commit rollback "$good" "$1"
    rm -f "$rt/choices-$tx"
    exit 0
}
confirm() {
    enabled && [ "$generation" = "$(generation_now)" ] || restore interrupted
    checked_session=$(printf '%s\n' "$report" | sed -n 's/^core_session=//p')
    [ -n "$checked_session" ] || restore invalid
    helper verify "$tx" || restore invalid
    current_report=$(call "$candidate" status) || restore interrupted
    [ "$checked_session" = "$(printf '%s\n' "$current_report" | sed -n 's/^core_session=//p')" ] || restore interrupted
    enabled && [ "$generation" = "$(generation_now)" ] || restore interrupted
    last=$good
    good=$candidate
    candidate=-
    failed=-
    commit confirmed "$good" ok
    rm -f "$rt/choices-$tx"
    exit 0
}
check_trial() {
    trial_result=$(field result)
    ticks=0
    while :; do
        enabled && [ "$generation" = "$(generation_now)" ] || restore interrupted
        if health "$candidate"; then confirm; fi
        if has state=waiting_network; then
            if [ "$trial_result" != offline ]; then commit verifying "$candidate" offline; fi
            exit 0
        fi
        # On resume only a supervisor leaving waiting_network can still be starting.
        if [ "$1" = resume ]; then
            [ "$trial_result" = offline ] && has state=starting || restore interrupted
        fi
        ticks=$((ticks+1))
        [ "$ticks" -lt 60 ] || break
        sleep 0.25
    done
    if [ "$1" = resume ]; then restore interrupted; fi
    restore invalid
}
case "$op" in
    boot|start) rm -f "$rt/stop-request" "$rt/supervised-boot" ;;
    watch)
        case "$phase" in
            stable|confirmed|rollback|prepared)
                # Only restore the selected runtime. Never apply a staged update here.
                enabled && regular "$rt/supervised-boot" &&
                    cmp "$rt/supervised-boot" /proc/sys/kernel/random/boot_id &&
                    regular "$data/config.yaml" && [ "$selected" = "$good" ] || exit 1
                verify_key "$good" || exit 1
                report=$(call "$good" status) || exit 1
                if ! has state=orphaned && ! has state=stopped; then exit 0; fi
                enabled && guard && stop_checked "$good" && enabled || exit 1
                call "$good" start || exit 1
                exit 0 ;;
        esac ;;
esac
case "$phase" in
    switching|verifying)
        if [ "$(field boot)" != "$boot_id" ]; then
            intent=stop
            if absent "$data/boot-off" && [ -s "$data/config.yaml" ]; then intent=start; fi
        elif [ "$phase" = verifying ] && [ "$op" != restore ] && verify_key "$candidate"; then
            check_trial resume
        fi
        restore interrupted ;;
    repair)
        [ "$op" = restore ] && verify_key "$good" || exit 1
        guard
        stop_checked "$good"
        intent=stop
        commit stable "$good" ok
        exit 0 ;;
    prepared) ;;
    *)
        case "$op" in
            boot|start) verify_key "$good"; call "$good" "$op" ;;
            watch) ;;
            *) exit 1 ;;
        esac
        exit 0 ;;
esac
case "$op" in
    watch) exit 0 ;;
    restore) exit 1 ;;
    boot)
        if ! absent "$data/boot-off" || [ ! -s "$data/config.yaml" ]; then
            if digest "$good"; then verify_key "$good"; call "$good" boot; fi
            exit 0
        fi ;;
    apply) digest "$good" && verify_key "$good" && health "$good" || exit 1 ;;
esac
enabled && regular "$data/config.yaml" || exit 1
if [ "$op" = apply ] && { ! absent "$data/hotspot-on" || ! absent "$data/share/on"; }; then
    exit 1
fi
generation=$(generation_now)
digest "$generation"
intent=start
if digest "$good"; then
    verify_key "$good" || broken
    validate_profile "$good" || exit 1
    before=$(call "$good" status)
    session=$(printf '%s\n' "$before" | grep '^core_session=' | sha256sum | cut -d ' ' -f1)
fi
if [ "$op" = apply ]; then
    helper capture > "$tmp/choices"
    mv "$tmp/choices" "$rt/choices-$tx"
fi
verify_key "$candidate" && validate_profile "$candidate" || restore invalid
guard
enabled && [ "$generation" = "$(generation_now)" ] || exit 1
if digest "$good"; then
    [ "$session" = "$(call "$good" status | grep '^core_session=' | sha256sum | cut -d ' ' -f1)" ] || exit 1
fi
progress switching
commit switching "$good" none
if digest "$good"; then stop_checked "$good" || restore invalid; fi
enabled && [ "$generation" = "$(generation_now)" ] || restore interrupted
call "$candidate" start || restore invalid
commit verifying "$candidate" none
progress verifying
check_trial start
