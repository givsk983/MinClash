#!/system/bin/sh
# Wi-Fi only. Run as root. Does not start/stop TUN or change network settings.
# Exit 0 = both TLS handshakes succeeded, 1 = probe failure, 2 = unmet prerequisite.
set -u
dev=wlan0
ctl=/data/adb/modules/minclash/control.sh
command -v curl >/dev/null && command -v ip >/dev/null || exit 2
ip -o link show up dev "$dev" | grep -q "$dev" || { echo "Wi-Fi not up"; exit 2; }
if [ -f "$ctl" ]; then
    sh "$ctl" status | grep -E '^(state|update_phase|running_revision|tun4|tun6|controller_ready)='
fi
ip -6 -o addr show dev "$dev" scope global | awk 'END {print "global-v6-addresses=" NR}'
ip -6 route show table "$dev" default | awk '/^default/{n++} END {print "wifi-v6-defaults=" n+0}'
probe() {
    # Pin literal addresses so a DNS failure cannot masquerade as a TCP timeout.
    # No redirects, credentials, response bodies or network identifiers.
    printf '%s ' "$1"
    if curl --noproxy '*' --interface "if!$dev" --connect-timeout 4 --max-time 7 \
        --resolve "dns.alidns.com:443:$2" -sI -o /dev/null \
        -w 'http=%{http_code} connect=%{time_connect} tls=%{time_appconnect} first_byte=%{time_starttransfer} ' \
        https://dns.alidns.com/; then
        echo 'curl=0'
    else
        echo "curl=$?"
        return 1
    fi
}
rc=0
probe IPv4 223.5.5.5 || rc=1
probe IPv6 '[2400:3200::1]' || rc=1
exit "$rc"
