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
    [ "$(cat "$DATA/state" 2>/dev/null)" != "$1" ] || return 0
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
    "$IP" "$1" rule "$2" pref "$FORWARD_RULE" not iif lo goto "$LAST_RULE"
}

tether_dns_rule() {
    # Android's dns_tether daemon must return real answers for native tethering.
    # Sharing mode captures client DNS in PREROUTING before it reaches this daemon.
    "$IP" "$1" rule "$2" pref "$TETHER_DNS_RULE" iif lo uidrange 1052-1052 goto "$LAST_RULE"
}

prepare_tether_dns() {
    printf '%s\n' "$BOOT_ID" > "$DATA/tether-dns-owned" &&
        tether_dns_rule -4 add && tether_dns_rule -6 add
}

clean_tether_dns() {
    local family rules tries
    [ -f "$DATA/tether-dns-owned" ] || return 0
    if [ "$(cat "$DATA/tether-dns-owned")" = "$BOOT_ID" ]; then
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
    printf '%s\n' "$BOOT_ID" > "$DATA/forwarding-owned" &&
        forwarding_rule -4 add && forwarding_rule -6 add
}

clean_forwarding() {
    local family rules tries
    [ -f "$DATA/forwarding-owned" ] || return 0
    if [ "$(cat "$DATA/forwarding-owned")" = "$BOOT_ID" ]; then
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

clean_routes() {
    local family priority rules
    with_hotspot_lock 20 clean_hotspot || return 1
    clean_tether_dns || return 1
    clean_forwarding || return 1
    [ -f "$DATA/routes-owned" ] || return 0
    if [ "$(cat "$DATA/routes-owned")" = "$BOOT_ID" ]; then
        for family in -4 -6; do
            rules=$("$IP" "$family" rule show) || return 1
            for priority in $(printf '%s\n' "$rules" | owned_priorities); do
                "$IP" "$family" rule del pref "$priority" 2>/dev/null || :
            done
            rules=$("$IP" "$family" rule show) || return 1
            [ -z "$(printf '%s\n' "$rules" | owned_priorities)" ] || return 1
        done
    fi
    rm -f "$DATA/routes-owned"
}

check_routes() {
    local family rules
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
    local pid count=0
    rm -f "$DATA/controller-ready"
    pid=$(read_pid core) || { rm -f "$DATA/core.pid" "$SOCKET" "$DATA/protection-core"; return; }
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
    "$IP" link show dev "$IFACE" >/dev/null 2>&1 &&
        "$IP" -4 route show table "$TABLE" 2>/dev/null | grep -Eq " dev $IFACE( |$)" &&
        "$IP" -4 rule show | grep -Eq " lookup $TABLE( |$)"
}

tun6_ready() {
    "$IP" -6 route show table "$TABLE" 2>/dev/null | grep -Eq " dev $IFACE( |$)" &&
        "$IP" -6 rule show | grep -Eq " lookup $TABLE( |$)"
}

uplink_routes() {
    local family
    for family in -4 -6; do
        "$IP" "$family" route show table all 2>/dev/null |
            awk -v family="$family" -v tun="$IFACE" '
                $1 == "default" {
                    dev = ""; via = ""; table = ""; down = 0
                    for (i = 2; i <= NF; i++) {
                        if ($i == "dev") dev = $(i+1)
                        if ($i == "via") via = $(i+1)
                        if ($i == "table") table = $(i+1)
                        if ($i == "linkdown") down = 1
                    }
                    if (!down && dev != "" && dev != tun && dev != "lo" && dev !~ /^dummy/)
                        print family, dev, (via == "" ? "-" : via), (table == "" ? "main" : table)
                }
            '
    done | sort -u
}

uplink_snapshot() {
    local routes family snapshot ipv4
    routes=$(uplink_routes)
    [ -n "$routes" ] || return 0
    # Android can switch the default lookup rule while both physical route tables stay installed.
    # A live IPv4 policy anchors IPv6 fallback only when Android supplies no IPv6 policy.
    ipv4=
    for family in -4 -6; do
        snapshot=$("$IP" "$family" rule show 2>/dev/null |
            ROUTES="$routes" IPV4="$ipv4" awk -v family="$family" -v tun_table="$TABLE" -v tun="$IFACE" '
                BEGIN {
                    n = split(ENVIRON["IPV4"], active, "\n")
                    for (i = 1; i <= n; i++) {
                        split(active[i], fields)
                        if (fields[1] == "-4") active_dev[fields[2]] = 1
                    }
                    size = split(ENVIRON["ROUTES"], rows, "\n")
                    for (i = 1; i <= size; i++) {
                        split(rows[i], columns)
                        if (columns[1] != family) continue
                        route_tables[i] = columns[4]
                        route_devs[i] = columns[2]
                        by_table[columns[4]] = by_table[columns[4]] rows[i] "\n"
                    }
                }
                function policy_digit(value) {
                    return length(value) > 6 ? index("0123456789abcdef",
                        substr(tolower(value), length(value)-4, 1))-1 : 0
                }
                NF == 8 && $2 == "from" && $3 == "all" && $4 == "fwmark" &&
                $6 == "iif" && $7 == "lo" &&
                ($8 == "unreachable" || $8 == "blackhole" || $8 == "prohibit") &&
                $5 ~ /^0x(0|[[:xdigit:]]+0000)\/0x[[:xdigit:]]*ffff$/ {
                    policy_seen = 1
                    if (!selected_done) {
                        blocked = 1
                        selected_done = 1
                    }
                    next
                }
                NF == 9 && $2 == "from" && $3 == "all" && $4 == "fwmark" &&
                $6 == "iif" && $7 == "lo" && $8 == "lookup" && $9 != tun_table && $9 != tun {
                    if ($5 ~ /^0x(0|[[:xdigit:]]+0000)\/0x[[:xdigit:]]*ffff$/) {
                        policy_seen = 1
                        tables[++count] = $9
                        marks[count] = $5
                        if (!selected_done && ($9 in by_table)) {
                            selected = by_table[$9]
                            selected_done = 1
                        }
                    } else if ($5 ~ /^0x[[:xdigit:]]+\/0x[[:xdigit:]]*[13579bBdDfF]ffff$/) {
                        # Android can assign a new netId while reusing the interface and table.
                        net_ids[$9] = net_ids[$9] " " $5
                        split($5, policy, "/")
                        mark = policy_digit(policy[1])
                        mask = policy_digit(policy[2])
                        if (mark % 2 == 1 && policy[1] !~ /0000$/) {
                            explicit[$9] = 1
                            if (!(int(mark/4)%2 && int(mask/4)%2) &&
                                !(int(mark/8)%2 && int(mask/8)%2)) public[$9] = 1
                        }
                    }
                }
                END {
                    if (policy_seen) {
                        if (blocked || selected == "") exit
                    } else {
                        for (i = 1; i <= size; i++) {
                            if (!(i in route_tables)) continue
                            if (n && !(route_devs[i] in active_dev)) continue
                            table = route_tables[i]
                            if (!(table in explicit) || (table in public))
                                selected = selected rows[i] "\n"
                        }
                    }
                    if (selected == "") exit
                    printf "%s", selected
                    for (i = 1; i <= count; i++)
                        print "default-rule", family, marks[i], tables[i] net_ids[tables[i]]
                }
            ')
        [ -z "$snapshot" ] || printf '%s\n' "$snapshot"
        case "$snapshot" in
            *"default-rule -4 "*) ipv4=$snapshot ;;
        esac
    done
}

wait_boot_uplink() {
    log 'Waiting for a system uplink at boot.'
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
    [ -f "$LOG" ] || return 0
    bytes=$(wc -c < "$LOG" 2>/dev/null) || return 0
    if [ "$bytes" -gt 524288 ]; then
        tail -c 131072 "$LOG" > "$DATA/previous.log.new" &&
            mv -f "$DATA/previous.log.new" "$DATA/previous.log" && : > "$LOG"
        rm -f "$DATA/previous.log.new"
    fi
}

publish_direct_network() {
    local dev addresses identity= file="$DATA/rust-trial/direct-network"
    [ -d "$DATA/rust-trial" ] || return 0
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
    local direct_seq=0 direct_identity
    local uplink= delay=0 healthy_since= network_wait_pid= network_woke=0
    local child startup_deadline startup_failed age was_ready mode_restored failure last_failure mode
    local current_uplink route_failed rebuild_now policy_stamp policy_applied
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
    while enabled; do
        if [ "$backend" = rust ]; then rust_trial_allowed || break; fi
        rebuild_now=0
        write_state starting
        uplink=$(uplink_snapshot)
        if check_routes && { [ "$backend" = go ] || rust_refresh_profile; }; then
            printf '%s\n' "$BOOT_ID" > "$DATA/routes-owned" || fail 'Cannot record routing ownership.'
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
                MINCLASH_GAME_COMPAT="$game_compat" \
                MINCLASH_DNS_DIR="$DATA/rust-trial" MINCLASH_TCP_KEEPALIVE="$MINCLASH_TCP_KEEPALIVE" MINCLASH_WEBRTC_APPS="$MINCLASH_WEBRTC_APPS" \
                    "$MODDIR/rust-trial.sh" -d "$DATA/rust-trial" -f "$DATA/rust-trial/profile.yaml" --ext-ctl-unix "$SOCKET" </dev/null >> "$LOG" 2>&1 8>&- &
            else
                SKIP_SYSTEM_IPV6_CHECK=1 MINCLASH_TCP_KEEPALIVE="${MINCLASH_TCP_KEEPALIVE:-}" MINCLASH_WEBRTC_APPS="${MINCLASH_WEBRTC_APPS:-}" \
                    "$CORE" -d "$DATA" -f "$PROFILE" -ext-ctl-unix "$SOCKET" </dev/null >> "$LOG" 2>&1 8>&- &
            fi
            child=$!
            last_uplink=
            handoff_pending=0
            startup_failed=0
            if save_pid core "$child"; then
                startup_deadline=$(($(runtime_now) + 45))
                age=0
                last_failure=
                was_ready=0
                mode_restored=0
                policy_applied=0
                healthy_since=
                while enabled && read_pid core >/dev/null; do
                    # Mihomo handles uplink changes in place. Rebuild only if routing
                    # or the controller actually fails its health checks.
                    if [ "$was_ready" = 0 ]; then arm_network_wait 1000 "$child"
                    else arm_network_wait 3000 "$child"; fi
                    uplink=$(uplink_snapshot)
                    if [ "$backend" = rust ]; then publish_direct_network "$uplink"; fi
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
                                "$SOCKET_REQUEST" --wifi-handoff "$child" 8>&- ||
                                    log 'Wi-Fi handoff unavailable; retaining system socket behavior.'
                                ;;
                        esac
                        last_uplink=$uplink
                    fi
                    failure=
                    route_failed=0
                    if [ "$backend" = rust ] && ! rust_trial_allowed; then break; fi
                    if [ "$backend" = rust ] && ! check_game_binding; then break; fi
                    if ! ensure_tun_routes "$backend" "$uplink"; then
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
                                    break
                                fi
                            fi
                            uplink="$current_uplink"
                        fi
                    fi
                    if [ "$route_failed" = 1 ]; then
                        failure="required $backend TUN routing is unavailable"
                    elif ! controller_probe; then
                        failure='Mihomo local controller is unavailable'
                    elif [ "$mode_restored" = 0 ]; then
                        mode=$(cat "$DATA/mode" 2>/dev/null) || mode=
                        case "$mode" in
                            rule|global|direct)
                                apply_mode "$mode" || failure='Mihomo could not restore the selected mode' ;;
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
                                rebuild_now=1
                                break
                            fi
                            if [ "$backend" = go ] || protection_has_state; then
                                protection_command mark || break
                            fi
                            policy_applied=1
                        fi
                        : > "$DATA/controller-ready"
                        if [ -z "$uplink" ]; then
                            write_state waiting_network
                        else
                            write_state running
                        fi
                        with_hotspot_lock 0 sync_hotspot_status "$uplink" || :
                        sync_notification
                        # A core that repeatedly starts and immediately dies
                        # must not receive a new free restart on every launch.
                        if [ "$delay" -gt 0 ]; then
                            if [ -z "$healthy_since" ]; then healthy_since=$(runtime_now)
                            elif [ "$(runtime_now)" -ge $((healthy_since + 30)) ]; then delay=0; fi
                        fi
                        age=0
                        last_failure=
                        was_ready=1
                        startup_fallback=0
                    else
                        healthy_since=
                        rm -f "$DATA/controller-ready"
                        write_state starting
                        age=$((age + 1))
                        if [ "$was_ready" = 1 ] && { [ "$last_failure" = "$failure" ] || [ "$age" -ge 3 ]; }; then
                            log "Rebuilding the connection because $failure."
                            break
                        fi
                        last_failure=$failure
                        if [ "$was_ready" = 0 ] && [ "$(runtime_now)" -ge "$startup_deadline" ]; then
                            log "Connection did not become ready within 45 seconds because $failure."
                            startup_failed=1
                            break
                        fi
                    fi
                    trim_log
                    if [ "$was_ready" = 0 ]; then
                        supervisor_sleep 1
                    elif [ "$age" -gt 0 ]; then
                        cancel_network_wait
                        arm_network_wait 200 "$child"
                        supervisor_sleep 0.2
                    else
                        supervisor_sleep 3
                    fi
                done
                if [ "$was_ready" = 0 ] && ! read_pid core >/dev/null; then startup_failed=1; fi
            else
                kill -TERM "$child" 2>/dev/null || :
                wait "$child" 2>/dev/null || :
                startup_failed=1
            fi
            cancel_network_wait
            stop_core && clean_routes || fail 'Could not stop the previous core.'
            wait "$child" 2>/dev/null || :
            [ "$rebuild_now" = 0 ] || continue
            if [ "$startup_fallback" = 1 ] && [ "$startup_failed" = 1 ] && enabled && [ -x "$CORE" ]; then
                log 'Rust did not become ready. Starting Go Mihomo for this session.'
                backend=go
                startup_fallback=0
                save_pid daemon "$$" "$backend" || fail 'Could not record supervisor backend.'
                continue
            fi
        fi
        enabled || break
        write_state retrying
        if [ "$delay" = 0 ]; then
            delay=1
            log 'TUN inactive. Retrying immediately.'
            continue
        fi
        log "Mihomo TUN inactive. Retrying in ${delay}s."
        trim_log
        if wait_retry_uplink "$delay" "$uplink"; then
            log 'System uplink changed. Rebuilding TUN before retry delay elapsed.'
            delay=1
            continue
        fi
        delay=$((delay * 2))
        [ "$delay" -le 60 ] || delay=60
    done
}

start() {
    local requested=${3:-auto} backend=go
    enabled || fail 'Enable the MinClash module in Magisk first.'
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
        /system/bin/nohup /system/bin/sh "$MODDIR/control.sh" run "${1:-manual}" "$backend" </dev/null >> "$LOG" 2>&1 9>&- &
    else
        "$BB" nohup "$BB" sh "$MODDIR/control.sh" run "${1:-manual}" "$backend" </dev/null >> "$LOG" 2>&1 9>&- &
    fi
    local count=0
    until read_pid daemon >/dev/null; do
        [ "$count" -lt 20 ] || fail 'Could not start the supervisor. Check logs.'
        sleep 0.1
        count=$((count + 1))
    done
}

stop() {
    local pid count=0
    if pid=$(read_pid daemon); then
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
    fi
    stop_core && clean_routes || fail 'Could not stop the core.'
    write_state stopped
}

check_profile() {
    enabled || fail 'Enable the MinClash module in Magisk first.'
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

case "${1:-}" in
    run) run_supervisor "${2:-manual}" "${3:-go}"; exit ;;
    import|validate|replace-profile) check_profile "$1"; exit ;;
    api) api; exit ;;
    notification-heartbeat) notification_heartbeat; exit ;;
    status|status-notification)
        [ "$1" != status-notification ] || notification_heartbeat
        if read_pid daemon >/dev/null; then
            state=$(cat "$DATA/state" 2>/dev/null) || state=starting
        elif read_pid core >/dev/null || [ "$(cat "$DATA/routes-owned" 2>/dev/null)" = "$BOOT_ID" ] ||
            [ "$(cat "$DATA/forwarding-owned" 2>/dev/null)" = "$BOOT_ID" ] ||
            [ "$(cat "$DATA/tether-dns-owned" 2>/dev/null)" = "$BOOT_ID" ] ||
            [ "$(cat "$DATA/hotspot-owned" 2>/dev/null)" = "$BOOT_ID" ]; then
            state=orphaned
        else
            state=stopped
        fi
        printf 'state=%s\n' "$state"
        echo health=1
        core_up=0
        if core_session=$(read_pid core session); then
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
        if [ "$core_up" = 1 ] && [ -S "$SOCKET" ] && [ -f "$DATA/controller-ready" ]; then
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
        if [ -f "$DATA/hotspot-on" ]; then echo hotspot_enabled=1; else echo hotspot_enabled=0; fi
        printf 'hotspot_state=%s\n' "$(cat "$DATA/hotspot-state" 2>/dev/null)"
        printf 'hotspot_reason=%s\n' "$(cat "$DATA/hotspot-reason" 2>/dev/null)"
        if [ -s "$DATA/hotspot-traffic" ]; then
            read -r sent received < "$DATA/hotspot-traffic"
            printf 'hotspot_sent=%s\nhotspot_received=%s\n' "$sent" "$received"
        fi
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
        if [ -f "$MODDIR/rust-trial.sh" ] && rust_trial_active; then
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
    boot|stop|protection-early|protection-restore|protection-off|hotspot-off)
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
    boot) protection_command hold && protection_command activate || fail '无法恢复防泄漏规则。'; if [ ! -e "$DATA/boot-off" ] && [ -s "$PROFILE" ]; then start boot prepared; fi ;;
    start) start ;;
    start-go) start manual '' go ;;
    start-rust)
        [ -f "$MODDIR/rust-trial.sh" ] || fail 'Install the experimental Rust trial module first.'
        start manual '' rust ;;
    stop) stop ;;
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
    hotspot-off) with_hotspot_lock 20 set_hotspot off || fail 'Hotspot proxy is busy. Try again.' ;;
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
    *) fail 'Usage: control.sh status|start|stop|logs|boot-on|boot-off|hotspot-on|hotspot-off|import|validate|api|mode-rule|mode-global|mode-direct' ;;
esac
