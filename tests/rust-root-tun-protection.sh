# Sourced by rust-root-tun-check.sh after the isolated TUN and UID controls pass.
wait_rust() {
    local i=0
    until started && sh "$control" status | grep -q '^core_backend=rust$'; do
        if [ "$i" -ge 80 ]; then cat "$log"; return 1; fi
        i=$((i+1)); sleep 0.1
    done
}

save_policy() {
    local digest
    digest=$(sh "$control" protection-get | sed -n 's/.*"digest":"\([0-9a-f]*\)".*/\1/p')
    [ "${#digest}" -eq 64 ]
    printf '{"expected":"%s","policy":%s}\n' "$digest" "$1" | sh "$control" protection-set
    wait_rust
    sh "$control" protection-get | grep -q '"firewall":true,"binding":true,"corePolicy":true'
}

select_proxy() {
    curl -fsS --max-time 3 --unix-socket "$socket" -X PUT -H 'Content-Type: application/json' \
        -d "{\"name\":\"$1\"}" http://localhost/proxies/TrialPick >/dev/null
}

direct_packets() {
    for tool in iptables ip6tables; do
        in_peer "$tool" -L INPUT -v -n -x | awk '/dpt:43891/ {sum += $1} END {print sum+0}'
    done
}

app_policy=$(printf '{"version":1,"apps":[{"package":"%s","uid":%s,"target":"TrialLock"}]}' "$app_package" "$app_uid")
save_policy "$app_policy"
if [ "$no_go" = 1 ]; then
    send_profile validate app-profile.yaml
    cp "$trial_data/protection.json" expected-policy.json
    if printf '{"expected":"stale","policy":{"version":1}}\n' | sh "$control" protection-set; then
        echo 'Rust protection accepted a stale client policy'; exit 1
    fi
    cmp expected-policy.json "$trial_data/protection.json"
    iptables -w 5 -I OUTPUT 1 -d 198.51.100.123/32 -j REJECT
    sh "$control" status | grep -qx 'protection_degraded=1'
    sh "$control" protection-watch
    sh "$control" status | grep -qx 'protection_armed=1'
    iptables -w 5 -C OUTPUT -d 198.51.100.123/32 -j REJECT
    iptables -w 5 -D OUTPUT -d 198.51.100.123/32 -j REJECT
fi
sh "$control" mode-direct
./tun_probe uid "$app_uid" proxy || { cat "$log" peer-proxy.log; exit 1; }
for tool in iptables ip6tables; do
    in_peer "$tool" -A INPUT -i peera -p tcp --syn --dport 43891
    in_peer "$tool" -A INPUT -i peera -p udp --dport 43891
done
[ "$(direct_packets)" = "$(printf '0\n0')" ]
if command -v protected_switch >/dev/null 2>&1; then
    protected_switch second confirmed
    protected_switch fault rollback
fi
./tun_probe baseline
reachable=$(direct_packets)
[ "$reachable" != "$(printf '0\n0')" ]
kill "$proxy"
wait "$proxy" || :
proxy=
./tun_probe uid "$app_uid" deny || { cat "$log"; exit 1; }
select_proxy DIRECT
./tun_probe uid "$app_uid" deny || { cat "$log"; exit 1; }
sh "$control" mode-global
./tun_probe uid "$app_uid" deny || { cat "$log"; exit 1; }
[ "$(direct_packets)" = "$reachable" ]
sh "$control" mode-rule
./tun_probe uid-reuse "$app_uid" || { cat "$log"; exit 1; }
echo 'PASS: protected UID uses SOCKS5 in direct mode, and fails closed across IPv4/IPv6 TCP and UDP when SOCKS5 stops or the nested selector chooses DIRECT'

# Leave the saved app policy active while verifying that stopping TUN
# keeps its firewall rules. The direct peer remains available for root.
sh "$control" stop
sh "$control" protection-get | grep -q '"firewall":true,"binding":true,"corePolicy":false'
./tun_probe baseline
reachable=$(direct_packets)
./tun_probe uid "$app_uid" deny
[ "$(direct_packets)" = "$reachable" ]
if [ -x "${control%/*}/bin/mihomo" ] && [ -f "${control%/*}/rust-default" ]; then
    simulate_rust_start_failure
    sh "$control" boot
    wait_for_go_fallback
    sh "$control" protection-get | grep -q '"firewall":true,"binding":true,"corePolicy":true'
    # Go's protection path requires a verified nonzero socket UID.
    unprotected_uid=
    for uid in $(printf '%s\n' "$identity" | awk '{print $2}'); do
        if [ "$uid" != "$app_uid" ] && ./tun_probe uid "$uid" allow >fallback-uid.log 2>&1; then
            unprotected_uid=$uid
            break
        fi
    done
    [ -n "$unprotected_uid" ] || { cat fallback-uid.log; exit 1; }
    reachable=$(direct_packets)
    ./tun_probe uid "$app_uid" deny
    after=$(direct_packets)
    if [ "$after" != "$reachable" ]; then
        printf 'Direct peer counters changed during Go fallback: before [%s], after [%s]\n' "$reachable" "$after"
        exit 1
    fi
    sh "$control" stop
    restore_rust_core
    echo 'PASS: Go fallback after a Rust boot failure keeps the protected UID blocked when its proxy is offline'
elif [ "$no_go" = 1 ]; then
    sh "$control" boot
    wait_rust
    sh "$control" protection-get | grep -q '"firewall":true,"binding":true,"corePolicy":true'
    ./tun_probe uid "$app_uid" deny
    [ "$(direct_packets)" = "$reachable" ]
    sh "$control" stop
    echo 'PASS: Rust restored saved protection at boot without Go'
fi
sh "$control" protection-off
start_rust
wait_rust

in_peer ip -4 addr add 1.1.1.1/32 dev lo
in_peer ip -4 addr add 1.0.0.1/32 dev lo
in_peer ip -6 addr add 2606:4700:4700::1111/128 dev lo nodad
nsenter -t "$peer" -n -- ./rust_root_tun_dns serve >dns-peer.log 2>&1 &
dns_peer=$!
./rust_root_tun_dns system-witness >dns-loop.log 2>&1 &
dns_loop=$!
i=0
until grep -q 'DNS peer ready' dns-peer.log && grep -q 'System name witness ready' dns-loop.log; do
    if [ "$i" -ge 50 ]; then cat dns-peer.log dns-loop.log; exit 1; fi
    i=$((i+1)); sleep 0.1
done
./rust_root_tun_dns plain baseline || { cat "$log" dns-peer.log; exit 1; }
plain_count=$(grep -c '^PLAIN ' dns-peer.log)

start_proxy() {
    nsenter -t "$peer" -n -- ./meow -d "$PWD/peer-home" >peer-proxy.log 2>&1 &
    proxy=$!
    local i=0
    until curl -fsS --max-time 1 --unix-socket "$PWD/peer.sock" http://localhost/version >/dev/null 2>&1; do
        if [ "$i" -ge 50 ]; then cat peer-proxy.log; return 1; fi
        i=$((i+1)); sleep 0.1
    done
}
start_proxy
dns_policy() { printf '{"version":1,"strictDns":true,"dnsProxy":"%s","bootstrap":%s}' "$1" "${2:-false}"; }
save_policy "$(dns_policy TrialLock)"
select_proxy TrialSocks

# A hot reload tries to disable interception and introduces a plain
# nameserver via the profile. Strict DNS must retain the root policy.
sed -e "s/dns-hijack: .*/dns-hijack: []/" \
    -e "/^  nameserver:/a\  fallback: ['192.0.2.77']\n  proxy-server-nameserver: ['192.0.2.77']" \
    app-profile.yaml > imported-dns.yaml
reload_profile imported-dns.yaml || { cat "$log"; exit 1; }
./rust_root_tun_dns refused proxy || { cat "$log" peer-proxy.log dns-peer.log; exit 1; }
grep -Eq '^TLS (1\.1\.1\.1|1\.0\.0\.1):443 via (1\.1\.1\.1|1\.0\.0\.1|192\.0\.2\.77)$' dns-peer.log ||
    { cat dns-peer.log peer-proxy.log; exit 1; }
tls_count=$(grep -c '^TLS ' dns-peer.log)
select_proxy DIRECT
./rust_root_tun_dns refused direct || { cat "$log" dns-peer.log; exit 1; }
[ "$(grep -c '^TLS ' dns-peer.log)" -eq "$tls_count" ]
select_proxy TrialSocks
kill "$proxy"
wait "$proxy" || :
proxy=
./rust_root_tun_dns refused offline || { cat "$log" dns-peer.log; exit 1; }
[ "$(grep -c '^TLS ' dns-peer.log)" -eq "$tls_count" ]

# localhost is known to Android getaddrinfo. A DoH dial through a named
# proxy must never use that answer when the root policy forbids bootstrap.
save_policy "$(dns_policy LoopSocks)"
./rust_root_tun_dns refused system || { cat "$log" dns-loop.log; exit 1; }
if grep -q 'SYSTEM NAME LEAK' dns-loop.log; then cat dns-loop.log; exit 1; fi

# Opt-in bootstrap may contact only the fixed DoH addresses. The witness
# sees it directly on the fixture uplink and returns no TLS/DNS data.
save_policy "$(dns_policy LoopSocks true)"
./rust_root_tun_dns refused bootstrap || { cat "$log" dns-peer.log dns-loop.log; exit 1; }
grep -Eq '^TLS .* via (198\.18\.1\.1|fd73:1::1)$' dns-peer.log ||
    { cat dns-peer.log dns-loop.log; tail -n 50 "$log"; exit 1; }
if grep -q 'SYSTEM NAME LEAK' dns-loop.log; then cat dns-loop.log; exit 1; fi
[ "$(grep -c '^PLAIN ' dns-peer.log)" -eq "$plain_count" ]
sh "$control" stop
sh "$control" protection-off
sh "$control" protection-get | grep -q '"residual":false'
echo 'PASS: strict DNS uses the selected SOCKS5 outlet for fixed DoH, ignores imported fallback and closes on proxy failure without plain DNS or Android system resolution'
