# Shared supervisor helpers. No Android service calls may inherit the root-only log FD.
runtime_now() { local value rest; read -r value rest < /proc/uptime; printf '%s\n' "${value%%.*}"; }

has_ipv6_uplink() {
    printf '%s\n' "$1" | grep -q '^-6 '
}

tun_ready_for_uplink() {
    tun_ready && { ! has_ipv6_uplink "$1" || tun6_ready; }
}

ensure_tun_routes() {
    if [ "$1" = rust ]; then rust_trial_routes "$2" || return 1; fi
    tun_ready_for_uplink "$2"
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

wait_retry_uplink() {
    local remaining="$1" previous="$2" next deadline
    deadline=$(( $(runtime_now) + remaining ))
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

sync_notification() {
    local now heartbeat_boot heartbeat=0 attempt_boot attempt=0 user attempt_file
    [ -f "$DATA/notification-on" ] || return 0
    [ "$(cat "$DATA/state" 2>/dev/null)" != stopped ] || return 0
    now=$(runtime_now)
    if [ -f "$DATA/notification-heartbeat" ] && read -r heartbeat_boot heartbeat < "$DATA/notification-heartbeat"; then
        case "$heartbeat" in ''|*[!0-9]*) heartbeat=0 ;; esac
        if [ "$heartbeat_boot" = "$BOOT_ID" ] && [ "$((now - heartbeat))" -ge 0 ] &&
           [ "$((now - heartbeat))" -lt 60 ]; then return 0; fi
    fi
    if [ -f "$DATA/notification-attempt" ] && read -r attempt_boot attempt < "$DATA/notification-attempt"; then
        case "$attempt" in ''|*[!0-9]*) attempt=0 ;; esac
        if [ "$attempt_boot" = "$BOOT_ID" ] && [ "$((now - attempt))" -ge 0 ] &&
           [ "$((now - attempt))" -lt 60 ]; then return 0; fi
    fi
    if attempt_file=$(mktemp "$DATA/notification-attempt.XXXXXX" 2>/dev/null); then
        if printf '%s %s\n' "$BOOT_ID" "$now" > "$attempt_file" &&
           mv -f "$attempt_file" "$DATA/notification-attempt"; then
            :
        else
            rm -f "$attempt_file"
        fi
    fi
    user=$(notification_user) || return 0
    notification_launch_allowed "$user" || return 0
    notification_launch "$user" || :
}

notification_heartbeat() {
    local candidate
    candidate=$(mktemp "$DATA/notification-heartbeat.XXXXXX") || return 1
    if ! printf '%s %s\n' "$BOOT_ID" "$(runtime_now)" > "$candidate" ||
       ! mv -f "$candidate" "$DATA/notification-heartbeat"; then
        rm -f "$candidate"
        return 1
    fi
}
