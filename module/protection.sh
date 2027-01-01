# Protection chains belong to the saved policy, NOT to a TUN session.
export MINCLASH_PROTECTION_FILE="$DATA/protection.json"

protection_has_state() {
    [ -e "$DATA/protection.json" ] || [ -L "$DATA/protection.json" ] ||
        [ -e "$DATA/protection-owned" ] || [ -L "$DATA/protection-owned" ]
}

protection_available() { [ -x "$MODDIR/bin/protection" ]; }

protection_command() {
    case "$1" in
        hold|activate) protection_has_state || return 0 ;;
    esac
    if [ -x "$MODDIR/bin/protection" ]; then
        "$MODDIR/bin/protection" "$DATA" "$1" 8>&- 9>&-
    else
        printf '%s\n' 'The MinClash protection helper is unavailable.' >&2
        return 1
    fi
}

# Vendor firewalls still insert OUTPUT jumps early in boot. One that lands
# while activation runs fails its priority check, and TUN then stayed off for
# the whole boot (P09). Only that race is retried; any other error needs the
# user and fails at once. A lost race can leave HOLD below the vendor jump or
# already released, so HOLD goes back on top before the wait.
restore_protection() {
    local attempt=1 error
    while ! error=$({ protection_command hold && protection_command activate; } 2>&1 >/dev/null); do
        case "$error" in
            *'has lost priority or is held'*|*'HOLD must precede activation'*|*'unexpected protection firewall rules'*)
                protection_command hold >/dev/null 2>&1 || :
                if [ "$attempt" -lt 10 ]; then
                    log "Retrying the application protection (attempt $attempt): $error" || :
                    attempt=$((attempt + 1))
                    sleep 1
                    continue
                fi ;;
        esac
        log "Could not restore the application protection: $error" || :
        printf '%s\n' "$error" >&2
        return 1
    done
    if [ "$attempt" -gt 1 ]; then log "Restored the application protection on attempt $attempt." || :; fi
    return 0
}

set_protection() {
    local was_running=0
    read_pid daemon >/dev/null && was_running=1
    if [ "$1" = set ]; then
        [ ! -f "$DATA/hotspot-on" ] || fail '请先关闭热点共享代理，再启用应用防泄漏保护。'
        [ ! -e "$DATA/share/on" ] || fail '请先关闭独立网络共享，再启用应用防泄漏保护。'
        # stdin is bounded and decoded by the native helper; no shell eval.
        protection_command stage || fail '保护策略未完整应用；已有阻断会保留，请检查设置或明确关闭保护。'
    else
        # Explicit recovery also works when the saved policy is corrupt.
        # Stop first, so releasing HOLD cannot expose a still-running old policy.
        :
    fi
    stop || fail '无法停止原内核；已保留阻断规则。'
    if [ "$1" = off ]; then
        protection_command disable || fail '无法完整移除保护规则，请重试关闭保护。'
    else
        protection_command activate || fail '防火墙或应用 UID 校验失败；已保持阻断，请重新选择应用或关闭保护。'
    fi
    rm -f "$DATA/protection-degraded"
    if [ "$was_running" = 1 ]; then
        start manual prepared
    fi
}
