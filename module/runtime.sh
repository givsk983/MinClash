# Shared supervisor helpers. No Android service calls may inherit the root-only log FD.
runtime_now() { local value rest; read -r value rest < /proc/uptime; printf '%s\n' "${value%%.*}"; }

has_ipv6_uplink() {
    printf '%s\n' "$1" | grep -q '^-6 '
}

mark_owned() {
    printf '%s\n' "$BOOT_ID" > "$DATA/$1.new" &&
        mv -f "$DATA/$1.new" "$DATA/$1"
}

begin_route_session() {
    route_journal=0
    if [ "$1" = rust ]; then
        printf 'v1 %s\n' "$BOOT_ID" > "$DATA/routes-intent.new" &&
            mv -f "$DATA/routes-intent.new" "$DATA/routes-intent" || return 1
        mark_owned routes-journaled || return 1
        route_journal=1
    else
        rm -f "$DATA/routes-intent" "$DATA/routes-journaled" || return 1
    fi
    mark_owned routes-owned
}

record_tun_rules() {
    [ "${route_journal:-0}" = 1 ] || return 0
    "$SUPERVISOR" --supervisor record-rules "$DATA" "$BOOT_ID" "$@" 5>&- 8>&-
}

# Game and accelerator sockets must reach Android's policy rules together.
# Use one priority in the supervisor's reserved range, never a physical table
# or a VPN netId, both of which can change while the game is running.
game_package_stamp() {
    stat -c '%i:%s:%Y' /data/system/packages.list 2>/dev/null
}

game_binding() {
    local ids
    ids=$(protection_command game-uids) || return 1
    printf '%s\n' "$ids" | awk '
        NR != 1 || NF < 1 || NF > 128 { exit 1 }
        { for (i=1; i<=NF; ++i) if ($i !~ /^1[0-9][0-9][0-9][0-9]$/ || seen[$i]++) exit 1 }
    ' || return 1
    printf '%s\n' "$ids"
}

# Only "unsupported" permits the compatibility path. A conflict, an
# incomplete dump or an uncertain ACK must never trigger a second write.
routing_native() {
    routing_reply=unsupported
    # The optional Go comparison core installs a different policy layout.
    if [ "$1" = ready ] && [ "${backend:-${status_backend:-}}" = go ]; then return 0; fi
    if [ "$IP" = /system/bin/ip ] && [ -x "${SUPERVISOR:-}" ] &&
       [ "$IFACE:$TABLE:$FIRST_RULE:$LAST_RULE" = minclash0:20882:8800:8810 ] &&
       [ "${TETHER_DNS_RULE:-8795}:${FORWARD_RULE:-8799}" = 8795:8799 ]; then
        routing_reply=$("$SUPERVISOR" --supervisor routing "$@" 5>&- 6>&- 8>&-) || return 1
        case "$routing_reply" in applied|unsupported) ;; pending) [ "$1" = sync ] || return 1 ;; *) return 1 ;; esac
    fi
    return 0
}

# Only a failure before sending the request permits a backend switch.
# Missing rules end cleanup loops; callers check the final kernel state.
policy_rule() {
    local reply
    if [ "$IP" = /system/bin/ip ] && [ -x "${SUPERVISOR:-}" ]; then
        reply=$("$SUPERVISOR" --supervisor policy "$@" 5>&- 6>&- 8>&-) || return 1
        case "$reply" in
            applied) return 0 ;;
            unsupported) ;;
            *) return 1 ;;
        esac
    fi
    "$IP" "$@"
}

# Only an untouched batch can fall back to individual operations. Keep
# custom ip frontends and non-standard policy layouts on the old path.
policy_batch() {
    batch_reply=unsupported
    if [ "$IP" = /system/bin/ip ] && [ -x "${SUPERVISOR:-}" ] &&
       [ "$FIRST_RULE:$LAST_RULE:$TABLE" = 8800:8810:20882 ]; then
        batch_reply=$("$SUPERVISOR" --supervisor policy-batch "$@" 5>&- 6>&- 8>&-) || return 1
        case "$batch_reply" in applied|unsupported) ;; *) return 1 ;; esac
    fi
    return 0
}

game_rule() {
    policy_rule "$1" rule "$2" pref "$((FIRST_RULE + 1))" iif lo uidrange "$3-$3" goto "$LAST_RULE"
}

game_rules() {
    local family uid result=0 batch_reply
    policy_batch game "$1" "$game_ids" || return 1
    [ "$batch_reply" != applied ] || return 0
    for family in -4 -6; do
        for uid in $game_ids; do
            game_rule "$family" "$1" "$uid" || result=1
        done
    done
    return "$result"
}

# Reuse the normal route snapshot after a network change. No polling loop,
# per-app process launch, or TUN restart while the exemptions are intact.
ensure_game_rules() {
    local uid missing= bits=${3:-}
    # Consume only the already authorized binding, in its original order.
    # Validate the whole plan before issuing any write.
    if [ -n "$bits" ]; then
        case "$bits" in *[!01]*) return 1 ;; esac
        for uid in $game_ids; do
            case "$bits" in
                1*) missing="$missing $uid" ;;
                0*) ;;
                *) return 1 ;;
            esac
            bits=${bits#?}
        done
        [ -z "$bits" ] || return 1
        for uid in $missing; do game_rule "$1" add "$uid" || return 1; done
        return 0
    fi
    # Match entire selectors, including priority and jump destination.
    missing=$(printf '%s\n' "$2" | awk -v slot="$((FIRST_RULE + 1)):" -v ids="$game_ids" -v target="$LAST_RULE" '
        $1 == slot {
            count++
            if ($2=="from" && $3=="all" && $4=="iif" && $5=="lo" && $6=="uidrange" &&
                $8=="goto" && ("x" $9)==("x" target) && (NF==9 || (NF==10 && $10=="[unresolved]")))
                present[$7]=1
        }
        END {
            n=split(ids, list, " ")
            for (i=1; i<=n; ++i) if (!present[list[i] "-" list[i]]) { print list[i]; lost++ }
            if (lost && count+lost!=n) exit 1
        }
    ') || return 1
    for uid in $missing; do game_rule "$1" add "$uid" || return 1; done
}

prepare_game() {
    game_ids= game_compat=0
    rm -f "$DATA/game-active" || return 1
    [ -f "$DATA/game-on" ] || return 0
    if ! game_stamp=$(game_package_stamp) || ! game_ids=$(game_binding) ||
       [ "$game_stamp" != "$(game_package_stamp)" ]; then
        log 'Game acceleration unavailable. Keeping normal TUN routing.'
        game_ids=
        return 0
    fi
    # Like tether DNS, these jumps resolve once rust_trial_routes adds LAST_RULE.
    record_tun_rules game "$game_ids" || return 1
    if ! game_rules add; then
        game_rules del 2>/dev/null || :
        # Only fall back if no partial exemption remains.
        local family rules routing_reply
        routing_native clear game || return 1
        if [ "$routing_reply" != applied ]; then
            for family in -4 -6; do
                rules=$("$IP" "$family" rule show) || return 1
                if printf '%s\n' "$rules" | grep -Eq "^$((FIRST_RULE+1)):"; then return 1; fi
            done
        fi
        game_ids=
        log 'Game routing unsupported. Keeping normal TUN routing.'
        return 0
    fi
    : > "$DATA/game-active" || return 1
    game_compat=1
}

check_game_binding() {
    local stamp
    [ -n "${game_ids:-}" ] || return 0
    stamp=$(game_package_stamp) || stamp=
    [ -n "$stamp" ] && [ "$stamp" = "$game_stamp" ] && return 0
    if [ -n "$stamp" ] && [ "$(game_binding)" = "$game_ids" ] &&
       [ "$stamp" = "$(game_package_stamp)" ]; then
        game_stamp=$stamp
        return 0
    fi
    # Do not hand an old UID to a newly installed app. Keep the current
    # session's DNS mode and capture priority until the next TUN start.
    game_rules del && rm -f "$DATA/game-active" || return 1
    game_ids=
    log 'Game UID binding changed. Restored normal routing for the selected apps.'
}

tun_ready_for_uplink() {
    tun_ready && { ! has_ipv6_uplink "$1" || tun6_ready; }
}

ensure_tun_routes() {
    if [ "$1" = rust ]; then rust_trial_routes "$2" || return 1; fi
    tun_ready_for_uplink "$2"
}

native_core_layout() {
    [ -x "${SUPERVISOR:-}" ] && [ "${CORE:-}" = "${MODDIR:-}/bin/mihomo" ] &&
        [ "$SOCKET" = "$DATA/control.sock" ] && [ "$LOG" = "$DATA/core.log" ]
}

# Keep the last acknowledged restore bit for the single-call worker.
# A lost PATCH reply must not trigger a second write in the same pass.
native_controller_check() {
    local reply
    if [ "$resident_active" = 1 ]; then
        if resident_request controller; then reply=$resident_reply; else reply=controller; fi
    else
        reply=$("$SUPERVISOR" --supervisor controller "$DATA" "$BOOT_ID" "$child" "$mode_restored" 5>&- 6>&- 8>&-) || reply=controller
    fi
    case "$reply" in
        ok) mode_restored=1 ;;
        ignored) mode_restored=1; log 'Ignoring an invalid saved proxy mode.' ;;
        mode) sample=mode; failure='Could not restore the selected proxy mode' ;;
        *) sample=controller; failure='Local controller is unavailable' ;;
    esac
}

native_publish_health() {
    local network=offline reply
    [ -z "$uplink" ] || network=online
    if resident_request report "$sample" "$network"; then
        reply=$resident_reply
    else
        # Publication is idempotent and bound to this process identity.
        reply=$("$SUPERVISOR" --supervisor report "$DATA" "$BOOT_ID" "$child" "$sample" "$network" 5>&- 6>&- 8>&-) || return 1
    fi
    [ "$reply" = published ]
}

launch_core() {
    shell_child=0
    if native_core_layout; then
        set -- "$MODDIR" "$DATA" "$BOOT_ID" "$backend" "$$" "${game_compat:-0}" "${MINCLASH_TCP_KEEPALIVE:-off}"
        if [ "$resident_active" = 1 ]; then
            # A lost acknowledgement is never permission to launch twice.
            resident_request spawn "$@" || return 1
            child=$resident_reply
        else
            child=$("$SUPERVISOR" --supervisor start-core "$@" </dev/null 5>&- 6>&- 8>&- 9>&-) || return 1
        fi
        case "$child" in ''|0|1|*[!0-9]*) return 1 ;; esac
        return 0
    fi

    # Compatibility for nonstandard launchers and custom core paths.
    shell_child=1
    if [ "$backend" = rust ]; then
        MINCLASH_GAME_COMPAT="$game_compat" \
        MINCLASH_DNS_DIR="$DATA/rust-trial" MINCLASH_TCP_KEEPALIVE="$MINCLASH_TCP_KEEPALIVE" MINCLASH_WEBRTC_APPS="$MINCLASH_WEBRTC_APPS" \
            "$MODDIR/rust-trial.sh" -d "$DATA/rust-trial" -f "$DATA/rust-trial/profile.yaml" --ext-ctl-unix "$SOCKET" </dev/null >> "$LOG" 2>&1 5>&- 8>&- &
    else
        SKIP_SYSTEM_IPV6_CHECK=1 MINCLASH_TCP_KEEPALIVE="${MINCLASH_TCP_KEEPALIVE:-}" MINCLASH_WEBRTC_APPS="${MINCLASH_WEBRTC_APPS:-}" \
            "$CORE" -d "$DATA" -f "$PROFILE" -ext-ctl-unix "$SOCKET" </dev/null >> "$LOG" 2>&1 5>&- 8>&- &
    fi
    child=$!
    save_pid core "$child" && return 0
    kill -TERM "$child" 2>/dev/null || :
    wait "$child" 2>/dev/null || :
    return 1
}

# Allow TERM to interrupt even a long crash backoff. Only a missing
# network listener can fall back to polling, never an unfinished teardown.
recover_core() {
    local result=0 remaining deadline=$(( $(runtime_now) + delay ))
    outcome=elapsed
    "$SUPERVISOR" --supervisor recover-core "${MANAGER:-$MODDIR}" "$DATA" "$delay" "$uplink" </dev/null 5>&- 6>&- 8>&- 9>&- &
    network_wait_pid=$!
    wait "$network_wait_pid" || result=$?
    network_wait_pid=
    case "$result" in
        0) outcome=changed ;;
        2) ;;
        3)
            remaining=$((deadline - $(runtime_now)))
            if [ "$remaining" -gt 0 ] && wait_retry_uplink "$remaining" "$uplink"; then outcome=changed; fi ;;
        *) return 1 ;;
    esac
    return 0
}

# If a worker dies while evaluating a sample, don't wait on the missing
# listener. The next pass arms a fresh one before reading network state.
resident_disable() {
    resident_active=0
    resident_lost=1
    exec 5>&-
    log 'Resident worker disconnected. Continuing with per-pass checks.'
    return 1
}

# Only one short request can be outstanding. Never interpret a response as
# shell code. A broken pipe or stalled worker yields to the original loop.
resident_request() {
    [ "$resident_active" = 1 ] || return 1
    local sent=0
    trap '' PIPE
    printf '%s\n' "$*" >&5 2>/dev/null || sent=1
    trap - PIPE
    if [ "$sent" = 0 ] && IFS= read -r -t 5 resident_reply <&5; then return 0; fi
    resident_disable
}

resident_begin() {
    local row view= verified=0
    tun_verified=0
    [ "$resident_active" = 1 ] || return 1
    resident_request begin "$child" "$started" "$delay" "$IFACE" "$TABLE" "$DATA" "$BOOT_ID" || return 1
    case "$resident_reply" in
        exited|early-exit) outcome=$resident_reply; return 1 ;;
        gone) return 1 ;;
        ip)
            uplink=$(uplink_routes | "$SUPERVISOR" --supervisor uplink "$IFACE" "$TABLE" 5>&- 8>&-) ||
                resident_disable
            return ;;
        snapshot) ;;
        snapshot-ready) verified=1 ;;
        *) resident_disable; return 1 ;;
    esac
    while IFS= read -r -t 2 row <&5; do
        case "$row" in
            end) uplink=$view; tun_verified=$verified; return 0 ;;
            '-4 '*|'-6 '*|'default-rule '*)
                if [ -n "$view" ]; then view="$view
$row"; else view=$row; fi ;;
            *) break ;;
        esac
    done
    resident_disable
}

# The native proof is valid only for a previously healthy ordinary dual-stack
# session. Startup, pending cleanup, game rules and repairs use fresh checks.
verified_tun_pass() {
    [ "$tun_verified" = 1 ] && [ "$backend" = rust ] && [ "$was_ready" = 1 ] &&
        [ "$age" = 0 ] && [ "${game_compat:-0}" = 0 ] && [ -z "${game_ids:-}" ] &&
        [ "${RUST_V6_CLEANUP_PENDING:-0}" = 0 ] &&
        [ "$FIRST_RULE" = 8800 ] && [ "$LAST_RULE" = 8810 ]
}

resident_pause() {
    if IFS= read -r -t 5 resident_reply 2>/dev/null <&5 && [ "$resident_reply" = wake ]; then
        return 0
    fi
    resident_disable
}

# Arm before sampling routes. A change during the controller, hotspot or
# notification checks then leaves a completed waiter for this same pass.
arm_network_wait() {
    [ -x "${SOCKET_REQUEST:-}" ] || return 0
    "$SOCKET_REQUEST" --wait-network "$1" "${2:-0}" </dev/null 8>&- &
    network_wait_pid=$!
}

cancel_network_wait() {
    [ -n "${network_wait_pid:-}" ] || return 0
    kill "$network_wait_pid" 2>/dev/null || :
    wait "$network_wait_pid" 2>/dev/null || :
    network_wait_pid=
}

supervisor_sleep() {
    local pause result=0
    network_woke=0
    if [ -n "${network_wait_pid:-}" ]; then
        wait "$network_wait_pid" || result=$?
        network_wait_pid=
        case "$result" in
            0) return 0 ;;
            2|3) network_woke=1; return 0 ;;
        esac
        # Missing helper features or an execution failure: keep timed polling.
    fi
    sleep "$1" 8>&- &
    pause=$!
    trap 'kill "$pause" 2>/dev/null || :; exit 0' TERM INT
    wait "$pause"
    trap 'exit 0' TERM INT
}

native_uplink_wait() {
    [ "${IP:-}" = /system/bin/ip ] && [ "${IFACE:-}:${TABLE:-}" = minclash0:20882 ] &&
        [ -n "${MODDIR:-}" ] && [ -x "${SUPERVISOR:-}" ] || return 1
    local result=0
    "$SUPERVISOR" --supervisor await-uplink "${MANAGER:-$MODDIR}" "$1" "$2" </dev/null 5>&- 6>&- 8>&- 9>&- &
    network_wait_pid=$!
    wait "$network_wait_pid" || result=$?
    network_wait_pid=
    return "$result"
}

wait_retry_uplink() {
    local remaining="$1" previous="$2" next deadline
    deadline=$(( $(runtime_now) + remaining ))
    if native_uplink_wait "$deadline" "$previous"; then return 0
    elif [ "$?" = 2 ]; then return 1; fi
    while enabled; do
        arm_network_wait 1000
        next=$(uplink_snapshot)
        if [ -n "$next" ] && [ "$next" != "$previous" ]; then
            cancel_network_wait
            return 0
        fi
        previous="$next"
        if [ "$remaining" -le 0 ] || [ "$(runtime_now)" -ge "$deadline" ]; then
            cancel_network_wait
            break
        fi
        supervisor_sleep 1
        # Unrelated events must neither consume a second nor extend the deadline.
        if [ "${network_woke:-0}" = 0 ]; then remaining=$((remaining - 1)); fi
    done
    return 1
}

notification_user() {
    local user
    user=$(hotspot_android_command /system/bin/am get-current-user) || return 1
    case "$user" in ''|*[!0-9]*) return 1 ;; esac
    printf '%s\n' "$user"
}

notification_launch_allowed() {
    local dump state
    # Respect Android's explicit force-stop state. Never launch another user/profile blindly.
    if command -v has_timeout >/dev/null 2>&1 && has_timeout; then
        dump=$(run_with_timeout 5 /system/bin/dumpsys package io.minclash.app 6>&- 8>&- 9>&- 2>/dev/null) || dump=
    else
        dump=$(/system/bin/dumpsys package io.minclash.app 6>&- 8>&- 9>&- 2>/dev/null) || dump=
    fi
    state=$(printf '%s\n' "$dump" | awk -v user="$1:" '
        $1 == "User" && $2 == user {
            installed=0; stopped=1
            for (i=3; i<=NF; i++) {
                if ($i == "installed=true") installed=1
                if ($i == "stopped=false") stopped=0
            }
            if (installed && !stopped) print "allowed"
            exit
        }')
    [ "$state" = allowed ]
}

notification_launch() {
    local user=$1
    if command -v has_timeout >/dev/null 2>&1 && has_timeout; then
        run_with_timeout 8 /system/bin/am start-foreground-service \
            --user "$user" -n io.minclash.app/.ProxyNotificationService --ez restore true </dev/null 6>&- 8>&- 9>&- >/dev/null 2>&1
    else
        return 1
    fi
}

notification_due_shell() {
    local now heartbeat_boot heartbeat=0 attempt_boot attempt=0 attempt_file
    [ "$(cat "$DATA/state" 2>/dev/null)" != stopped ] || return 1
    now=$(runtime_now)
    if [ -f "$DATA/notification-heartbeat" ] && read -r heartbeat_boot heartbeat < "$DATA/notification-heartbeat"; then
        case "$heartbeat" in ''|*[!0-9]*) heartbeat=0 ;; esac
        if [ "$heartbeat_boot" = "$BOOT_ID" ] && [ "$((now - heartbeat))" -ge 0 ] &&
           [ "$((now - heartbeat))" -lt 60 ]; then return 1; fi
    fi
    if [ -f "$DATA/notification-attempt" ] && read -r attempt_boot attempt < "$DATA/notification-attempt"; then
        case "$attempt" in ''|*[!0-9]*) attempt=0 ;; esac
        if [ "$attempt_boot" = "$BOOT_ID" ] && [ "$((now - attempt))" -ge 0 ] &&
           [ "$((now - attempt))" -lt 60 ]; then return 1; fi
    fi
    if attempt_file=$(mktemp "$DATA/notification-attempt.XXXXXX" 2>/dev/null); then
        if printf '%s %s\n' "$BOOT_ID" "$now" > "$attempt_file" &&
           mv -f "$attempt_file" "$DATA/notification-attempt"; then
            :
        else
            rm -f "$attempt_file"
        fi
    fi
    return 0
}

sync_notification() {
    local user verdict=fallback
    [ -f "$DATA/notification-on" ] || return 0
    if [ "${resident_active:-0}" = 1 ] && resident_request notification; then verdict=$resident_reply; fi
    case "$verdict" in
        hold) return 0 ;;
        notify) ;;
        *) notification_due_shell || return 0 ;;
    esac
    user=$(notification_user) || return 0
    notification_launch_allowed "$user" || return 0
    [ -f "$DATA/notification-on" ] || return 0
    notification_launch "$user" || :
}

notification_heartbeat() {
    if [ -x "${SUPERVISOR:-}" ] &&
        "$SUPERVISOR" --supervisor heartbeat "$DATA" "$BOOT_ID" "$(runtime_now)" 2>/dev/null; then
        return 0
    fi
    notification_heartbeat_shell
}

notification_heartbeat_shell() {
    local candidate
    candidate=$(mktemp "$DATA/notification-heartbeat.XXXXXX") || return 1
    if ! printf '%s %s\n' "$BOOT_ID" "$(runtime_now)" > "$candidate" ||
       ! mv -f "$candidate" "$DATA/notification-heartbeat"; then
        rm -f "$candidate"
        return 1
    fi
}
