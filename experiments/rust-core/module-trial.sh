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
        exec /system/bin/app_process /system/bin io.minclash.app.ResolverNetwork "$2"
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

rust_trial_routes() {
    local family rules capture=$((FIRST_RULE + 1))
    if [ "${game_compat:-0}" = 1 ]; then capture=$((FIRST_RULE + 2)); fi
    # Checking the link up flag also waits for the core to assign its addresses.
    "$IP" -o link show dev "$IFACE" 2>/dev/null | grep -Eq '<([^>]*,)?UP(,|>)' || return 1
    for family in -4 -6; do
        if [ "$family" = -6 ] && ! has_ipv6_uplink "$1"; then
            # A stale capture route must not take down working IPv4. Retry on the
            # next supervisor pass, without deleting any other route in the table.
            if "$IP" -6 route show table "$TABLE" 2>/dev/null | grep -Eq "^default dev $IFACE( |$)" &&
               ! "$IP" -6 route del default dev "$IFACE" table "$TABLE" 2>/dev/null; then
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
        printf '%s\n' "$rules" | grep -q "^$LAST_RULE:" ||
            "$IP" "$family" rule add pref "$LAST_RULE" nop || return 1
        printf '%s\n' "$rules" | grep -q "^$FIRST_RULE:" ||
            "$IP" "$family" rule add pref "$FIRST_RULE" fwmark 0x1000000/0x1000000 goto "$LAST_RULE" || return 1
        if [ -n "${game_ids:-}" ]; then ensure_game_rules "$family" "$rules" || return 1; fi
        printf '%s\n' "$rules" | grep -q "^$capture:" ||
            "$IP" "$family" rule add pref "$capture" iif lo lookup "$TABLE" || return 1
        if ! "$IP" "$family" route show table "$TABLE" 2>/dev/null | grep -Eq "^default dev $IFACE( |$)"; then
            "$IP" "$family" route replace default dev "$IFACE" table "$TABLE" || return 1
        fi
    done
}
