# Sourced by control.sh. Only Android's active tethering downstreams are intercepted.
HOTSPOT_RETURN=8796
HOTSPOT_LAN=8797
HOTSPOT_TUN=8798
HOTSPOT_FWD=MINCLASH_HOTSPOT
HOTSPOT_DNS=MINCLASH_DNS

# The supervisor and CLI share this lock for settings, ownership, and cleanup.
with_hotspot_lock() {
    local attempts=$1 result=0
    shift
    exec 6>"$DATA/hotspot.lock" || return 1
    if wait_lock_fd 6 "$attempts"; then
        "$@" || result=$?
    else
        result=75
    fi
    exec 6>&-
    return "$result"
}

hotspot_now() { runtime_now; }
hotspot_tables_available() {
    hotspot_iptables -4 -t nat -S PREROUTING >/dev/null 2>&1 &&
        hotspot_iptables -4 -t filter -S FORWARD >/dev/null 2>&1
}
hotspot_filter6_available() { hotspot_iptables -6 -t filter -S FORWARD >/dev/null 2>&1; }
hotspot_commands_available() { [ -x "$IP" ] && [ -x /system/bin/settings ]; }
hotspot_ipv4_uplink() {
    # An empty policy snapshot can mean that only restricted routes exist.
    # Raw route tables must not override the supervisor's decision.
    printf '%s\n' "${1:-}" | grep -q '^-4 '
}

hotspot_preflight() {
    local now
    now=$(hotspot_now)
    if [ "${hotspot_cap_checked:--30}" -ge 0 ] && [ "$((now - hotspot_cap_checked))" -lt 30 ]; then return 0; fi
    hotspot_commands_available || { capability=commands; return 1; }
    hotspot_tables_available || { capability=nat4; return 1; }
    hotspot_filter6_available || { capability=filter6; return 1; }
    hotspot_cap_checked=$now
}

hotspot_counters() { hotspot_firewall counters -; }

hotspot_snapshot_traffic() {
    local now counts
    now=$(hotspot_now)
    [ "$((now - ${hotspot_traffic_checked:--15}))" -ge 15 ] || return 0
    counts=$(hotspot_counters) || return 0
    hotspot_save traffic "$counts" || return 0
    hotspot_traffic_checked=$now
}

hotspot_interfaces() { hotspot_firewall scan -; }

hotspot_native_settings() {
    MINCLASH_TIMEOUT_APPLET="${BB:-/system/bin/toybox}" "$SUPERVISOR" --supervisor hotspot-settings "$1" "$DATA" "$BOOT_ID" "$(hotspot_now)" </dev/null 5>&- 6>&- 8>&- 9>&-
}

hotspot_bpf_ready() {
    bpf_state=$(hotspot_native_settings bpf) || bpf_state=unknown
    [ "$bpf_state" = false ]
}

hotspot_iptables() {
    local command=/system/bin/iptables
    [ "$1" != -6 ] || command=/system/bin/ip6tables
    shift
    "$command" -w 2 "$@"
}

hotspot_android_command() {
    local output result=0
    # cmd passes its stdio FDs to Binder. system_server cannot receive our root-only log FD.
    # Give it pipes for both output descriptors and preserve the command'\''s exit status.
    if [ -x "${1:-}" ] && command -v has_timeout >/dev/null 2>&1 && has_timeout; then
        output=$(run_with_timeout 5 "$@" 6>&- 8>&- 9>&- 2>&1) || result=$?
    else
        output=$("$@" 6>&- 8>&- 9>&- 2>&1) || result=$?
    fi
    printf '%s\n' "$output"
    return "$result"
}
hotspot_settings() { hotspot_android_command /system/bin/settings "$@"; }
hotspot_device_config() { hotspot_android_command /system/bin/device_config "$@"; }
hotspot_has_device_config() { [ -x /system/bin/device_config ]; }
# All writers hold hotspot.lock. Legacy files remain available to older
# runtimes. The app reads a single committed state/reason pair for this boot.
hotspot_publish() {
    local enabled=0 reply
    if [ "${resident_active:-0}" = 1 ] && resident_request hotspot-publish "$1" "$2"; then
        [ "$resident_reply" = published ]
    elif [ -x "${SUPERVISOR:-}" ]; then
        reply=$("$SUPERVISOR" --supervisor hotspot-publish "$DATA" "$BOOT_ID" "$1" "$2" 5>&- 6>&- 8>&- 9>&-) &&
            [ "$reply" = published ]
    else
        # Allow recovery after the native component has been removed.
        [ ! -f "$DATA/hotspot-on" ] || enabled=1
        hotspot_save reason "$2" && hotspot_save state "$1" &&
            hotspot_save report "$BOOT_ID $enabled $1 $2"
    fi
}

hotspot_save() {
    local path="$DATA/hotspot-$1"
    printf '%s\n' "$2" > "$path.new" && mv -f "$path.new" "$path"
}

hotspot_report() {
    local boot= desired= value= reason= enabled=0
    [ ! -f "$DATA/hotspot-on" ] || enabled=1
    if [ -f "$DATA/hotspot-report" ] &&
       read -r boot desired value reason < "$DATA/hotspot-report" &&
       [ "$boot" = "$BOOT_ID" ] && [ "$desired" = "$enabled" ] && [ -n "$reason" ]; then
        :
    else
        value=$(cat "$DATA/hotspot-state" 2>/dev/null) || value=off
        reason=$(cat "$DATA/hotspot-reason" 2>/dev/null) || reason=none
    fi
    case "$value" in
        active|active_ipv4)
            # Stop, crash recovery and cross-boot migration can remove rules
            # independently of the most recent successful poll.
            if [ "$enabled" != 1 ]; then value=off; reason=none
            elif [ "$(cat "$DATA/hotspot-owned" 2>/dev/null)" != "$BOOT_ID" ]; then
                value=waiting; reason=none
            fi ;;
    esac
    printf 'hotspot_enabled=%s\nhotspot_state=%s\nhotspot_reason=%s\n' "$enabled" "$value" "$reason"
}

# Only a valid response may request a repair. Keep cleanup and restoration
# available even when the worker has died and its executable cannot run.
hotspot_plan() {
    local result=
    if [ "${resident_active:-0}" = 1 ] && resident_request hotspot "$1"; then
        result=$resident_reply
    elif [ -x "${SUPERVISOR:-}" ]; then
        result=$("$SUPERVISOR" --supervisor hotspot-plan "$1" 5>&- 6>&- 8>&- 9>&-) || result=
    fi
    if [ -z "$result" ]; then
        case "$1" in
            disabled) result='restore off none' ;;
            commands|nat4|filter6) result="clean unsupported $1" ;;
            offline|empty|offload|unknown|accelerated|setup_failed) result='clean error setup' ;;
            restore_failed) result='keep error offload' ;;
            *) result='keep error setup' ;;
        esac
    fi
    read -r step target cause <<EOF
$result
EOF
}

hotspot_transition() {
    local event=$1 interfaces=${2:-} step target cause installed
    hotspot_plan "$event" || return 1
    case "$step" in
        repair|clean|restore)
            if ! clean_hotspot; then
                hotspot_plan cleanup_failed
            elif [ "$step" = restore ]; then
                restore_hotspot_offload || hotspot_plan restore_failed
            elif [ "$step" = repair ]; then
                [ "$event" = changed ] && [ -n "$interfaces" ] || return 1
                # A new ownership marker alone must never revive an old active report.
                hotspot_publish waiting none || return 1
                if prepare_hotspot "$interfaces"; then
                    hotspot_transition "$installed"
                    return $?
                fi
                hotspot_plan setup_failed
                clean_hotspot || hotspot_plan cleanup_failed
            fi ;;
        keep) ;;
        *) return 1 ;;
    esac
    if [ "$target" = error ] && [ "$(cat "$DATA/hotspot-state" 2>/dev/null)" != error ]; then
        log 'Hotspot proxy unavailable. Check tethering and firewall support.'
    fi
    hotspot_publish "$target" "$cause" || return 1
    case "$target" in
        active|active_ipv4) hotspot_snapshot_traffic ;;
        error) return 1 ;;
    esac
    return 0
}

hotspot_firewall() {
    [ "$IP" = /system/bin/ip ] && [ "$IFACE:$TABLE" = minclash0:20882 ] || return 1
    "$SUPERVISOR" --supervisor hotspot-firewall "$1" "$DATA" "$BOOT_ID" "$2" </dev/null 5>&- 6>&- 8>&- 9>&-
}

# Recovery only: if the executable is missing, allow hotspot-off to undo
# this boot's existing setup. Never replay a failed native transaction.
hotspot_delete_all() {
    local tries=0
    while [ "$tries" -lt 8 ] && "$@" 2>/dev/null; do tries=$((tries + 1)); done
    return 0
}

hotspot_emergency_cleanup() {
    local family dev rules spec failed=0 mode
    mode=$(cat "$DATA/hotspot-ipv6-mode" 2>/dev/null) || mode=
    for family in -4 -6; do
        for spec in "nat PREROUTING $HOTSPOT_DNS" "filter FORWARD $HOTSPOT_FWD"; do
            set -- $spec
            case "$family:$1:$mode" in -6:nat:ipv4|-6:nat:pending-ipv4) continue ;; esac
            if ! hotspot_iptables "$family" -t "$1" -S >/dev/null 2>&1; then
                [ "$family:$1:$mode" = "-6:nat:" ] || failed=1
                continue
            fi
            hotspot_delete_all hotspot_iptables "$family" -t "$1" -D "$2" -j "$3"
            if hotspot_iptables "$family" -t "$1" -S "$3" >/dev/null 2>&1; then
                hotspot_iptables "$family" -t "$1" -F "$3" &&
                    hotspot_iptables "$family" -t "$1" -X "$3" || failed=1
            fi
        done
        if [ -f "$DATA/hotspot-interfaces" ]; then
            while IFS= read -r dev; do
                [ -n "$dev" ] || continue
                hotspot_delete_all policy_rule "$family" rule del pref "$HOTSPOT_TUN" iif "$dev" lookup "$TABLE"
                hotspot_delete_all policy_rule "$family" rule del pref "$HOTSPOT_LAN" iif "$dev" lookup 97
            done < "$DATA/hotspot-interfaces"
        fi
        hotspot_delete_all policy_rule "$family" rule del pref "$HOTSPOT_RETURN" iif "$IFACE" lookup 97
        rules=$("$IP" "$family" rule show) || return 1
        if printf '%s\n' "$rules" | grep -Eq "^($HOTSPOT_RETURN|$HOTSPOT_LAN|$HOTSPOT_TUN):"; then failed=1; fi
    done
    [ "$failed" = 0 ]
}

# Fail-closed rules for tethered clients. Core exit, uplink loss and takeover
# cleanup never remove them. Only hotspot-off or hotspot-guard-off may.
hotspot_guard_emergency() {
    local family spec failed=0
    for family in -4 -6; do
        for spec in 'FORWARD MINCLASH_GUARD_FWD' 'INPUT MINCLASH_GUARD_IN'; do
            set -- $spec
            hotspot_iptables "$family" -t filter -S >/dev/null 2>&1 || { failed=1; continue; }
            hotspot_delete_all hotspot_iptables "$family" -t filter -D "$1" -j "$2"
            if hotspot_iptables "$family" -t filter -S "$2" >/dev/null 2>&1; then
                hotspot_iptables "$family" -t filter -F "$2" &&
                    hotspot_iptables "$family" -t filter -X "$2" || failed=1
            fi
        done
    done
    [ "$failed" = 0 ]
}

unguard_hotspot() {
    hotspot_guard_checked=-15
    hotspot_guard_list=
    # Both records are written before the first rule, so no record means no rules.
    [ -f "$DATA/hotspot-guard-state" ] || [ -f "$DATA/hotspot-guard-interfaces" ] || return 0
    if [ -x "${SUPERVISOR:-}" ]; then
        hotspot_firewall unguard - >/dev/null
    else
        hotspot_guard_emergency && rm -f "$DATA/hotspot-guard-state" "$DATA/hotspot-guard-interfaces"
    fi
}

# Names seen once stay guarded while tethering is closed or the core is down.
# Recheck every 15 seconds, or at once for downstreams not covered yet.
guard_hotspot() {
    local list=${1:--} now previous=
    guard_state=off
    if [ ! -f "$DATA/hotspot-on" ] || [ ! -f "$DATA/hotspot-guard-on" ]; then
        unguard_hotspot
        return
    fi
    now=$(hotspot_now)
    if [ "$((now - ${hotspot_guard_checked:--15}))" -lt 15 ] &&
       { [ "$list" = - ] || [ "$list" = "${hotspot_guard_list:-}" ]; }; then return 0; fi
    if [ -f "$DATA/hotspot-guard-state" ]; then read -r _ previous < "$DATA/hotspot-guard-state" || :; fi
    if ! guard_state=$(hotspot_firewall guard "$list"); then
        guard_state=error
        hotspot_save guard-state "$BOOT_ID error" || :
    fi
    hotspot_guard_checked=$now
    [ "$list" = - ] || hotspot_guard_list=$list
    case "$guard_state" in
        ready|waiting) return 0 ;;
        *)
            [ "$guard_state" = "$previous" ] || log 'Hotspot blocking is incomplete. Clients may bypass MinClash.'
            return 1 ;;
    esac
}

guard_hotspot_now() {
    local interfaces
    interfaces=$(hotspot_interfaces) || interfaces=
    hotspot_guard_checked=-15
    guard_hotspot "${interfaces:--}"
}

set_hotspot_guard() {
    local guard_state=off
    if [ "$1" = on ]; then
        [ -x "${SUPERVISOR:-}" ] || fail 'Hotspot blocking requires the native component.'
        touch "$DATA/hotspot-guard-on" || fail 'Cannot save hotspot blocking.'
        guard_hotspot_now || :
        # One protected family is kept and reported. Do not claim protection without any.
        if [ "$guard_state" = error ]; then
            rm -f "$DATA/hotspot-guard-on"
            unguard_hotspot || :
            fail 'Cannot install hotspot blocking rules.'
        fi
    else
        rm -f "$DATA/hotspot-guard-on" || fail 'Cannot save hotspot blocking.'
        unguard_hotspot || fail 'Could not remove hotspot blocking rules.'
    fi
}

hotspot_guard_report() {
    local boot= value=off enabled=0
    if [ -f "$DATA/hotspot-guard-on" ]; then
        enabled=1
        if [ -f "$DATA/hotspot-on" ]; then
            value=waiting
            if [ -f "$DATA/hotspot-guard-state" ] && read -r boot value < "$DATA/hotspot-guard-state" &&
               [ "$boot" = "$BOOT_ID" ]; then
                case "$value" in ready|waiting|partial|error) ;; *) value=error ;; esac
            else
                value=waiting
            fi
        fi
    fi
    printf 'hotspot_guard=%s\nhotspot_guard_state=%s\n' "$enabled" "$value"
}

clean_hotspot() {
    [ -f "$DATA/hotspot-owned" ] || return 0
    if [ -x "${SUPERVISOR:-}" ]; then
        hotspot_firewall clean - >/dev/null || return 1
    else
        if [ "$(cat "$DATA/hotspot-owned")" = "$BOOT_ID" ]; then
            hotspot_emergency_cleanup || return 1
        fi
        rm -f "$DATA/hotspot-owned" || return 1
        rm -f "$DATA/hotspot-interfaces" "$DATA/hotspot-ipv6-mode" "$DATA/hotspot-traffic" || return 1
    fi
    hotspot_traffic_checked=-15
}

prepare_hotspot() {
    installed=$(hotspot_firewall install "$1") || return 1
    case "$installed" in full|ipv4) return 0 ;; *) return 1 ;; esac
}

sync_hotspot() {
    local bpf_state interfaces uplink=${1:-} capability=commands mode= guard_state
    guard_hotspot || :
    if [ ! -f "$DATA/hotspot-on" ]; then
        hotspot_transition disabled
    elif ! hotspot_preflight; then
        hotspot_transition "$capability"
    elif ! hotspot_ipv4_uplink "$uplink"; then
        hotspot_transition offline
    elif ! hotspot_ensure_offload; then
        hotspot_transition offload
    elif [ "$bpf_state" != false ]; then
        if [ "$bpf_state" = unknown ]; then
            hotspot_transition unknown
        else
            hotspot_transition accelerated
        fi
    elif ! interfaces=$(hotspot_interfaces); then
        hotspot_transition probe_failed
    elif [ -z "$interfaces" ]; then
        hotspot_transition empty
    else
        guard_hotspot "$interfaces" || :
        mode=$(hotspot_firewall ready "$interfaces") || mode=probe_failed
        hotspot_transition "$mode" "$interfaces"
    fi
}

sync_hotspot_status() {
    sync_hotspot "${1:-}" || return 0
}

hotspot_ensure_offload() {
    bpf_state=$(hotspot_native_settings poll) || return 1
}

hotspot_offload() { hotspot_native_settings apply >/dev/null; }

restore_hotspot_offload() {
    local hardware bpf=null current_hardware current_bpf
    [ -f "$DATA/hotspot-offload" ] || return 0
    if [ -x "${SUPERVISOR:-}" ]; then
        hotspot_native_settings restore >/dev/null
        return $?
    fi
    # Emergency recovery if the native component has been removed.
    { read -r hardware || return 1; read -r bpf || bpf=null; } < "$DATA/hotspot-offload"
    [ -n "$hardware" ] || hardware=null
    [ -n "$bpf" ] || bpf=null
    # Do not overwrite a later user/system change.
    current_hardware=$(hotspot_settings get global tether_offload_disabled) || return 1
    if [ "$current_hardware" = 1 ]; then
        if [ "$hardware" = null ]; then
            hotspot_settings delete global tether_offload_disabled || return 1
        else
            hotspot_settings put global tether_offload_disabled "$hardware" || return 1
        fi
    fi
    if hotspot_has_device_config; then
        current_bpf=$(hotspot_device_config get connectivity override_tether_enable_bpf_offload) || return 1
        if [ "$current_bpf" = false ]; then
            if [ "$bpf" = null ]; then
                hotspot_device_config delete connectivity override_tether_enable_bpf_offload || return 1
            else
                hotspot_device_config put connectivity override_tether_enable_bpf_offload "$bpf" || return 1
            fi
        fi
    fi
    rm -f "$DATA/hotspot-offload"
}

# Independent sharing: a second core with its own supervisor and records in
# $DATA/share. Both modes use the same chains and priorities, so only one may
# be on. Everything below is a no-op until share-on has been used.
share_native() {
    MINCLASH_TIMEOUT_APPLET="${BB:-/system/bin/toybox}" "$SUPERVISOR" --supervisor share "$@" </dev/null 5>&- 6>&- 8>&- 9>&-
}

share_in_use() {
    [ -e "$DATA/share/on" ] || [ -e "$DATA/share/daemon.pid" ] ||
        [ -e "$DATA/share/hotspot-owned" ] || [ -e "$DATA/share/hotspot-guard-state" ]
}

# File and seconds. Checks with the core and the constants of the share.
share_check_profile() (
    home="$DATA/share/rust-trial"
    mkdir -p "$home" && chmod 700 "$DATA/share" "$home" || exit 1
    # Copied, not linked: each core updates its own files.
    for file in "$DATA"/rust-trial/*.mmdb "$DATA"/rust-trial/*.metadb "$DATA"/rust-trial/*.dat; do
        [ ! -f "$file" ] || [ -e "$home/${file##*/}" ] || cp "$file" "$home/" || :
    done
    # Phone-only settings. The share core refuses to run with them.
    unset MINCLASH_PROTECTION_FILE MINCLASH_GAME_COMPAT MINCLASH_WEBRTC_APPS
    unset MINCLASH_DNS_DIR MINCLASH_DNS_HELPER MINCLASH_TCP_KEEPALIVE
    export MINCLASH_INSTANCE=share MINCLASH_MODULE_TRIAL=1 LD_LIBRARY_PATH="$MODDIR/bin"
    has_timeout && run_with_timeout "$2" "$MODDIR/bin/meow" -t -d "$home" -f "$1" 2>&1 7>&- 9>&-
)

share_install_profile() {
    local home="$DATA/share/rust-trial"
    cp "$DATA/share/config.yaml" "$home/profile.new" && chmod 600 "$home/profile.new" &&
        mv -f "$home/profile.new" "$home/profile.yaml"
}

# Length and profile on stdin. Until the new profile has passed, the saved one
# stays and a running share is not touched.
share_import() {
    local expected candidate result=0
    enabled || fail '请先在 Root 管理器中启用 MinClash 并取消卸载。'
    [ -x "$MODDIR/bin/meow" ] && [ -x "${SUPERVISOR:-}" ] || fail '当前模块不支持独立网络共享。'
    read -r expected || fail 'No profile length was received.'
    case "$expected" in ''|*[!0-9]*) fail 'Invalid profile length.' ;; esac
    [ "$expected" -gt 0 ] && [ "$expected" -le "$LIMIT" ] || fail 'Profile must be 1 byte to 2 MiB.'
    mkdir -p "$DATA/share" && chmod 700 "$DATA/share" && exec 7>"$DATA/share/import.lock" ||
        fail 'Cannot create temporary profile.'
    lock_fd 7 || fail '另一份共享配置正在校验，请稍后重试。'
    rm -f "$DATA"/share/import.?????? "$DATA"/share/import.??????.log
    candidate=$(mktemp "$DATA/share/import.XXXXXX") || fail 'Cannot create temporary profile.'
    trap 'rm -f "$candidate" "$candidate.log"' EXIT TERM INT
    head -c "$((LIMIT + 1))" > "$candidate" || fail 'Could not read profile.'
    [ "$(wc -c < "$candidate")" -eq "$expected" ] || fail 'Profile transfer was incomplete or oversized.'
    has_timeout || fail 'MINCLASH_PROFILE_NO_TIMEOUT'
    # Appended at once, so that the App can quote this check and not the core.
    share_check_profile "$candidate" 120 > "$candidate.log" || result=$?
    tail -c 12000 "$candidate.log" >> "$DATA/share/core.log"
    case "$result" in
        0) ;;
        124|137) fail 'MINCLASH_PROFILE_TIMEOUT' ;;
        *) fail 'MINCLASH_PROFILE_REJECTED' ;;
    esac
    exec 9>"$DATA/action.lock" && wait_lock_fd 9 20 || fail '另一项模块操作仍在进行，配置未更改，请稍后重试。'
    mv -f "$candidate" "$DATA/share/config.yaml" || fail 'Could not save profile.'
    # The trap runs after this function, where the local name is gone.
    rm -f "$candidate.log"
    trap - EXIT TERM INT
    [ ! -f "$DATA/share/on" ] ||
        { share_install_profile && share_native reload "$DATA" "$BOOT_ID" >/dev/null; } ||
        fail '新配置已保存，但共享内核未能换用。请关闭独立网络共享后重新开启。'
}

share_start() {
    local reply='refused protection'
    protection_command check-hotspot >/dev/null 2>&1 && reply=$(share_native start "$MODDIR" "$DATA" "$BOOT_ID" || echo failed)
    case "$reply" in
        started|running) return 0 ;;
        'refused hotspot') share_error='请先关闭热点共享代理，再开启独立网络共享。' ;;
        'refused protection') share_error='请先关闭应用防泄漏保护，再开启独立网络共享。' ;;
        'refused offload') share_error='无法关闭系统的热点硬件加速，独立网络共享未开启。' ;;
        *) share_error='无法启动独立网络共享，请查看日志。' ;;
    esac
    return 1
}

share_on() {
    local share_error=
    [ -x "$MODDIR/bin/meow" ] && [ -x "${SUPERVISOR:-}" ] || fail '当前模块不支持独立网络共享。'
    [ ! -f "$DATA/hotspot-on" ] || fail '请先关闭热点共享代理，再开启独立网络共享。'
    protection_command check-hotspot >/dev/null 2>&1 || fail '请先关闭应用防泄漏保护，再开启独立网络共享。'
    hotspot_preflight || fail 'This device is missing the firewall or system commands required for hotspot sharing.'
    if [ ! -f "$DATA/share/on" ]; then
        [ -s "$DATA/share/config.yaml" ] || fail '请先为独立网络共享准备配置。'
        share_check_profile "$DATA/share/config.yaml" 30 >> "$DATA/share/core.log" && share_install_profile ||
            fail '独立网络共享的配置未通过校验，请查看日志。'
        # A failed earlier restore would leave two records of the same settings.
        with_hotspot_lock 20 restore_hotspot_offload || fail '热点硬件加速设置尚未恢复，请先关闭一次热点共享代理。'
    fi
    share_start || fail "$share_error"
}

# After a boot, a crash of both share processes or a component switch. The
# phone must start whatever happens here.
share_resume() {
    local share_error=
    [ -f "$DATA/share/on" ] || return 0
    share_start || log "Independent sharing was not resumed: $share_error"
}

# An online switch stops the old component before it starts the new one. A
# component without this feature could never control a share that kept running.
# The user's own stop leaves a stop request and must not touch the share.
share_pause_for_update() {
    [ -f "$DATA/share/on" ] && [ ! -e "$DATA/runtime/stop-request" ] &&
        grep -Eq '^phase=(switching|verifying)$' "$DATA/runtime/state" 2>/dev/null || return 0
    share_native pause "$DATA" "$BOOT_ID" >/dev/null || log 'Independent sharing was not paused for the update.'
}

share_off() {
    [ -d "$DATA/share" ] || return 0
    if [ -x "${SUPERVISOR:-}" ]; then
        [ "$(share_native stop "$DATA" "$BOOT_ID")" = off ]
        return
    fi
    share_emergency_off
}

# Recovery after the native component has been removed. A running supervisor
# still cleans up by itself, the rest covers a supervisor that is gone.
share_emergency_off() (
    rm -f "$DATA/share/on" || exit 1
    DATA=$DATA/share IFACE=minclash1 TABLE=20883 SUPERVISOR=
    SOCKET=$DATA/control.sock PROFILE= CORE=
    if pid=$(read_pid daemon); then
        kill -TERM "$pid" 2>/dev/null || :
        count=0
        while [ "$(read_pid daemon)" = "$pid" ] && [ "$count" -lt 150 ]; do sleep 0.1; count=$((count + 1)); done
    fi
    clean_hotspot && stop_core || exit 1
    for family in -4 -6; do
        "$IP" "$family" route del unreachable default metric 9999 table "$TABLE" 2>/dev/null || :
    done
    unguard_hotspot && restore_hotspot_offload && rm -f "$DATA/daemon.pid" "$DATA/status"
)

set_share_guard() {
    local reply
    reply=$(share_native guard "$1" "$DATA" "$BOOT_ID") || reply=error
    case "$1:$reply" in *:error|on:unknown) fail '阻断开关已保存，但规则未能完整生效，请查看日志。' ;; esac
}

share_report() {
    [ -x "$MODDIR/bin/meow" ] && [ -x "${SUPERVISOR:-}" ] || return 0
    echo share=1
    if [ -s "$DATA/share/config.yaml" ]; then echo share_profile=1; else echo share_profile=0; fi
    if [ -e "$DATA/share/guard-off" ]; then echo share_blocking=0; else echo share_blocking=1; fi
    if share_in_use; then
        share_native status "$DATA" "$BOOT_ID" || printf 'share_enabled=1\nshare_state=error\nshare_reason=session\n'
    else
        printf 'share_enabled=0\nshare_state=off\n'
    fi
}

set_hotspot() {
    local capability=commands existing=0 bpf_state=unknown guard_state result=0
    if [ "$1" = on ]; then
        ! share_in_use || fail '请先关闭独立网络共享，再开启热点共享代理。'
        hotspot_preflight || fail 'This device is missing the firewall or system commands required for hotspot sharing.'
        [ ! -f "$DATA/hotspot-on" ] || existing=1
        if ! hotspot_offload; then
            [ "$existing" = 1 ] || restore_hotspot_offload || :
            fail 'Cannot disable tethering acceleration.'
        fi
        if ! touch "$DATA/hotspot-on"; then
            if [ "$existing" = 0 ]; then
                rm -f "$DATA/hotspot-offload-applied"
                restore_hotspot_offload || :
            fi
            fail 'Cannot save hotspot setting.'
        fi
        guard_hotspot_now || :
        if hotspot_bpf_ready; then
            hotspot_transition enabled || fail 'Cannot save hotspot status.'
        elif [ "$bpf_state" = unknown ]; then
            hotspot_transition enable_unknown || fail 'Cannot save hotspot status.'
        else
            hotspot_transition enable_accelerated || fail 'Cannot save hotspot status.'
        fi
    else
        rm -f "$DATA/hotspot-on" "$DATA/hotspot-bpf-check" "$DATA/hotspot-offload-checked" "$DATA/hotspot-offload-applied" ||
            fail 'Cannot disable hotspot sharing.'
        # Always try both. A failed takeover cleanup must not leave clients blocked.
        hotspot_transition disabled || result=1
        unguard_hotspot || result=1
        [ "$result" = 0 ] || fail 'Could not remove hotspot rules or restore tethering acceleration.'
    fi
}
