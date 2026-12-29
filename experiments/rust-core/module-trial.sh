#!/system/bin/sh
# Packaged as rust-trial.sh in modules that include the Rust core.
if [ "${0##*/}" = rust-trial.sh ]; then
    MODDIR=${0%/*}
    if [ "$1" = --resolver-network ]; then
        [ -n "$3" ] && [ "$3" = "$MINCLASH_DNS_DIR" ] || exit 1
        umask 077
        dex="$3/resolver.dex"
        printf '%s' '@RESOLVER_DEX@' | base64 -d > "$dex.$$" &&
            chmod 400 "$dex.$$" && mv -f "$dex.$$" "$dex" || exit 1
        export CLASSPATH="$dex:/apex/com.android.tethering/javalib/service-connectivity.jar:/system/framework/services.jar"
        exec /system/bin/app_process /system/bin io.minclash.app.ResolverNetwork "$2" "$4" "$3"
    fi
    export MINCLASH_DNS_HELPER="$0"
    export MINCLASH_MODULE_TRIAL=1
    export LD_LIBRARY_PATH="$MODDIR/bin"
    exec "$MODDIR/bin/meow" "$@"
fi

rust_trial_active() {
    [ "$(read_pid daemon backend)" = rust ]
}

rust_trial_allowed() {
    [ -x "$MODDIR/bin/meow" ] && [ -r "$MODDIR/bin/libc++_shared.so" ]
}

rust_stage_profile() {
    mkdir -p "$DATA/rust-trial" && cp "$PROFILE" "$DATA/rust-trial/profile.yaml"
}

rust_prepare_profile() {
    rust_stage_profile && has_timeout && run_with_timeout 30 "$MODDIR/rust-trial.sh" -t \
            -d "$DATA/rust-trial" -f "$DATA/rust-trial/profile.yaml" >> "$LOG" 2>&1 9>&-
}

rust_refresh_profile() (
    # Wait for any live reload to finish committing config.yaml before the replacement core reads it.
    exec 9>"$DATA/action.lock" && wait_lock_fd 9 20 && rust_stage_profile
)

rust_default_route() {
    local result op=$2
    if [ "$IP" = /system/bin/ip ] && [ "$IFACE" = minclash0 ] && [ "$TABLE" = 20882 ] &&
       [ -x "${SUPERVISOR:-}" ]; then
        result=$("$SUPERVISOR" --supervisor tun-route "$1" "$op" "$IFACE" "$TABLE" 5>&- 8>&-) || return 1
        case "$result" in
            applied) return 0 ;;
            unsupported) ;;
            *) return 1 ;;
        esac
    elif [ "$op" = add ] && [ "$IP" != /system/bin/ip ]; then
        op=replace
    fi
    "$IP" "$1" route "$op" default dev "$IFACE" table "$TABLE"
}

rust_trial_routes() {
    local family rules route_plan game_plan batch_reply capture=$((FIRST_RULE + 1)) mode=4
    if [ "${game_compat:-0}" = 1 ]; then capture=$((FIRST_RULE + 2)); fi
    # A burst of Android notifications can repeat the same partial view.
    # Keep existing capture until a normal health pass, without sleeping
    # or postponing setup. runtime_now truncates uptime to whole seconds.
    if [ -z "$1" ]; then
        mode=offline
        RUST_V6_RECOVERY=offline
    elif has_ipv6_uplink "$1"; then
        mode=46
        RUST_V6_RECOVERY=
    else
        case "$1" in
            '-4 wlan'*)
                if [ -n "${RUST_V6_RECOVERY:-}" ]; then
                    local now
                    now=$(runtime_now) || return 1
                    if [ "$RUST_V6_RECOVERY" = offline ]; then
                        RUST_V6_RECOVERY=$((now + 2))
                    fi
                    if [ "$now" -lt "$RUST_V6_RECOVERY" ]; then
                        mode=offline
                    else
                        RUST_V6_RECOVERY=
                    fi
                fi ;;
            *) RUST_V6_RECOVERY= ;;
        esac
    fi
    if [ "${route_journal:-0}" = 1 ]; then
        local routing_reply
        routing_native sync "$DATA" "$BOOT_ID" "${game_ids:-}" "$mode" "$capture" || return 1
        case "$routing_reply" in
            applied) RUST_V6_CLEANUP_PENDING=0; return 0 ;;
            pending)
                if [ "${RUST_V6_CLEANUP_PENDING:-0}" = 0 ]; then
                    log 'Could not remove the inactive IPv6 TUN route. Retrying during normal health checks.'
                fi
                RUST_V6_CLEANUP_PENDING=1
                return 0 ;;
        esac
    fi
    # Checking the link up flag also waits for the core to assign its addresses.
    "$IP" -o link show dev "$IFACE" 2>/dev/null | grep -Eq '<([^>]*,)?UP(,|>)' || return 1
    for family in -4 -6; do
        # Preserve existing capture during a complete outage. Android can
        # query an IPv6 resolver before the next uplink snapshot arrives.
        if [ "$family" = -6 ] && [ "$mode" = offline ]; then
            RUST_V6_CLEANUP_PENDING=0
            continue
        fi
        if [ "$family" = -6 ] && [ "$mode" = 4 ]; then
            # A stale capture route must not take down working IPv4. Retry on the
            # next supervisor pass, without deleting any other route in the table.
            if "$IP" -6 route show table "$TABLE" 2>/dev/null | grep -Eq "^default dev $IFACE( |$)" &&
               ! rust_default_route -6 del 2>/dev/null; then
                if [ "${RUST_V6_CLEANUP_PENDING:-0}" = 0 ]; then
                    log 'Could not remove the inactive IPv6 TUN route. Retrying during normal health checks.'
                fi
                RUST_V6_CLEANUP_PENDING=1
            else
                RUST_V6_CLEANUP_PENDING=0
            fi
            continue
        fi
        if [ "$family" = -6 ]; then RUST_V6_CLEANUP_PENDING=0; fi
        rules=$("$IP" "$family" rule show) || return 1
        # Preserve the write order. A set bit requests last, bypass, capture.
        route_plan= game_plan=
        if [ -x "${SUPERVISOR:-}" ]; then
            route_plan=$(printf '%s\n' "$rules" | "$SUPERVISOR" --supervisor missing-rules \
                "$LAST_RULE" "$FIRST_RULE" "$capture" "${game_ids:-}" 5>&- 8>&-) || route_plan=
        fi
        case "$route_plan" in
            [01][01][01]:*) game_plan=${route_plan#*:}; route_plan=${route_plan%%:*} ;;
            [01][01][01]) ;;
            *)
                route_plan=000
                printf '%s\n' "$rules" | grep -q "^$LAST_RULE:" || route_plan=100
                printf '%s\n' "$rules" | grep -q "^$FIRST_RULE:" || route_plan="${route_plan%??}10"
                printf '%s\n' "$rules" | grep -q "^$capture:" || route_plan="${route_plan%?}1" ;;
        esac
        if [ "$route_plan" != 000 ] && [ "${route_journal:-0}" = 1 ]; then
            record_tun_rules "$family" "$route_plan" "$capture" || return 1
        fi
        batch_reply=unsupported
        case "$game_plan" in *[!01]*) return 1 ;; esac
        case "$route_plan$game_plan" in
            *1*)
                if [ -z "${game_ids:-}" ] || [ -n "$game_plan" ]; then
                    policy_batch repair "$family" "$route_plan" "$capture" "${game_ids:-}" "$game_plan" || return 1
                fi ;;
        esac
        if [ "$batch_reply" != applied ]; then
            case "$route_plan" in 1??)
                policy_rule "$family" rule add pref "$LAST_RULE" nop || return 1 ;;
            esac
            case "$route_plan" in ?1?)
                policy_rule "$family" rule add pref "$FIRST_RULE" fwmark 0x1000000/0x1000000 goto "$LAST_RULE" || return 1 ;;
            esac
            if [ -n "${game_ids:-}" ]; then ensure_game_rules "$family" "$rules" "$game_plan" || return 1; fi
            case "$route_plan" in ??1)
                policy_rule "$family" rule add pref "$capture" iif lo lookup "$TABLE" || return 1 ;;
            esac
        fi
        if ! "$IP" "$family" route show table "$TABLE" 2>/dev/null | grep -Eq "^default dev $IFACE( |$)"; then
            rust_default_route "$family" add || return 1
        fi
    done
}
