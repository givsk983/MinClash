#!/system/bin/sh
export ASH_STANDALONE=1
export PATH=/system/bin:/system/xbin
IP=/system/bin/ip
MODDIR=${0%/*}
case "$0" in */*) MODDIR=${0%/*} ;; *) MODDIR=. ;; esac
. "$MODDIR/root-env.sh" || exit 1
if [ "$BB" != /system/bin/toybox ] && [ "${MINCLASH_BUSYBOX_SHELL:-}" != 1 ]; then
    export MINCLASH_BUSYBOX_SHELL=1
    exec "$BB" sh "$0" "$@"
fi
unset MINCLASH_BUSYBOX_SHELL
DATA=/data/adb/minclash
CORE=$MODDIR/bin/mihomo
SOCKET_REQUEST=$MODDIR/bin/socket-request
SUPERVISOR=$MODDIR/bin/live-profile
SOCKET=$DATA/control.sock
PROFILE=$DATA/config.yaml
LOG=$DATA/core.log
IFACE=minclash0
TABLE=20882
TETHER_DNS_RULE=8795
FORWARD_RULE=8799
FIRST_RULE=8800
LAST_RULE=8810
LIMIT=2097152
. "$MODDIR/hotspot.sh" || exit 1
. "$MODDIR/runtime.sh" || exit 1
. "$MODDIR/keepalive.sh" || exit 1
. "$MODDIR/protection.sh" || exit 1
. "$MODDIR/webrtc.sh" || exit 1
if [ -f "$MODDIR/rust-trial.sh" ]; then . "$MODDIR/rust-trial.sh" || exit 1; fi

fail() { printf '%s\n' "$*" >&2; exit 1; }
log() { printf '[%s] %s\n' "$(date '+%F %T')" "$*" >> "$LOG"; }

[ "$(id -u)" = 0 ] || fail 'Root access required.'
umask 077
mkdir -p "$DATA" || fail 'Cannot create MinClash data directory.'
chmod 700 "$DATA" || fail 'Cannot protect MinClash data directory.'
BOOT_ID=$(cat /proc/sys/kernel/random/boot_id) || fail 'Cannot identify this boot.'
unset CLASH_HOME_DIR CLASH_CONFIG_FILE CLASH_CONFIG_STRING CLASH_AGE_SECRET_KEY
unset CLASH_POST_UP CLASH_POST_DOWN SKIP_SAFE_PATH_CHECK SAFE_PATHS
unset CLASH_OVERRIDE_EXTERNAL_UI_DIR CLASH_OVERRIDE_EXTERNAL_CONTROLLER CLASH_OVERRIDE_EXTERNAL_CONTROLLER_TLS
unset CLASH_OVERRIDE_EXTERNAL_CONTROLLER_UNIX CLASH_OVERRIDE_EXTERNAL_CONTROLLER_PIPE
unset CLASH_OVERRIDE_EXTERNAL_CONTROLLER_ROUTING_MARK CLASH_OVERRIDE_SECRET
unset HTTP_PROXY HTTPS_PROXY ALL_PROXY NO_PROXY http_proxy https_proxy all_proxy no_proxy

enabled() { [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ]; }

write_state() {
    if native_core_layout; then
        "$SUPERVISOR" --supervisor state "$DATA" "$1" 5>&- 6>&- 8>&- 9>&-
        return
    fi
    local current=
    if [ -f "$DATA/state" ] && IFS= read -r current < "$DATA/state" && [ "$current" = "$1" ]; then return 0; fi
    printf '%s\n' "$1" > "$DATA/state.new" && mv -f "$DATA/state.new" "$DATA/state"
}

process_stamp() {
    # /proc stat fields after the final ')' start at field 3. Field 22 identifies PID reuse.
    local stat
    stat=$(cat "/proc/$1/stat" 2>/dev/null) || return 1
    set -- ${stat##*) }
    [ "$#" -ge 20 ] && [ "$1" != Z ] && printf '%s\n' "${20}"
}

save_pid() {
    local stamp
    stamp=$(process_stamp "$2") || return 1
    printf '%s %s %s%s\n' "$2" "$stamp" "$BOOT_ID" "${3:+ $3}" > "$DATA/$1.pid.new" &&
        mv -f "$DATA/$1.pid.new" "$DATA/$1.pid"
}

read_pid() {
    local pid stamp boot backend
    [ -f "$DATA/$1.pid" ] || return 1
    read -r pid stamp boot backend 2>/dev/null < "$DATA/$1.pid" || return 1
    case "$pid" in ''|*[!0-9]*) return 1 ;; esac
    case "$stamp" in ''|*[!0-9]*) return 1 ;; esac
    case "$backend" in ''|go|rust) ;; *) return 1 ;; esac
    [ "$boot" = "$BOOT_ID" ] || return 1
    [ "$(process_stamp "$pid")" = "$stamp" ] || return 1
    case "${2:-}" in
        session) printf '%s:%s:%s\n' "$boot" "$pid" "$stamp" ;;
        backend) printf '%s\n' "${backend:-go}" ;;
        *) printf '%s\n' "$pid" ;;
    esac
    # BusyBox ash can retain a stale failure status on the first standalone printf.
    return 0
}

owned_priorities() {
    awk -v first="$FIRST_RULE" -v last="$LAST_RULE" -F: '$1+0 >= first && $1+0 <= last { print $1+0 }'
}

forwarding_rule() {
    policy_rule "$1" rule "$2" pref "$FORWARD_RULE" not iif lo goto "$LAST_RULE"
}

tether_dns_rule() {
    # Android's dns_tether daemon must return real answers for native tethering.
    # Sharing mode captures client DNS in PREROUTING before it reaches this daemon.
    policy_rule "$1" rule "$2" pref "$TETHER_DNS_RULE" iif lo uidrange 1052-1052 goto "$LAST_RULE"
}

prepare_tether_dns() {
    mark_owned tether-dns-owned &&
        tether_dns_rule -4 add && tether_dns_rule -6 add
}

clean_tether_dns() {
    local family rules tries
    [ -f "$DATA/tether-dns-owned" ] || return 0
    if [ "$(cat "$DATA/tether-dns-owned")" = "$BOOT_ID" ]; then
        local routing_reply
        routing_native clear dns || return 1
        if [ "$routing_reply" = applied ]; then rm -f "$DATA/tether-dns-owned"; return $?; fi
        for family in -4 -6; do
            tries=0
            while [ "$tries" -lt 8 ] && tether_dns_rule "$family" del 2>/dev/null; do
                tries=$((tries + 1))
            done
            rules=$("$IP" "$family" rule show) || return 1
            if printf '%s\n' "$rules" | grep -Eq "^$TETHER_DNS_RULE:[[:space:]]+from all iif lo uidrange 1052-1052 goto $LAST_RULE([[:space:]]|$)"; then
                return 1
            fi
        done
    fi
    rm -f "$DATA/tether-dns-owned"
}

prepare_forwarding() {
    # Android should route tethering in both directions. Keep interception for local sockets.
    mark_owned forwarding-owned &&
        forwarding_rule -4 add && forwarding_rule -6 add
}

clean_forwarding() {
    local family rules tries
    [ -f "$DATA/forwarding-owned" ] || return 0
    if [ "$(cat "$DATA/forwarding-owned")" = "$BOOT_ID" ]; then
        local routing_reply
        routing_native clear forward || return 1
        if [ "$routing_reply" = applied ]; then rm -f "$DATA/forwarding-owned"; return $?; fi
        for family in -4 -6; do
            tries=0
            while [ "$tries" -lt 8 ] && forwarding_rule "$family" del 2>/dev/null; do
                tries=$((tries + 1))
            done
            rules=$("$IP" "$family" rule show) || return 1
            if printf '%s\n' "$rules" | grep -Eq "^$FORWARD_RULE:[[:space:]]+not from all iif lo goto $LAST_RULE([[:space:]]|$)"; then
                return 1
            fi
        done
    fi
    rm -f "$DATA/forwarding-owned"
}

undo_tun_rules() {
    local version boot family op batch_reply
    policy_batch undo "$DATA" "$BOOT_ID" || return 1
    [ "$batch_reply" != applied ] || return 0
    {
        read -r version boot || return 1
        [ "$version" = v1 ] && [ "$boot" = "$BOOT_ID" ] || return 1
        while read -r family op; do
            case "$family" in -4|-6) ;; *) return 1 ;; esac
            # A crash may precede the add. Use only exact inverse operations
            # and let the subsequent two-family check identify leftovers.
            case "$op" in
                capture) set -- pref "$((FIRST_RULE + 1))" iif lo lookup "$TABLE" ;;
                capture-game) set -- pref "$((FIRST_RULE + 2))" iif lo lookup "$TABLE" ;;
                bypass) set -- pref "$FIRST_RULE" fwmark 0x1000000/0x1000000 goto "$LAST_RULE" ;;
                end) set -- pref "$LAST_RULE" nop ;;
                1[0-9][0-9][0-9][0-9]) set -- pref "$((FIRST_RULE + 1))" iif lo uidrange "$op-$op" goto "$LAST_RULE" ;;
                *) return 1 ;;
            esac
            policy_rule "$family" rule del "$@" </dev/null 2>/dev/null || :
        done
    } < "$DATA/routes-intent"
}

clean_routes() {
    local family priority rules journal=0 routing_reply=unsupported
    with_hotspot_lock 20 clean_hotspot || return 1
    clean_tether_dns || return 1
    clean_forwarding || return 1
    [ -f "$DATA/routes-owned" ] || return 0
    if [ "$(cat "$DATA/routes-owned")" = "$BOOT_ID" ]; then
        if [ -f "$DATA/routes-intent" ]; then
            journal=1
            undo_tun_rules || return 1
            routing_native clear tun || return 1
        elif [ -f "$DATA/routes-journaled" ]; then
            # Never downgrade a damaged journal to legacy range deletion.
            return 1
        elif [ -f "$MODDIR/rust-standalone" ]; then
            routing_native clear legacy || return 1
            # Without native validation, only verify absence.
            journal=1
        fi
        for family in -4 -6; do
            [ "$routing_reply" != applied ] || break
            if [ "$journal" = 0 ]; then
                # Older sessions have only the original boot ownership marker.
                rules=$("$IP" "$family" rule show) || return 1
                for priority in $(printf '%s\n' "$rules" | owned_priorities); do
                    "$IP" "$family" rule del pref "$priority" 2>/dev/null || :
                done
            fi
            rules=$("$IP" "$family" rule show) || return 1
            [ -z "$(printf '%s\n' "$rules" | owned_priorities)" ] || return 1
        done
    fi
    rm -f "$DATA/routes-owned" && rm -f "$DATA/routes-intent" "$DATA/routes-intent.new" "$DATA/routes-journaled"
}

check_routes() {
    local family rules routing_reply
    routing_native free || { log 'TUN interface, table or policy priorities unavailable.'; return 1; }
    [ "$routing_reply" != applied ] || return 0
    if "$IP" link show dev "$IFACE" >/dev/null 2>&1; then
        log "Interface $IFACE is already in use."
        return 1
    fi
    for family in -4 -6; do
        rules=$("$IP" "$family" rule show) || return 1
        if printf '%s\n' "$rules" | grep -q "^$TETHER_DNS_RULE:"; then
            log "Tether DNS priority $TETHER_DNS_RULE is already in use."
            return 1
        fi
        if printf '%s\n' "$rules" | grep -q "^$FORWARD_RULE:"; then
            log "Forwarding rule priority $FORWARD_RULE is already in use."
            return 1
        fi
        if [ -n "$(printf '%s\n' "$rules" | owned_priorities)" ] ||
           printf '%s\n' "$rules" | grep -Eq "lookup $TABLE( |$)" ||
           [ -n "$("$IP" "$family" route show table "$TABLE" 2>/dev/null)" ]; then
            log "Routing table $TABLE or priorities $FIRST_RULE-$LAST_RULE are already in use."
            return 1
        fi
    done
}

stop_core() {
    local pid count=0 outcome
    if [ "$SOCKET" = "$DATA/control.sock" ] && [ -x "${SUPERVISOR:-}" ]; then
        outcome=$("$SUPERVISOR" --supervisor retire-core "$DATA" "$BOOT_ID" 5>&- 6>&- 8>&- 9>&-) || return 1
        case "$outcome" in
            forced) log 'Core did not respond to SIGTERM. Sent SIGKILL.'; return 0 ;;
            stopped|gone) return 0 ;;
            *) return 1 ;;
        esac
    fi
    rm -f "$DATA/controller-ready"
    pid=$(read_pid core) || { rm -f "$DATA/core.pid" "$SOCKET" "$DATA/protection-core"; return; }
    if [ -x "${SUPERVISOR:-}" ]; then
        outcome=$("$SUPERVISOR" --supervisor stop-core "$pid" "$DATA" "$BOOT_ID" 5>&- 8>&-) || outcome=failed
        case "$outcome" in
            forced) log 'Core did not respond to SIGTERM. Sent SIGKILL.' ;;
            stopped|gone|unsupported) ;;
            *) [ ! -e "/proc/$pid" ] || { [ -z "$(process_stamp "$pid")" ] || return 1; } ;;
        esac
        if [ "$outcome" != unsupported ]; then
            wait "$pid" 2>/dev/null || :
            [ -z "$(read_pid core)" ] || return 1
            rm -f "$DATA/core.pid" "$SOCKET" "$DATA/protection-core"
            return
        fi
        [ "$(read_pid core)" = "$pid" ] || return 1
    fi
    kill -TERM "$pid" 2>/dev/null || :
    while [ "$(read_pid core)" = "$pid" ] && [ "$count" -lt 80 ]; do
        sleep 0.1
        count=$((count + 1))
    done
    if [ "$(read_pid core)" = "$pid" ]; then
        log 'Mihomo did not respond to SIGTERM. Sending SIGKILL.'
        kill -KILL "$pid" 2>/dev/null || :
        count=0
        while [ "$(read_pid core)" = "$pid" ] && [ "$count" -lt 10 ]; do
            sleep 0.1
            count=$((count + 1))
        done
    fi
    wait "$pid" 2>/dev/null || :
    if [ "$(read_pid core)" = "$pid" ]; then
        sleep 1
        [ "$(read_pid core)" != "$pid" ] || return 1
    fi
    rm -f "$DATA/core.pid" "$SOCKET" "$DATA/protection-core"
}

api() {
    [ -S "$SOCKET" ] && read_pid core >/dev/null || fail 'Mihomo control is not ready. Start TUN and try again.'
    "$SOCKET_REQUEST" "$SOCKET"
}

controller_probe() {
    local response
    [ -S "$SOCKET" ] && [ -x "$SOCKET_REQUEST" ] && has_timeout || return 1
    response=$(printf 'GET /version HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n' |
        run_with_timeout 2 "$SOCKET_REQUEST" "$SOCKET" 8>&- 2>/dev/null) || return 1
    case "$response" in 'HTTP/1.0 200 '*|'HTTP/1.1 200 '*) return 0 ;; *) return 1 ;; esac
}

apply_mode() {
    local payload response
    case "$1" in rule|global|direct) ;; *) return 1 ;; esac
    has_timeout || return 1
    payload=$(printf '{"mode":"%s"}' "$1")
    response=$(printf 'PATCH /configs HTTP/1.0\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s' "${#payload}" "$payload" |
        run_with_timeout 2 "$SOCKET_REQUEST" "$SOCKET" 8>&- 9>&- 2>/dev/null) || return 1
    case "$response" in 'HTTP/1.0 204 '*|'HTTP/1.1 204 '*) return 0 ;; *) return 1 ;; esac
}

set_mode() {
    if native_core_layout; then
        local result
        result=$("$SUPERVISOR" --supervisor switch-mode "$DATA" "$BOOT_ID" "$1" 5>&- 6>&- 8>&- 9>&-) &&
            [ "$result" = applied ] || fail 'Could not switch or save the proxy mode. Check the controller.'
        return 0
    fi
    { [ "$(cat "$DATA/state" 2>/dev/null)" = running ] || [ -f "$DATA/controller-ready" ]; } &&
        read_pid core >/dev/null || fail 'Mihomo control is not ready. Start TUN and try again.'
    local mode_candidate
    mode_candidate=$(mktemp "$DATA/mode.XXXXXX") || fail 'Cannot save mode.'
    trap 'rm -f "$mode_candidate"' EXIT
    printf '%s\n' "$1" > "$mode_candidate" || fail 'Cannot save mode.'
    apply_mode "$1" || fail 'Mihomo could not switch modes. Try again.'
    mv -f "$mode_candidate" "$DATA/mode" || fail 'Cannot save mode.'
    trap - EXIT
}

tun_ready() {
    local routing_reply
    routing_native ready -4 || return 1
    [ "$routing_reply" != applied ] || return 0
    "$IP" link show dev "$IFACE" >/dev/null 2>&1 &&
        "$IP" -4 route show table "$TABLE" 2>/dev/null | grep -Eq " dev $IFACE( |$)" &&
        "$IP" -4 rule show | grep -Eq " lookup $TABLE( |$)"
}

tun6_ready() {
    local routing_reply
    routing_native ready -6 || return 1
    [ "$routing_reply" != applied ] || return 0
    "$IP" -6 route show table "$TABLE" 2>/dev/null | grep -Eq " dev $IFACE( |$)" &&
        "$IP" -6 rule show | grep -Eq " lookup $TABLE( |$)"
}

uplink_routes() {
    # Keep Android ip table aliases. Frame empty address families too.
    local family
    for family in -4 -6; do
        "$IP" "$family" route show table all 2>/dev/null || :
        printf '\000'
    done
    for family in -4 -6; do
        "$IP" "$family" rule show 2>/dev/null || :
        printf '\000'
    done
}

uplink_snapshot() {
    # A complete empty dump is a valid offline state. Never combine partial
    # native results with a later ip sample or bypass a custom ip frontend.
    if [ "$IP" = /system/bin/ip ]; then
        "$SUPERVISOR" --supervisor netlink "$IFACE" "$TABLE" 8>&- && return 0
    fi
    uplink_routes | "$SUPERVISOR" --supervisor uplink "$IFACE" "$TABLE" 8>&-
}

wait_boot_uplink() {
    log 'Waiting for a system uplink at boot.'
    if native_uplink_wait boot ''; then return 0
    elif [ "$?" = 2 ]; then return 1; fi
    while enabled; do
        arm_network_wait 1000
        if [ -n "$(uplink_snapshot)" ]; then
            cancel_network_wait
            return 0
        fi
        supervisor_sleep 1
    done
    return 1
}

trim_log() {
    local bytes
    if [ "${resident_active:-0}" = 1 ] && [ "${1:-}" != retry ]; then return 0; fi
    [ -f "$LOG" ] || return 0
    bytes=$(wc -c < "$LOG" 2>/dev/null) || return 0
    if [ "$bytes" -gt 524288 ]; then
        tail -c 131072 "$LOG" > "$DATA/previous.log.new" &&
            mv -f "$DATA/previous.log.new" "$DATA/previous.log" && : > "$LOG"
        rm -f "$DATA/previous.log.new"
    fi
}

publish_direct_network() {
    local dev addresses= identity= file="$DATA/rust-trial/direct-network"
    [ -d "$DATA/rust-trial" ] || return 0
    if [ "${2:-}" = snapshot ] && [ "${resident_active:-0}" = 1 ] && resident_request direct; then
        case "$resident_reply" in
            none) addresses=none ;;
            'addr '*) addresses=${resident_reply#addr }; identity="$1
${addresses//,/
}" ;;
            *) addresses= ;;
        esac
    fi
    if [ -z "${addresses:-}" ]; then
        # Never join observations across a split default or an ambiguous standby.
        dev=$(printf '%s\n' "$1" | awk '
            $1=="-4" {v4=$2; n4++}
            $1=="-6" {v6=$2; n6++}
            END {if(n4==1 && n6==1 && v4==v6) print v4}')
        if [ -n "$dev" ]; then
            addresses=$("$IP" -o addr show dev "$dev" scope global 2>/dev/null |
                awk '$3=="inet" || $3=="inet6" {print $4}' | sort)
            [ -z "$addresses" ] || identity="$1
$addresses"
        fi
    fi
    [ "$identity" != "$direct_identity" ] || return 0
    direct_seq=$((direct_seq + 1))
    if (umask 077; printf '%s' "${identity:+$$-$direct_seq}" > "$file.new") &&
        mv -f "$file.new" "$file"; then
        direct_identity=$identity
    else
        rm -f "$file"
    fi
    return 0
}

run_supervisor() {
    local route_journal=0
    local resident_active=${3:-0} resident_reply resident_lost tun_verified
    local direct_seq=0 direct_identity
    local uplink= delay=0 healthy_since= network_wait_pid= network_woke=0
    local child= shell_child=0 started age was_ready mode_restored failure last_failure mode
    local sample decision action
    local current_uplink route_failed policy_stamp policy_applied
    local last_uplink handoff_pending
    local game_ids game_compat game_stamp
    local backend=${2:-go} startup_fallback=0
    case "$backend" in
        rust-auto) backend=rust; startup_fallback=1 ;;
        go|rust) ;;
        *) return 1 ;;
    esac
    exec 8>"$DATA/daemon.lock"
    lock_fd 8 || exit 0
    if [ "$backend" = rust ]; then rust_trial_allowed || exit 1; fi
    trap 'cancel_network_wait; exec 6>&-; if stop_core && clean_routes; then write_state stopped; else write_state orphaned; fi; rm -f "$DATA/daemon.pid"' EXIT
    trap 'exit 0' TERM INT
    save_pid daemon "$$" "$backend" || fail 'Could not record supervisor PID.'

    # Recover an orphaned core after an abrupt supervisor exit.
    stop_core && clean_routes || fail 'Could not recover the previous core.'
    if [ "${1:-manual}" = boot ]; then
        write_state waiting_network
        wait_boot_uplink || return 0
    fi
    # The shell keeps daemon identity, locks, signal traps and Android hooks.
    # Only transitions can be replayed. A lost launch reply requires cleanup.
    local phase=init outcome=start instruction
    while :; do
        if resident_request complete "$outcome"; then
            instruction=$resident_reply
        elif [ "$phase:$outcome" = probe:healthy ]; then
            instruction="probe $delay"
        else
            instruction=$("$SUPERVISOR" --supervisor step "$phase" "$outcome" "$delay" 8>&-) ||
                fail 'Cannot recover the supervisor transition.'
        fi
        read -r phase delay <<EOF
$instruction
EOF
        case "$phase" in
            launch|probe|retry|fallback)
                if ! enabled; then outcome=disabled; continue; fi ;;
        esac
        case "$phase" in
            launch)
                if [ "$backend" = rust ] && ! rust_trial_allowed; then outcome=disabled; continue; fi
                supervisor_launch ;;
            probe)
                outcome=invalid
                supervisor_probe ;;
            clean|clean-startup|clean-now)
                cancel_network_wait
                stop_core && clean_routes || fail 'Could not stop the previous core.'
                if [ "${shell_child:-0}" = 1 ]; then wait "$child" 2>/dev/null || :; fi
                outcome=cleaned
                if [ "$phase" = clean-startup ] && [ "$startup_fallback" = 1 ] && [ -x "$CORE" ]; then
                    outcome=compatible
                fi ;;
            fallback)
                log 'Rust did not become ready. Starting Go Mihomo for this session.'
                backend=go
                startup_fallback=0
                save_pid daemon "$$" "$backend" || fail 'Could not record supervisor backend.'
                outcome=switched ;;
            retry)
                if native_core_layout; then
                    recover_core || fail 'Cannot verify core recovery state.'
                    continue
                fi
                write_state retrying
                outcome=elapsed
                if [ "$delay" = 0 ]; then
                    log 'TUN inactive. Retrying immediately.'
                else
                    log "Mihomo TUN inactive. Retrying in ${delay}s."
                    trim_log retry
                    if wait_retry_uplink "$delay" "$uplink"; then
                        log 'System uplink changed. Rebuilding TUN before retry delay elapsed.'
                        outcome=changed
                    fi
                fi ;;
            exit) return 0 ;;
            *) fail 'Invalid supervisor operation.' ;;
        esac
    done
}

supervisor_launch() {
    outcome=blocked
    write_state starting
    uplink=$(uplink_snapshot)
    if check_routes && { [ "$backend" = go ] || rust_refresh_profile; }; then
        begin_route_session "$backend" || fail 'Cannot record routing ownership.'
        prepare_tether_dns && prepare_forwarding || fail 'Could not preserve Android tethering routes and DNS.'
        prepare_keepalive || fail 'Cannot save TCP keepalive state.'
        prepare_webrtc || fail 'Cannot save WebRTC filter state.'
        if [ -f "$DATA/protection.json" ] && command -v profile_stamp >/dev/null 2>&1; then
            policy_stamp=$(profile_stamp "$DATA/protection.json") || policy_stamp=error
        else
            policy_stamp=absent
        fi
        if [ "$backend" = rust ]; then
            prepare_game || fail 'Could not prepare game acceleration routes.'
            direct_identity=initial
            publish_direct_network "$uplink"
        fi
        last_uplink=
        handoff_pending=0
        if launch_core; then
            started=$(runtime_now)
            age=0
            last_failure=ok
            was_ready=0
            mode_restored=0
            policy_applied=0
            healthy_since=-
            outcome=started
        else
            outcome=unrecorded
        fi
    fi
}

supervisor_probe() {
    resident_lost=0
    # Mihomo handles uplink changes in place. Rebuild only if routing
    # or the controller actually fails its health checks.
    if ! resident_begin; then
        case "$outcome" in exited|early-exit) return 0 ;; esac
        if ! read_pid core >/dev/null; then
            outcome=exited
            [ "$was_ready" = 1 ] || outcome=early-exit
            return 0
        fi
        # A disagreement about process identity must never reuse
        # this resident session's listener or readiness proof.
        if [ "$resident_active" = 1 ]; then resident_disable || :; fi
        resident_lost=0
        if [ "$was_ready" = 0 ]; then arm_network_wait 1000 "$child"
        else arm_network_wait 3000 "$child"; fi
        uplink=$(uplink_snapshot)
    fi
    [ "$uplink" = "$last_uplink" ] || tun_verified=0
    if [ "$backend" = rust ]; then publish_direct_network "$uplink" snapshot; fi
    if [ "$backend" = rust ] && [ "$uplink" != "$last_uplink" -o "$handoff_pending" = 1 ]; then
        # Recheck once on the next normal pass for dials already
        # in flight. Never delay the first sweep or restart TUN.
        handoff_pending=0
        case "
$uplink" in
            *"
-4 wlan"*|*"
-6 wlan"*)
                [ "$uplink" = "$last_uplink" ] || handoff_pending=1
                if [ -x "${SUPERVISOR:-}" ]; then
                    "$SUPERVISOR" --supervisor wifi-handoff "$child" "$DATA" "$BOOT_ID" 5>&- 8>&- >/dev/null ||
                        log 'Wi-Fi handoff unavailable; retaining system socket behavior.'
                else
                    "$SOCKET_REQUEST" --wifi-handoff "$child" 8>&- ||
                        log 'Wi-Fi handoff unavailable; retaining system socket behavior.'
                fi
                ;;
        esac
        last_uplink=$uplink
    fi
    failure=
    sample=ok
    route_failed=0
    if [ "$backend" = rust ] && ! rust_trial_allowed; then return 0; fi
    if [ "$backend" = rust ] && ! check_game_binding; then return 0; fi
    if ! verified_tun_pass && ! ensure_tun_routes "$backend" "$uplink"; then
        route_failed=1
        # Repair against fresh policy immediately. Never wait on a
        # stale snapshot or infer a healthy link from stale rules.
        if [ "$was_ready" = 1 ]; then
            current_uplink=$(uplink_snapshot)
            if [ "$backend" = rust ]; then publish_direct_network "$current_uplink"; fi
            if ensure_tun_routes "$backend" "$current_uplink"; then
                route_failed=0
            elif [ "$current_uplink" = "$uplink" ]; then
                # A newly advertised IPv6 route can precede
                # address setup. Give a working IPv4 TUN one
                # short repair pass before tearing it down.
                if [ "$backend" != rust ] || ! has_ipv6_uplink "$uplink" ||
                   ! tun_ready || tun6_ready; then
                    log "Rebuilding the connection because required $backend TUN routing is unavailable."
                    outcome=rebuild
                    return 0
                fi
            fi
            uplink="$current_uplink"
        fi
    fi
    if [ "$route_failed" = 1 ]; then
        sample=route
        failure="required $backend TUN routing is unavailable"
    elif native_core_layout; then
        native_controller_check
    elif ! controller_probe; then
        sample=controller
        failure='Mihomo local controller is unavailable'
    elif [ "$mode_restored" = 0 ]; then
        mode=$(tr 'A-Z' 'a-z' 2>/dev/null < "$DATA/mode") || mode=
        mode=${mode%"$(printf '\r')"}
        case "$mode" in
            rule|global|direct)
                apply_mode "$mode" || { sample=mode; failure='Mihomo could not restore the selected mode'; } ;;
            '') ;;
            *) log 'Ignoring an invalid saved proxy mode.' ;;
        esac
        [ -n "$failure" ] || mode_restored=1
    fi
    if [ -z "$failure" ]; then
        if [ "$policy_applied" = 0 ]; then
            if command -v profile_stamp >/dev/null 2>&1 &&
               [ "$(profile_stamp "$DATA/protection.json" 2>/dev/null || printf error)" != "$policy_stamp" ]; then
                log 'Rebuilding the connection because the protection policy changed during startup.'
                outcome=policy-changed
                return 0
            fi
            if [ "$backend" = go ] || protection_has_state; then
                protection_command mark || return 0
            fi
            policy_applied=1
        fi
        if native_core_layout; then
            native_publish_health || return 0
        else
            : > "$DATA/controller-ready"
            if [ -z "$uplink" ]; then write_state waiting_network; else write_state running; fi
        fi
        with_hotspot_lock 0 sync_hotspot_status "$uplink" || :
        sync_notification
        startup_fallback=0
    elif native_core_layout; then
        native_publish_health || return 0
    else
        rm -f "$DATA/controller-ready"
        write_state starting
    fi
    # Mirror each acknowledged transition for failover. A healthy
    # non-resident pass without backoff needs no helper process.
    if [ "$resident_active:$sample:$was_ready:$age:$delay" = 0:ok:1:0:0 ]; then
        action=healthy
    else
        if resident_request observe "$sample"; then
            decision=$resident_reply
        else
            decision=$("$SUPERVISOR" --supervisor health "$(runtime_now)" "$started" \
                "$delay" "$was_ready" "$healthy_since" "$age" "$last_failure" "$sample" 8>&-) ||
                fail 'Cannot evaluate supervisor health.'
        fi
        read -r action delay was_ready healthy_since age last_failure <<EOF
$decision
EOF
    fi
    case "$action" in
        rebuild)
            log "Rebuilding the connection because $failure."
            outcome=rebuild
            return 0 ;;
        timeout)
            log "Connection did not become ready within 45 seconds because $failure."
            outcome=timeout
            return 0 ;;
        healthy|starting|recheck) ;;
        *) fail 'Invalid supervisor decision.' ;;
    esac
    outcome=$action
    trim_log
    [ "$resident_lost" = 0 ] || return 0
    if [ "$resident_active" = 1 ]; then
        # A lost worker may have consumed a network event.
        # Resample immediately with a fresh waiter on failure.
        resident_pause || :
        return 0
    fi
    case "$action" in
        starting) supervisor_sleep 1 ;;
        recheck)
            cancel_network_wait
            arm_network_wait 200 "$child"
            supervisor_sleep 0.2 ;;
        healthy) supervisor_sleep 3 ;;
    esac
    return 0
}

start() {
    local requested=${3:-auto} backend=go
    enabled || fail '请先在 Root 管理器中启用 MinClash 并取消卸载。'
    [ -s "$PROFILE" ] || fail 'Import a Mihomo YAML profile first.'
    [ -c /dev/tun ] || [ -c /dev/net/tun ] || fail 'The Android kernel did not expose a TUN device.'
    [ -x "$IP" ] || fail 'The Android ip command is unavailable.'
    if [ "$requested" != auto ] && { read_pid daemon >/dev/null || read_pid core >/dev/null; }; then
        fail 'Stop TUN before choosing a core explicitly.'
    elif read_pid daemon >/dev/null; then
        return 0
    fi
    if [ "${2:-}" != prepared ]; then
        protection_command hold && protection_command activate || fail '无法建立完整防泄漏保护；TUN 未启动。请检查保护设置。'
    fi
    if [ "$requested" = rust ] || { [ "$requested" = auto ] && [ -f "$MODDIR/rust-default" ]; }; then
        if rust_trial_allowed && rust_prepare_profile; then
            backend=rust
            if [ "$requested" = auto ]; then backend=rust-auto; fi
        elif [ "$requested" = rust ] || [ ! -x "$CORE" ]; then
            fail 'Rust could not start with the current profile or module settings. Check module logs.'
        else
            log 'Using Go Mihomo for the current profile or module settings.'
        fi
    fi
    [ "$backend" != go ] || [ -x "$CORE" ] || fail 'The Root module is missing its Go Mihomo binary.'
    rm -f "$DATA/protection-degraded"
    write_state starting || fail 'Cannot write MinClash state.'
    if [ "$BB" = /system/bin/toybox ]; then
        /system/bin/nohup "$SUPERVISOR" --supervisor launch "$BB" "$MODDIR/control.sh" "${1:-manual}" "$backend" </dev/null >> "$LOG" 2>&1 9>&- &
    else
        "$BB" nohup "$SUPERVISOR" --supervisor launch "$BB" "$MODDIR/control.sh" "${1:-manual}" "$backend" </dev/null >> "$LOG" 2>&1 9>&- &
    fi
    await_supervisor "$!"
}

await_supervisor() {
    local count=0 reply
    reply=$("$SUPERVISOR" --supervisor await-daemon "$1" "$DATA" "$BOOT_ID" 5>&- 8>&- 9>&-) || reply=failed
    case "$reply" in
        ready) return 0 ;;
        unsupported) ;;
        *)
            # Another launch may have won daemon.lock.
            read_pid daemon >/dev/null && return 0
            fail 'Could not start the supervisor. Check logs.' ;;
    esac
    until read_pid daemon >/dev/null; do
        [ "$count" -lt 20 ] || fail 'Could not start the supervisor. Check logs.'
        sleep 0.1
        count=$((count + 1))
    done
}

stop_supervisor() {
    local pid=$1 count=0 reply
    reply=$("$SUPERVISOR" --supervisor stop-daemon "$pid" "$DATA" "$BOOT_ID" 5>&- 8>&- 9>&-) || return 1
    case "$reply" in
        forced) log 'MinClash supervisor did not respond to SIGTERM. Sent SIGKILL.' ;;
        stopped|gone) ;;
        unsupported)
            [ "$(read_pid daemon)" = "$pid" ] || return 1
            kill -TERM "$pid" 2>/dev/null || :
            while [ "$(read_pid daemon)" = "$pid" ] && [ "$count" -lt 150 ]; do
                sleep 0.1
                count=$((count + 1))
            done
            if [ "$(read_pid daemon)" = "$pid" ]; then
                log 'MinClash supervisor did not respond to SIGTERM. Sending SIGKILL.'
                kill -KILL "$pid" 2>/dev/null || :
                count=0
                while [ "$(read_pid daemon)" = "$pid" ] && [ "$count" -lt 10 ]; do
                    sleep 0.1
                    count=$((count + 1))
                done
                [ "$(read_pid daemon)" != "$pid" ] || fail 'The supervisor is still stopping. Check logs.'
            fi
        ;;
        *) return 1 ;;
    esac
    # Never clean up a replacement session.
    ! read_pid daemon >/dev/null
}

stop() {
    local pid
    if pid=$(read_pid daemon); then
        stop_supervisor "$pid" || fail 'The supervisor is still stopping. Check logs.'
    fi
    stop_core && clean_routes || fail 'Could not stop the core.'
    write_state stopped
}

check_profile() {
    enabled || fail '请先在 Root 管理器中启用 MinClash 并取消卸载。'
    local operation="$1" candidate expected requested validation result=0 profile_hash session policy started=0 ended=0 elapsed line
    local validator="$CORE" validation_home="$DATA"
    if [ "$operation" != validate ]; then
        session=$(profile_session) || fail 'MINCLASH_PROFILE_REPLACE_STATE'
        if [ "$operation" = import ] && [ "$session" != stopped ]; then
            fail 'Stop TUN before replacing the profile.'
        fi
        if [ "$operation" = replace-profile ] && [ "$session" = stopped ]; then
            fail 'MINCLASH_PROFILE_REPLACE_STATE'
        fi
        profile_hash=$(profile_stamp "$PROFILE") || fail 'MINCLASH_PROFILE_REPLACE_STALE'
        policy=$(profile_stamp "$DATA/protection.json") || fail 'MINCLASH_PROFILE_REPLACE_STALE'
    fi
    read -r expected || fail 'No profile length was received.'
    case "$expected" in ''|*[!0-9]*) fail 'Invalid profile length.' ;; esac
    [ "$expected" -gt 0 ] && [ "$expected" -le "$LIMIT" ] || fail 'Profile must be 1 byte to 2 MiB.'
    if [ "$operation" = replace-profile ]; then
        read -r requested || fail 'MINCLASH_PROFILE_REPLACE_STALE'
        [ "$requested" = "$profile_hash" ] && [ "$profile_hash" != absent ] || fail 'MINCLASH_PROFILE_REPLACE_STALE'
    fi
    candidate=$(mktemp "$DATA/import.XXXXXX") || fail 'Cannot create temporary profile.'
    validation="$candidate.log"
    trap 'rm -f "$candidate" "$validation"' EXIT TERM INT
    head -c "$((LIMIT + 1))" > "$candidate" || fail 'Could not read profile.'
    [ "$(wc -c < "$candidate")" -eq "$expected" ] || fail 'Profile transfer was incomplete or oversized.'
    if [ ! -x "$CORE" ]; then
        rust_standalone_validation_allowed || fail 'The Root module is missing its Mihomo binary.'
        validator="$MODDIR/rust-trial.sh"
        validation_home="$DATA/rust-trial"
        mkdir -p "$validation_home" || fail 'Cannot create the Rust validation directory.'
    fi
    has_timeout || fail 'MINCLASH_PROFILE_NO_TIMEOUT'
    # Validation may download shared geodata. Serialize validators without blocking
    # service commands, and use the action lock only to compare and install.
    exec 7>"$DATA/profile-validation.lock" || fail 'Cannot lock MinClash validation.'
    lock_fd 7 || fail 'Another MinClash profile is being validated.'
    if [ -r /proc/uptime ] && read -r line _ < /proc/uptime 2>/dev/null; then
        started=${line%%.*}
    fi
    run_with_timeout 120 "$validator" -t -d "$validation_home" -f "$candidate" > "$validation" 2>&1 5>&- 7>&- || result=$?
    tail -c 12000 "$validation" >> "$LOG"
    case "$result" in
        0) ;;
        124) fail 'MINCLASH_PROFILE_TIMEOUT' ;;
        137)
            if [ -r /proc/uptime ] && read -r line _ < /proc/uptime 2>/dev/null; then
                ended=${line%%.*}
                case "$started" in ''|*[!0-9]*) started=0 ;; esac
                case "$ended" in ''|*[!0-9]*) ended=0 ;; esac
                elapsed=$((ended - started))
                [ "$elapsed" -lt 115 ] && fail 'MINCLASH_PROFILE_REJECTED'
            fi
            fail 'MINCLASH_PROFILE_TIMEOUT' ;;
        *)
            if grep -Eiq "can't download (geo(site|ip)\.dat|mmdb|asn)" "$validation"; then
                fail 'MINCLASH_PROFILE_GEODATA'
            fi
            fail 'MINCLASH_PROFILE_REJECTED' ;;
    esac
    if [ "$operation" != validate ]; then
        exec 9>"$DATA/action.lock" || fail 'Cannot lock MinClash actions.'
        wait_lock_fd 9 20 || fail 'MINCLASH_PROFILE_REPLACE_STATE'
        enabled && [ "$(profile_session)" = "$session" ] || fail 'MINCLASH_PROFILE_REPLACE_STATE'
        [ "$(profile_stamp "$PROFILE")" = "$profile_hash" ] &&
            [ "$(profile_stamp "$DATA/protection.json")" = "$policy" ] || fail 'MINCLASH_PROFILE_REPLACE_STALE'
        if [ "$validator" != "$CORE" ]; then
            rust_standalone_validation_allowed || fail 'MINCLASH_PROFILE_REPLACE_STATE'
        fi
        if [ "$operation" = replace-profile ]; then
            stop || fail 'Could not stop TUN before replacing the profile.'
        fi
        mv -f "$candidate" "$PROFILE" || fail 'Could not save profile.'
        exec 9>&-
    fi
    exec 7>&-
    rm -f "$candidate" "$validation"
    trap - EXIT TERM INT
}

rust_standalone_validation_allowed() {
    [ -f "$MODDIR/rust-default" ] && [ -x "$MODDIR/rust-trial.sh" ] &&
        rust_trial_allowed && { ! protection_has_state || protection_command policy >/dev/null; }
}

profile_stamp() {
    local digest
    if [ -f "$1" ]; then
        digest=$(sha256sum "$1") || return 1
        printf '%s\n' "${digest%% *}"
    else
        printf 'absent\n'
    fi
}

profile_session() {
    local identity
    if identity=$(read_pid daemon session); then
        printf 'daemon:%s\n' "$identity"
    elif identity=$(read_pid core session); then
        printf 'core:%s\n' "$identity"
    elif [ "$(cat "$DATA/routes-owned" 2>/dev/null)" = "$BOOT_ID" ] ||
         [ "$(cat "$DATA/forwarding-owned" 2>/dev/null)" = "$BOOT_ID" ] ||
         [ "$(cat "$DATA/tether-dns-owned" 2>/dev/null)" = "$BOOT_ID" ] ||
         [ "$(cat "$DATA/hotspot-owned" 2>/dev/null)" = "$BOOT_ID" ]; then
        printf 'orphaned\n'
    else
        printf 'stopped\n'
    fi
}

status_processes() {
    local summary heartbeat=-
    hotspot_enabled= sent= received= controller_ready=
    if [ "${1:-}" = status-notification ]; then heartbeat=$(runtime_now); fi
    if summary=$("$SUPERVISOR" --supervisor app-status "$DATA" "$BOOT_ID" "$heartbeat" 2>/dev/null); then
        read -r state status_backend core_session controller_ready hotspot_enabled hotspot_value hotspot_cause sent received <<EOF
$summary
EOF
        case "$status_backend" in
            go|rust|-) [ -n "$core_session" ] && return 0 ;;
        esac
    fi
    hotspot_enabled= controller_ready=
    if [ "$heartbeat" != - ]; then notification_heartbeat_shell || :; fi
    status_backend=$(read_pid daemon backend) || status_backend=-
    core_session=$(read_pid core session) || core_session=-
    if [ "$status_backend" != - ]; then
        state=$(cat "$DATA/state" 2>/dev/null) || state=starting
    elif [ "$core_session" != - ] || [ "$(cat "$DATA/routes-owned" 2>/dev/null)" = "$BOOT_ID" ] ||
        [ "$(cat "$DATA/forwarding-owned" 2>/dev/null)" = "$BOOT_ID" ] ||
        [ "$(cat "$DATA/tether-dns-owned" 2>/dev/null)" = "$BOOT_ID" ] ||
        [ "$(cat "$DATA/hotspot-owned" 2>/dev/null)" = "$BOOT_ID" ]; then
        state=orphaned
    else
        state=stopped
    fi
}

case "${1:-}" in
    run-resident) run_supervisor "${2:-manual}" "${3:-go}" 1; exit ;;
    run) run_supervisor "${2:-manual}" "${3:-go}"; exit ;;
    import|validate|replace-profile) check_profile "$1"; exit ;;
    share-import) share_import; exit ;;
    api) api; exit ;;
    notification-heartbeat) notification_heartbeat; exit ;;
    status|status-notification)
        status_processes "$1"
        printf 'state=%s\n' "$state"
        echo health=1
        core_up=0
        if [ "$core_session" != - ]; then
            echo core_running=1
            printf 'core_session=%s\n' "$core_session"
            core_up=1
        fi
        if tun_ready; then echo tun4=1; fi
        if tun6_ready; then
            echo tun6=1
        elif [ "$core_up" = 1 ] && has_ipv6_uplink "$(uplink_snapshot)"; then
            echo tun6_required=1
        fi
        if [ "$controller_ready" = 1 ] || { [ -z "$controller_ready" ] && [ "$core_up" = 1 ] &&
                [ -S "$SOCKET" ] && [ -f "$DATA/controller-ready" ]; }; then
            echo controller_ready=1
        fi
        if [ -s "$PROFILE" ]; then echo profile=1; else echo profile=0; fi
        if [ -f "$MODDIR/.app-managed" ]; then
            echo app_managed=1
            if [ -f "$MODDIR/.boot-on" ]; then echo boot=1; else echo boot=0; fi
        elif [ -e "$DATA/boot-off" ]; then echo boot=0; else echo boot=1; fi
        if enabled; then echo enabled=1; else echo enabled=0; fi
        if [ -x "$SOCKET_REQUEST" ]; then echo control=1; fi
        echo hotspot=1
        if [ -n "$hotspot_enabled" ]; then
            printf 'hotspot_enabled=%s\nhotspot_state=%s\nhotspot_reason=%s\n' "$hotspot_enabled" "$hotspot_value" "$hotspot_cause"
        else
            hotspot_report
            if [ -s "$DATA/hotspot-traffic" ]; then read -r sent received < "$DATA/hotspot-traffic"; fi
        fi
        if [ -n "$sent" ] && [ -n "$received" ]; then
            printf 'hotspot_sent=%s\nhotspot_received=%s\n' "$sent" "$received"
        fi
        hotspot_guard_report
        # The periodic notification poll only needs to know that it is on.
        if [ "$1" = status ]; then share_report
        elif [ -f "$DATA/share/on" ]; then printf 'share=1\nshare_enabled=1\n'; fi
        echo notification_recovery=1
        echo notification_heartbeat=1
        if [ -f "$DATA/notification-on" ]; then echo notification_enabled=1; fi
        echo validate=1
        echo replace_profile=1
        if [ ! -f "$MODDIR/.app-managed" ] && protection_available; then echo protection=1; fi
        if [ -f "$DATA/protection-owned" ]; then
            if [ ! -f "$DATA/protection-degraded" ] && protection_command status >/dev/null 2>&1; then
                echo protection_armed=1
            else
                echo protection_degraded=1
            fi
        fi
        echo traffic_summary=1
        echo app_traffic=1
        if [ -f "$MODDIR/rust-trial.sh" ] && [ "$status_backend" = rust ]; then
            echo core_backend=rust
            if [ "$core_up" = 1 ] && [ -f "$DATA/rust-trial/system-dns.state" ]; then
                printf 'system_dns=%s\n' "$(cat "$DATA/rust-trial/system-dns.state")"
            fi
            echo compact_overview=1
        elif [ "$core_up" = 1 ]; then
            echo core_backend=go
        fi
        keepalive_status "$core_up"
        if [ -f "$MODDIR/rust-standalone" ]; then
            echo game_compat=1
            if [ -f "$DATA/game-on" ]; then echo game_configured=1; fi
            if [ "$core_up" = 1 ] && [ -f "$DATA/game-active" ]; then echo game_active=1; fi
        fi
        webrtc_status "$core_up"
        exit ;;
    logs)
        for file in "$DATA/previous.log" "$LOG"; do
            if [ -f "$file" ]; then tail -c 12000 "$file"; fi
        done
        exit ;;
    protection-get) protection_command get; exit ;;
    protection-policy)
        if ! protection_available && rust_standalone_validation_allowed; then
            printf '%s\n' '{"policy":{"version":1,"apps":[],"strictDns":false,"dnsProxy":"","bootstrap":false}}'
        else
            protection_command policy
        fi
        exit ;;
    game-get)
        if [ -f "$DATA/game-apps" ]; then cat "$DATA/game-apps"; fi
        exit ;;
    webrtc-get)
        if [ -f "$DATA/webrtc-apps" ]; then cat "$DATA/webrtc-apps"; fi
        exit ;;
    protection-watch)
        [ -f "$DATA/protection-owned" ] || exit 0
        if [ ! -f "$DATA/protection-degraded" ] && protection_command check; then exit 0; fi
        if [ ! -f "$DATA/protection-degraded" ]; then
            log 'Rechecking the application protection policy after a failed health check.'
            : > "$DATA/protection-degraded"
        fi ;;
esac

exec 9>"$DATA/action.lock"
case "${1:-}" in
    protection-watch)
        wait_lock_fd 9 20 || exit 1 ;;
    boot|stop|protection-early|protection-restore|protection-off|hotspot-off|hotspot-guard-off|share-off|share-guard-off)
        wait_lock_fd 9 30 || fail 'Another MinClash operation is in progress or flock is unavailable.' ;;
    *)
        lock_fd 9 || fail 'Another MinClash operation is in progress or flock is unavailable.' ;;
esac
case "${1:-}" in
    protection-early) protection_command hold ;;
    protection-restore) protection_command hold && protection_command activate ;;
    protection-watch)
        if [ -f "$DATA/protection-owned" ]; then
            repair=repair
            if read_pid core >/dev/null && [ -f "$DATA/controller-ready" ]; then repair=repair-running; fi
            if result=$(protection_command "$repair"); then
                rm -f "$DATA/protection-degraded"
            else
                : > "$DATA/protection-degraded"
                if printf '%s\n' "$result" | grep -qx 'protection_held=1'; then exit 0; fi
                exit 1
            fi
        fi ;;
    protection-set)
        [ ! -f "$MODDIR/.app-managed" ] || fail '独立模式没有开机早期防护服务，无法启用防泄漏。'
        set_protection set ;;
    protection-off) set_protection off ;;
    boot) protection_command hold && protection_command activate || fail '无法恢复防泄漏规则。'; with_hotspot_lock 20 guard_hotspot || :; share_resume; if [ ! -e "$DATA/boot-off" ] && [ -s "$PROFILE" ]; then start boot prepared; fi ;;
    start) share_resume; start ;;
    start-go) start manual '' go ;;
    start-rust)
        [ -f "$MODDIR/rust-trial.sh" ] || fail 'Install the experimental Rust trial module first.'
        start manual '' rust ;;
    stop) share_pause_for_update; stop ;;
    clear-profile)
        enabled || fail 'Enable the MinClash module before restoring a profile.'
        if read_pid daemon >/dev/null || read_pid core >/dev/null; then
            fail 'Stop TUN before clearing the profile.'
        fi
        rm -f "$PROFILE" ;;
    mode-rule|mode-global|mode-direct) set_mode "${1#mode-}" ;;
    boot-on)
        if [ -f "$MODDIR/.app-managed" ]; then : > "$MODDIR/.boot-on"; else rm -f "$DATA/boot-off"; fi ;;
    boot-off)
        if [ -f "$MODDIR/.app-managed" ]; then rm -f "$MODDIR/.boot-on"; else : > "$DATA/boot-off"; fi ;;
    hotspot-on)
        protection_command check-hotspot &&
            { with_hotspot_lock 20 set_hotspot on || fail 'Hotspot proxy is busy. Try again.'; } ;;
    hotspot-guard-on|hotspot-guard-off)
        with_hotspot_lock 20 set_hotspot_guard "${1#hotspot-guard-}" || fail 'Hotspot proxy is busy. Try again.' ;;
    hotspot-off)
        # Uninstalling only knows this command, so it ends both modes.
        share_result=0
        share_off || share_result=1
        with_hotspot_lock 20 set_hotspot off || fail 'Hotspot proxy is busy. Try again.'
        [ "$share_result" = 0 ] || fail '无法完整关闭独立网络共享，请重试。' ;;
    share-on) share_on ;;
    share-off) share_off || fail '无法完整关闭独立网络共享，请重试。' ;;
    share-guard-on|share-guard-off) set_share_guard "${1#share-guard-}" ;;
    keepalive-off|keepalive-conservative|keepalive-balanced|keepalive-aggressive)
        set_keepalive "${1#keepalive-}" || fail 'Cannot save TCP keepalive setting.' ;;
    game-set)
        enabled && [ -f "$MODDIR/rust-standalone" ] || fail '需要启用 Rust 单内核模块。'
        protection_command game-set || exit 1
        : > "$DATA/game-on" || fail '无法保存游戏加速设置。' ;;
    game-off) rm -f "$DATA/game-on" || fail '无法关闭游戏加速兼容。' ;;
    webrtc-on|webrtc-off)
        enabled || fail '请先启用 MinClash 模块。'
        set_webrtc "${1#webrtc-}" || fail '无法保存 WebRTC 设置。' ;;
    webrtc-set-apps)
        enabled || fail '请先启用 MinClash 模块。'
        set_webrtc_apps || fail '无法保存 WebRTC 应用规则，请检查应用包名和规则数量。' ;;
    notification-on) : > "$DATA/notification-on"; rm -f "$DATA/notification-attempt" ;;
    notification-off) rm -f "$DATA/notification-on" "$DATA/notification-heartbeat" "$DATA/notification-attempt" ;;
    *) fail 'Usage: control.sh status|start|stop|logs|boot-on|boot-off|hotspot-on|hotspot-off|hotspot-guard-on|hotspot-guard-off|share-on|share-off|share-guard-on|share-guard-off|share-import|import|validate|api|mode-rule|mode-global|mode-direct' ;;
esac
