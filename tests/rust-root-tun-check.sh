#!/system/bin/sh
# Run as root in a fresh Android network namespace. The working directory
# contains meow, libc++_shared.so, tun_probe and rust_root_tun_dns.
# A staged module with an isolated DATA directory can be tested by supplying
# MINCLASH_TRIAL_CONTROL and MINCLASH_TRIAL_DATA.
set -eu
umask 077
mode=${1:-warm}
no_go=0
case "$mode" in
    early-no-go) mode=early; no_go=1 ;;
    warm-no-go) mode=warm; no_go=1 ;;
    no-go) no_go=1 ;;
    protection-no-go) mode=protection; no_go=1 ;;
    warm|early|protection) ;;
    *) exit 2 ;;
esac
here=$(readlink /proc/self/ns/net)
[ "$here" != "$(readlink /proc/1/ns/net)" ] && [ -z "$(ip -o link show up)" ] || exit 2
ip link set lo up
elapsed_ms() { awk -v start="$1" '{printf "%.0f", ($1-start)*1000}' /proc/uptime; }

control=${MINCLASH_TRIAL_CONTROL:-}
trial_data=${MINCLASH_TRIAL_DATA:-}
if [ "$no_go" = 1 ]; then
    [ -n "$control" ] && [ -f "${control%/*}/rust-default" ] || exit 2
fi
iface=mcrtest0
socket=$PWD/control.sock
log=$PWD/core.log
if [ -n "$control" ]; then
    host_data=$(sed -n 's/^DATA=//p' "$control")
    [ "$trial_data" = "$PWD/data" ] || [ "$trial_data" = /data/adb/minclash ] || exit 2
    [ "$host_data" = "$trial_data" ] || exit 2
    [ "$(cat /data/adb/minclash/.trial-isolation)" = "$PWD" ] || exit 2
    iface=minclash0
    socket=$trial_data/control.sock
    log=$trial_data/core.log
    start_rust() {
        if [ -f "${control%/*}/rust-default" ]; then
            sh "$control" start
        else
            sh "$control" start-rust
        fi
    }
fi

peer= responder= core= proxy= http= dns_peer= dns_loop= go_core= rust_core=
simulate_rust_start_failure() {
    local binary=${control%/*}/bin/meow
    mv "$binary" "$binary.real"
    rust_core=$binary
    cat > "$rust_core" <<'EOF'
#!/system/bin/sh
if [ "${1:-}" = -t ]; then exec "$0.real" "$@"; fi
echo 'Simulated Rust startup failure' >&2
exit 1
EOF
    chmod 755 "$rust_core"
}

restore_rust_core() {
    if [ -n "$rust_core" ]; then
        mv "$rust_core.real" "$rust_core"
        rust_core=
    fi
}

wait_for_go_fallback() {
    local i=0
    until started; do
        if [ "$i" -ge 150 ]; then cat "$log"; return 1; fi
        i=$((i+1)); sleep 0.05
    done
    sh "$control" status | grep -qx 'core_backend=go'
    grep -q 'Rust did not become ready. Starting Go Mihomo' "$log"
}

cleanup() {
    local result=$?
    if [ -n "$go_core" ]; then mv "$go_core.hidden" "$go_core"; fi
    restore_rust_core
    if [ "$result" -ne 0 ] && [ -n "$control" ]; then
        sh "$control" status || :
        sh "$control" logs || :
    fi
    if [ -n "$control" ]; then sh "$control" stop || :; fi
    for family in -4 -6; do
        ip "$family" rule del pref 8801 iif lo lookup 20882 2>/dev/null || :
        ip "$family" rule del pref 8800 fwmark 0x1000000/0x1000000 goto 8810 2>/dev/null || :
        ip "$family" rule del pref 8810 nop 2>/dev/null || :
    done
    for pid in "${client_pid:-}" "$core" "$proxy" "$http" "$responder" "$dns_peer" "$dns_loop" "$peer"; do
        if [ -n "$pid" ]; then kill "$pid" 2>/dev/null || :; wait "$pid" 2>/dev/null || :; fi
    done
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

unshare -n sleep "$((160 + ${MINCLASH_SOAK:-0}))" &
peer=$!
in_peer() { nsenter -t "$peer" -n -- "$@"; }
i=0
while [ "$(readlink "/proc/$peer/ns/net")" = "$here" ]; do
    i=$((i+1)); [ "$i" -lt 100 ] || exit 1; sleep 0.02
done
in_peer ip link set lo up
in_peer ip -4 addr add 192.0.2.77/32 dev lo
in_peer ip -6 addr add 2001:db8:ffff::77/128 dev lo nodad

uplink() {
    label=$1 n=$2
    dev=path$label other=peer$label
    ip link add "$dev" type veth peer name "$other"
    ip link set "$other" netns "$peer"
    ip link set "$dev" up
    in_peer ip link set "$other" up
    ip -4 addr add "198.18.$n.1/30" dev "$dev"
    in_peer ip -4 addr add "198.18.$n.2/30" dev "$other"
    ip -6 addr add "fd73:$n::1/64" dev "$dev" nodad
    in_peer ip -6 addr add "fd73:$n::2/64" dev "$other" nodad
}
initial_route() {
    uplink a 1
    for metric in 50 500; do
        ip -4 route add default via 198.18.1.2 dev patha metric "$metric"
        ip -6 route add default via fd73:1::2 dev patha metric "$metric"
    done
}

if [ "$mode" != early ]; then initial_route; fi
cat >core.yaml <<'EOF'
mode: rule
log-level: debug
ipv6: true
allow-lan: false
dns:
  enable: true
  ipv6: true
  enhanced-mode: fake-ip
  fake-ip-range: 198.19.0.1/16
  default-nameserver: ['192.0.2.77']
  nameserver: ['192.0.2.77']
tun:
  enable: true
  device: mcrtest0
  mtu: 1500
  inet4-address: 198.19.0.1/30
  inet6-address: ['fdfe:dcba:9876::1/126']
  auto-route: false
  dns-hijack: ['any:53']
rules: ['IP-CIDR,192.0.2.77/32,DIRECT,no-resolve', 'IP-CIDR6,2001:db8:ffff::77/128,DIRECT,no-resolve', 'MATCH,REJECT']
EOF
LD_LIBRARY_PATH="$PWD"; export LD_LIBRARY_PATH
if [ -n "$control" ]; then
    sed -e "s/device: mcrtest0/device: $iface/" -e 's/auto-route: false/auto-route: true\n  auto-detect-interface: true\n  strict-route: true\n  stack: mips\n  iproute2-table-index: 20882\n  iproute2-rule-index: 8800/' \
        -e "s/^rules: \[/rules: ['DST-PORT,43893,TrialSocks', /" core.yaml > app-profile.yaml
    cat >> app-profile.yaml <<'EOF'
proxies:
  - name: TrialSocks
    type: socks5
    server: 192.0.2.77
    port: 43892
    udp: true
  - name: LoopSocks
    type: socks5
    server: localhost
    port: 43894
proxy-groups:
  - name: TrialLock
    type: select
    proxies: [TrialPick]
  - name: TrialPick
    type: select
    proxies: [TrialSocks, DIRECT]
EOF
    if [ "${MINCLASH_UDP_BENCH:-0}" = 1 ]; then
        sed -i 's/^log-level: debug/log-level: warning/' app-profile.yaml
        echo 'find-process-mode: always' >> app-profile.yaml
    fi
    send_profile() {
        { wc -c < "$2" | awk '{print $1}'; cat "$2"; } | sh "$control" "$1"
    }
    for policy in '{"version":2}' '{"version":1,"strictDns":true,"dnsProxy":"MissingProxy"}'; do
        printf '%s\n' "$policy" > "$trial_data/protection.json"
        if MINCLASH_PROTECTION_FILE="$trial_data/protection.json" sh "${control%/*}/rust-trial.sh" \
            -t -d "$PWD" -f "$PWD/app-profile.yaml"; then
            echo 'Trial launcher accepted an invalid protection policy'; exit 1
        fi
    done
    rm "$trial_data/protection.json"
    echo 'PASS: Rust rejects malformed protection policies and missing strict DNS targets'
    if [ "$no_go" = 1 ]; then
        module=${control%/*}
        legacy_digest=
        if [ -f "$module/rust-only-test" ] || [ -f "$module/rust-standalone" ]; then
            [ ! -e "$module/bin/mihomo" ] && [ ! -e "$module/LICENSE-mihomo.txt" ] || exit 1
            echo 'PASS: isolated Rust-only archive contains no Go core'
        else
            if [ "$mode" = protection ]; then
                legacy_protection() { "$module/bin/mihomo" -minclash-protection "$1"; }
                legacy_digest=$(legacy_protection get | sed -n 's/.*"digest":"\([0-9a-f]*\)".*/\1/p')
                [ "${#legacy_digest}" -eq 64 ]
                printf '{"expected":"%s","policy":{"version":1,"strictDns":true,"dnsProxy":"TrialLock"}}\n' "$legacy_digest" |
                    legacy_protection stage
                legacy_protection activate
                legacy_digest=$(legacy_protection get | sed -n 's/.*"digest":"\([0-9a-f]*\)".*/\1/p')
                [ "${#legacy_digest}" -eq 64 ]
                cp "$trial_data/protection-firewall" legacy-firewall
            fi
            mv "$module/bin/mihomo" "$module/bin/mihomo.hidden"
            go_core=$module/bin/mihomo
        fi
        if [ -n "$legacy_digest" ]; then
            legacy_status=$(sh "$control" protection-get)
            printf '%s\n' "$legacy_status" | grep -Fq "\"digest\":\"$legacy_digest\""
            printf '%s\n' "$legacy_status" | grep -Fq '"firewall":true'
            sh "$control" protection-watch
            cmp legacy-firewall "$trial_data/protection-firewall"
            sh "$control" protection-off
            sh "$control" protection-get | grep -Fq '"residual":false'
            echo 'PASS: Rust recognizes and removes Go-created protection rules and policy records'
        fi
        status=$(sh "$control" status)
        if [ -f "$module/.app-managed" ]; then
            printf '%s\n' "$status" | grep -qx 'app_managed=1'
            if printf '%s\n' "$status" | grep -qx 'protection=1'; then exit 1; fi
        else
            printf '%s\n' "$status" | grep -qx 'protection=1'
        fi
        # Never change real Android tethering offload settings from a namespace.
        revision=$(sed -n 's/^revision=//p' "$module/module.prop")
        if [ "$revision" -ge 40 ] && [ "$mode" = warm ]; then
            # A rule-only update leaves both physical route tables unchanged.
            # The network waiter has three distinct successful completion reasons.
            helper=$module/bin/socket-request
            "$helper" --wait-network 1500 0 &
            waiter=$!
            sleep 0.1
            ip -6 rule add pref 21789 lookup 21789
            result=0
            wait "$waiter" || result=$?
            ip -6 rule del pref 21789 lookup 21789
            [ "$result" = 2 ] || { echo "Rule notification unavailable ($result)"; exit 1; }
            sleep 0.15 &
            sleeper=$!
            result=0
            "$helper" --wait-network 1500 "$sleeper" || result=$?
            wait "$sleeper"
            [ "$result" = 3 ] || { echo "Process exit notification unavailable ($result)"; exit 1; }
            read -r stamp rest < /proc/uptime
            "$helper" --wait-network 100 0
            [ "$(elapsed_ms "$stamp")" -ge 90 ]
            echo 'PASS: rule-only notification, process exit and timer fallback'
        fi
        if [ "$revision" -lt 34 ]; then
            if printf '%s\n' "$status" | grep -qx 'hotspot=1'; then exit 1; fi
        else
            printf '%s\n' "$status" | grep -qx 'hotspot=1'
            if [ "$mode" = early ]; then
                # The supervisor sources this private copy at startup. Keep
                # Binder and device-wide settings out of the network lab.
                cp "$module/hotspot.sh" hotspot-original.sh
                cat >> "$module/hotspot.sh" <<'MOCK'

hotspot_preflight() { return 0; }
hotspot_offload() { return 0; }
hotspot_ensure_offload() { bpf_state=false; }
hotspot_bpf_ready() { return 0; }
hotspot_interfaces() { echo ap_test; }
MOCK
            fi
        fi
        sh "$control" protection-policy | grep -Fq '"strictDns":false'
        sh "$control" protection-get | grep -q '"firewall":false,"binding":true'
        send_profile validate app-profile.yaml
        [ ! -e "$trial_data/config.yaml" ]
        send_profile import app-profile.yaml
        cmp app-profile.yaml "$trial_data/config.yaml"
        if sh "$control" start-go > missing-go.log 2>&1; then
            echo 'Go start succeeded without its binary'; exit 1
        fi
        grep -q 'missing its Go Mihomo binary' missing-go.log
        sed "s/^rules: \[/rules: ['DSCP,8-15,REJECT', /" app-profile.yaml > unsupported.yaml
        if send_profile import unsupported.yaml > missing-go.log 2>&1; then
            echo 'Rust-only import accepted an unsupported rule'; exit 1
        fi
        grep -qx 'MINCLASH_PROFILE_REJECTED' missing-go.log
        cmp app-profile.yaml "$trial_data/config.yaml"
        echo 'PASS: Rust validates and imports compatible profiles without Go and preserves the saved profile on rejection'
        for state in protection.json protection-owned; do
            : > "$trial_data/$state"
            if sh "$control" protection-policy > missing-go.log 2>&1; then
                echo "Policy lookup ignored a saved $state"; exit 1
            fi
            if send_profile import app-profile.yaml > missing-go.log 2>&1; then
                echo "Rust-only import bypassed a saved $state"; exit 1
            fi
            if sh "$control" boot > missing-go.log 2>&1; then
                echo "Rust boot bypassed a saved $state"; exit 1
            fi
            grep -Fq '无法恢复防泄漏规则' missing-go.log || { cat missing-go.log; exit 1; }
            rm "$trial_data/$state"
        done
        # Boot deliberately waits for an uplink. Manual startup can precede it.
        if [ "$mode" = early ]; then
            start_rust || { cat "$log"; exit 1; }
        else
            sh "$control" boot || { cat "$log"; exit 1; }
        fi
    else
        send_profile import app-profile.yaml || { cat "$log"; exit 1; }
        start_rust || { cat "$log"; exit 1; }
    fi
    started() { sh "$control" status | grep -q '^controller_ready=1$'; }
else
    printf 'external-controller-unix: %s/control.sock\n' "$PWD" >> core.yaml
    ./meow -t -d "$PWD" -f "$PWD/core.yaml" >validate.log 2>&1 || { cat validate.log; exit 1; }
    sed 's/auto-route: false/auto-route: true/' core.yaml >unsafe.yaml
    if ./meow -t -d "$PWD" -f "$PWD/unsafe.yaml" >unsafe.log 2>&1; then
        echo 'Android accepted unsupported auto-route'; exit 1
    fi
    grep -q 'supervisor-managed routes' unsafe.log
    ./meow -d "$PWD" -f "$PWD/core.yaml" >core.log 2>&1 &
    core=$!
    started() { [ -S control.sock ] && grep -q 'TUN listener .* readiness signalled' core.log; }
fi
i=0
while ! started; do
    if [ "$i" -ge 150 ]; then cat "$log"; exit 1; fi
    i=$((i+1)); sleep 0.05
done
ip -4 addr show dev "$iface" | grep -q '198.19.0.1/30'
ip -6 addr show dev "$iface" | grep -q 'fdfe:dcba:9876::1/126'
if [ -z "$control" ]; then
    for family in -4 -6; do
        ip "$family" route add default dev "$iface" table 20882
        ip "$family" rule add pref 8810 nop
        ip "$family" rule add pref 8800 fwmark 0x1000000/0x1000000 goto 8810
        ip "$family" rule add pref 8801 iif lo lookup 20882
    done
else
    sh "$control" status | grep -q '^core_backend=rust$'
    if [ -f "${control%/*}/rust-default" ]; then
        echo 'PASS: normal module start selected Rust'
    fi
    check_keepalive_config() {
        local config
        config=$(curl -fsS --max-time 3 --unix-socket "$socket" http://localhost/configs) || return 1
        printf '%s\n' "$config" | grep -Eq "\"disable-keep-alive\"[[:space:]]*:[[:space:]]*$1[,}]" || return 1
        if [ "$1" = false ]; then
            printf '%s\n' "$config" | grep -Eq "\"keep-alive-idle\"[[:space:]]*:[[:space:]]*$2[,}]" &&
                printf '%s\n' "$config" | grep -Eq "\"keep-alive-interval\"[[:space:]]*:[[:space:]]*$3[,}]"
        fi
    }
    check_keepalive_config true
fi

if [ "$mode" = early ]; then initial_route; fi
if [ -n "$control" ]; then
    i=0
    until ip -6 route show table 20882 2>/dev/null | grep -q "dev $iface "; do
        if [ "$i" -ge 100 ]; then cat "$log"; exit 1; fi
        i=$((i+1)); sleep 0.05
    done
fi
if [ "${MINCLASH_UDP_BENCH:-0}" = 1 ]; then
    ip route get 192.0.2.77 | grep -q "dev $iface "
    ip route get 192.0.2.77 mark 0x1000000 | grep -q 'dev patha '
    identity=$(cat "$trial_data/core.pid")
    echo "BENCH revision=$revision"
    udp_counters() {
        grep -E 'minclash0:|patha:' /proc/net/dev
        grep '^Udp:' /proc/net/snmp
        in_peer grep '^Udp:' /proc/net/snmp
    }
    udp_counters
    ../udp_bench "$peer" "${identity%% *}"
    udp_counters
    [ "$(cat "$trial_data/core.pid")" = "$identity" ]
    exit 0
fi
uplink b 2
nsenter -t "$peer" -n -- ./tun_probe serve >peer.log 2>&1 &
responder=$!
i=0
while ! grep -q 'peer ready' peer.log; do
    if ! kill -0 "$responder" 2>/dev/null || [ "$i" -ge 100 ]; then cat peer.log; exit 1; fi
    i=$((i+1)); sleep 0.05
done
for dest in 192.0.2.77 2001:db8:ffff::77; do
    ip route get "$dest" | grep -q "dev $iface "
    ip route get "$dest" mark 0x1000000 | grep -q 'dev patha '
done
# Reproduce Xiaomi tc_wmm clearing Wi-Fi priority bits and triggering route
# re-evaluation. This script requires a fresh network namespace above.
iptables -t mangle -A OUTPUT -o patha -j MARK --set-xmark 0/0x60000000
./tun_probe baseline || { cat "$log"; exit 1; }
./rust_root_tun_dns || { cat "$log"; exit 1; }
if [ "$mode" = no-go ]; then
    [ ! -e "${control%/*}/bin/mihomo" ] && [ ! -e "$trial_data/protection-core" ] || exit 1
    echo 'PASS: Rust boot, dual-stack TCP/UDP and DNS work without Go when protection has no saved state'
    echo 'PASS: Rust rejects a corrupt policy or an orphaned firewall ownership record'
    ./tun_probe switch || { cat "$log"; exit 1; }
    ./rust_root_tun_dns || { cat "$log"; exit 1; }
    echo 'PASS: dual-stack new and established traffic plus DNS survive the switch without Go'
    if [ -f "$module/.app-managed" ]; then
        { cat app-profile.yaml; printf '\n# Standalone reload\n'; } > standalone.yaml
        bytes=$(wc -c < standalone.yaml | awk '{print $1}')
        current=$(sha256sum "$trial_data/config.yaml" | awk '{print $1}')
        { printf '%s\n%s\n%s\n' "$bytes" "$bytes" "$current"; cat standalone.yaml standalone.yaml; } |
            "$module/bin/live-profile" "$module" "$trial_data" /system/bin/toybox
        cmp standalone.yaml "$trial_data/config.yaml"
        sh "$control" status | grep -qx state=running
        echo 'PASS: standalone live reload kept TUN running'
    fi
    { cat app-profile.yaml; printf '\n# Replaced without Go\n'; } > replacement.yaml
    {
        wc -c < replacement.yaml | awk '{print $1}'
        sha256sum "$trial_data/config.yaml" | awk '{print $1}'
        cat replacement.yaml
    } | sh "$control" replace-profile
    cmp replacement.yaml "$trial_data/config.yaml"
    sh "$control" status | grep -qx 'state=stopped'
    echo 'PASS: replacing the live profile without Go validated and saved the new profile'
    exit 0
fi
if [ -n "$control" ]; then
    . "${control%/*}/root-env.sh"
    mkdir peer-home peer-http
    printf 'Root TUN proxy payload\n' > peer-http/trial
    cat > peer-home/config.yaml <<'EOF'
mode: direct
allow-lan: true
bind-address: 192.0.2.77
socks-port: 43892
EOF
    printf 'external-controller-unix: %s/peer.sock\n' "$PWD" >> peer-home/config.yaml
    nsenter -t "$peer" -n -- "$BB" httpd -f -p 192.0.2.77:43893 -h "$PWD/peer-http" >peer-http.log 2>&1 &
    http=$!
    nsenter -t "$peer" -n -- ./meow -d "$PWD/peer-home" >peer-proxy.log 2>&1 &
    proxy=$!
    i=0
    until curl -fsS --max-time 1 --unix-socket "$PWD/peer.sock" http://localhost/version >/dev/null 2>&1; do
        if [ "$i" -ge 50 ]; then cat peer-proxy.log; exit 1; fi
        i=$((i+1)); sleep 0.1
    done
    proxy_download() {
        curl -fsS --max-time 3 --unix-socket "$PWD/peer.sock" http://localhost/minclash/statistics |
            sed -n 's/.*"downloadTotal":\([0-9][0-9]*\).*/\1/p'
    }
    check_proxy() {
        local before after
        before=$(proxy_download)
        [ "$(curl -fsS --max-time 3 --noproxy '*' http://192.0.2.77:43893/trial)" = 'Root TUN proxy payload' ] || return 1
        after=$(proxy_download)
        [ "$after" -gt "$before" ]
    }
    check_proxy || { cat "$log" peer-proxy.log; exit 1; }
    sh "$control" mode-rule
    reload_profile() {
        local bytes current
        bytes=$(wc -c < "$1" | awk '{print $1}')
        current=$(sha256sum "$trial_data/config.yaml" | awk '{print $1}')
        { printf '%s\n%s\n%s\n' "$bytes" "$bytes" "$current"; cat "$1" "$1"; } |
            "${control%/*}/bin/live-profile" "${control%/*}" "$trial_data" "$BB"
    }
    { cat app-profile.yaml; printf '\n# Changed while running\n'; } > saved-profile.yaml
    reload_profile saved-profile.yaml || { cat "$log"; exit 1; }
    identity=$(awk '$2 >= 10000 && $2 < 20000 {
            count[$2]++; names[$2]=$1; internet[$2] = ($6 ~ /(^|,)3003(,|$)/)
        }
        END {for (uid in count) if (count[uid] == 1 && internet[uid] && names[uid] ~ /^com\.android\./) {
            print names[uid], uid
        }}' /data/system/packages.list)
    set -- $identity
    app_uid=
    while [ "$#" -gt 1 ]; do
        if ./tun_probe uid "$2" allow >uid-probe.log 2>&1; then
            app_package=$1 app_uid=$2
            break
        fi
        cat uid-probe.log >> uid-probe-errors.log
        shift 2
    done
    if [ -z "$app_uid" ]; then
        echo 'UID regression needs a unique, network-capable Android system package in the isolated namespace'
        cat uid-probe-errors.log 2>/dev/null || :
        ip -s link show dev "$iface"
        tail -n 60 "$log"
        exit 1
    fi
    if [ "$mode" = protection ]; then
        . ../protection-check.sh
        exit 0
    fi
    for rule in "PROCESS-NAME,$app_package" "UID,$app_uid"; do
        {
            printf 'find-process-mode: always\n'
            sed -e "s/^rules: \[/rules: ['$rule,REJECT', /" app-profile.yaml
        } > app-policy.yaml
        reload_profile app-policy.yaml || { cat "$log"; exit 1; }
        ./tun_probe uid "$app_uid" deny || { cat "$log"; exit 1; }
        check_proxy || { cat "$log" peer-proxy.log; exit 1; }
    done
    ./tun_probe uid-reuse "$app_uid" || { cat "$log"; exit 1; }
    echo 'PASS: same-UID UDP rebind, stable active ports, interleaved allow/deny flows on IPv4 and IPv6'
    if [ "$mode" = warm ]; then
        previous_core=$(cat "$trial_data/core.pid")
        supervisor=$(cat "$trial_data/daemon.pid")
        [ "$(readlink "/proc/${previous_core%% *}/ns/net")" = "$here" ] || exit 2
        read -r stamp rest < /proc/uptime
        kill -KILL "${previous_core%% *}"
        i=0
        until started && [ "$(cat "$trial_data/core.pid" 2>/dev/null)" != "$previous_core" ]; do
            if [ "$i" -ge 120 ]; then cat "$log"; exit 1; fi
            i=$((i+1)); sleep 0.1
        done
        echo "Controller ready after isolated core exit in $(elapsed_ms "$stamp") ms"
        [ "$(cat "$trial_data/daemon.pid")" = "$supervisor" ]
        sh "$control" status | grep -q '^core_backend=rust$'
        cmp app-policy.yaml "$trial_data/config.yaml"
        ./tun_probe uid "$app_uid" deny || { cat "$log"; exit 1; }
        check_proxy || { cat "$log" peer-proxy.log; exit 1; }
        echo 'PASS: automatic Rust recovery restored the last saved UID rule and SOCKS5 traffic'
    fi
    reload_profile saved-profile.yaml || { cat "$log"; exit 1; }
    ./tun_probe uid "$app_uid" allow
    echo 'PASS: package and UID routing through hot reload for IPv4/IPv6 TCP, connected and unconnected UDP'
    echo 'PASS: a different UID rebinding the same UDP endpoint cannot reuse the previous route'
    sed -e "s/^rules: \[/rules: ['PROCESS-PATH,\/not-an-android-package,REJECT', /" app-profile.yaml > app-policy.yaml
    if reload_profile app-policy.yaml >reload.log; then echo 'Trial hot reload accepted a process-path rule'; exit 1; fi
    grep -q 'MINCLASH_LIVE_UNCHANGED_REJECTED' reload.log
    cmp saved-profile.yaml "$trial_data/config.yaml"
    check_proxy || { cat "$log" peer-proxy.log; exit 1; }
    echo 'PASS: controller accepted mode selection and hot reload and rejected an unsupported process-path rule'

    # Go accepts DSCP ranges, whereas Rust's parser accepts a single value.
    # A skipped rule would let these packets fall through to the SOCKS5 rule.
    {
        printf 'strict: false\n'
        sed "s/^rules: \[/rules: ['DSCP,8-15,REJECT', /" app-profile.yaml
    } > go-only-rule.yaml
    grep -Fq 'DSCP,8-15,REJECT' go-only-rule.yaml
    controller_before=$(cat "$trial_data/core.pid")
    if reload_profile go-only-rule.yaml >reload.log; then echo 'Rust hot reload skipped a Go-only rule'; exit 1; fi
    grep -q 'MINCLASH_LIVE_UNCHANGED_REJECTED' reload.log
    [ "$(cat "$trial_data/core.pid")" = "$controller_before" ]
    cmp saved-profile.yaml "$trial_data/config.yaml"
    check_proxy || { cat "$log" peer-proxy.log; exit 1; }
    echo 'PASS: rejected rule reload kept the active Rust core and profile'
fi
./tun_probe switch || { cat "$log"; exit 1; }
if [ -n "$control" ]; then
    check_proxy || { cat "$log" peer-proxy.log; exit 1; }
    echo 'PASS: HTTP payload crossed the SOCKS5 node before and after switching uplinks'
fi
ip -6 route add unreachable 2001:db8:ffff::77/128
./tun_probe v6-unavailable
if [ "${revision:-0}" -ge 43 ]; then ./tun_probe udp6-unavailable; fi
ip -6 route del unreachable 2001:db8:ffff::77/128
if [ "${revision:-0}" -ge 43 ]; then
    ip -4 route add unreachable 192.0.2.77/32
    ./tun_probe udp4-unavailable
    ip -4 route del unreachable 192.0.2.77/32
    echo 'PASS: connected direct UDP reports explicit IPv4 and IPv6 route failures'
fi
./tun_probe restored
if [ -n "$control" ]; then
    ip -4 route add unreachable default metric 1
    ip -6 route add unreachable default metric 1
    if ! ip -4 route show table main | grep -q '^unreachable default' || ! ip -6 route show table main | grep -q '^unreachable default'; then
        echo 'Physical route still available'; exit 1
    fi
    ip -4 route del unreachable default metric 1
    ip -6 route del unreachable default metric 1
    ./tun_probe restored
    check_proxy
    ./rust_root_tun_dns
    echo 'PASS: dual-stack traffic, proxy and DNS after both default routes return'
    if [ "$no_go" = 1 ] && [ "$revision" -ge 39 ]; then
        # Only the two synthetic links in this namespace are changed. Keep
        # IPv4 live and measure the full supervisor path, including shell cost.
        wait_capture() {
            local count=0 present
            while :; do
                present=0
                if ip -6 route show table 20882 2>/dev/null | grep -q "^default dev $iface "; then present=1; fi
                [ "$present" != "$1" ] || return 0
                count=$((count+1))
                [ "$count" -lt 160 ] || return 1
                sleep 0.025
            done
        }
        original=$(cat "$trial_data/core.pid")
        ip -6 route del default via fd73:1::2 dev patha metric 500
        ip -6 route del default via fd73:2::2 dev pathb metric 50
        read -r stamp rest < /proc/uptime
        wait_capture 0
        echo "IPv6 capture withdrawn in $(elapsed_ms "$stamp") ms"
        check_proxy
        ip -6 route add default via fd73:2::2 dev pathb metric 50
        read -r stamp rest < /proc/uptime
        wait_capture 1
        echo "IPv6 capture restored in $(elapsed_ms "$stamp") ms"
        ( check_proxy && echo "SOCKS5 check complete by $(elapsed_ms "$stamp") ms" ) &
        proxy_check=$!
        ./rust_root_tun_dns
        echo "DNS checks complete by $(elapsed_ms "$stamp") ms"
        wait "$proxy_check"
        ./tun_probe restored
        [ "$(cat "$trial_data/core.pid")" = "$original" ]
        echo 'PASS: IPv6 loss and recovery preserved IPv4 proxy and the original TUN session'
    fi
    if [ "$mode" = early ] && [ "$no_go" = 1 ]; then
        # A third namespace is a tethered client, with no access to either uplink.
        unshare -n sleep 60 &
        client_pid=$!
        client() { nsenter -t "$client_pid" -n -- "$@"; }
        i=0
        while [ "$(readlink "/proc/$client_pid/ns/net")" = "$here" ]; do
            i=$((i+1)); [ "$i" -lt 100 ] || exit 1; sleep 0.02
        done
        ip link add ap_test type veth peer name sta_test
        ip link set sta_test netns "$client_pid"
        ip link set ap_test up
        client ip link set sta_test up
        ip addr add 192.168.42.1/24 dev ap_test
        ip -6 addr add fd73:42::1/64 dev ap_test nodad
        client ip addr add 192.168.42.2/24 dev sta_test
        client ip -6 addr add fd73:42::2/64 dev sta_test nodad
        client ip route add default via 192.168.42.1
        client ip -6 route add default via fd73:42::1
        echo 1 > /proc/sys/net/ipv4/ip_forward
        echo 1 > /proc/sys/net/ipv6/conf/all/forwarding
        (
            . "${control%/*}/hotspot.sh"
            IP=ip TABLE=20882
            identity=$(cat "$trial_data/core.pid")
            if [ "$revision" -ge 34 ]; then
                sh "$control" hotspot-on
                i=0
                until grep -Eq '^active(_ipv4)?$' "$trial_data/hotspot-state"; do
                    i=$((i+1))
                    if [ "$i" -gt 80 ]; then cat "$trial_data/hotspot-state" "$trial_data/hotspot-reason"; exit 1; fi
                    sleep 0.1
                done
            else
                for family in -4 -6; do hotspot_rule "$family" add ap_test; done
            fi
            before=$(proxy_download)
            [ "$(client curl -fsS --max-time 3 --noproxy '*' http://192.0.2.77:43893/trial)" = 'Root TUN proxy payload' ]
            [ "$(proxy_download)" -gt "$before" ]
            if [ "$(cat "$trial_data/hotspot-state" 2>/dev/null)" = active_ipv4 ]; then
                # The probe checks IPv4 UDP/TCP before its first IPv6 datagram.
                if client ./rust_root_tun_dns > client.log 2>&1; then exit 1; fi
                cat client.log
                grep -q '^UDP: DNS intercepted' client.log
                grep -q '^TCP: DNS intercepted' client.log
                ip6tables -nvxL MINCLASH_HOTSPOT | awk '$1+0 > 0 && /REJECT/ && /ap_test/ {ok=1} END {exit !ok}'
                echo 'PASS: IPv4 DNS and IPv6 rejection without NAT66'
            else
                client ./rust_root_tun_dns
                echo 'PASS: dual-stack tethered DNS'
            fi
            if [ "$revision" -ge 34 ]; then
                sh "$control" hotspot-off
                [ ! -e "$trial_data/hotspot-owned" ]
                cp hotspot-original.sh "${control%/*}/hotspot.sh"
            else
                for family in -4 -6; do hotspot_rule "$family" del ap_test; done
            fi
            [ "$(cat "$trial_data/core.pid")" = "$identity" ]
        )
        kill "$client_pid"
        wait "$client_pid" || :
        client_pid=
        echo 'PASS: tethered SOCKS5 and DNS preserved the Rust session'
    fi
    if [ "${MINCLASH_SOAK:-0}" -gt 0 ]; then
        identity=$(cat "$trial_data/core.pid")
        pid=${identity%% *}
        deadline=$(( $(cut -d. -f1 /proc/uptime) + MINCLASH_SOAK ))
        while :; do
            [ "$(cat "$trial_data/core.pid")" = "$identity" ]
            ./tun_probe restored
            check_proxy
            printf 'SAMPLE uptime=%s ' "$(cut -d' ' -f1 /proc/uptime)"
            awk '{print "cpu_ticks=" $14+$15, "rss_pages=" $24}' "/proc/$pid/stat"
            for field in status current_now voltage_now charge_counter temp; do
                file=/sys/class/power_supply/battery/$field
                if [ -r "$file" ]; then echo "$field=$(cat "$file")"; fi
            done
            remaining=$((deadline - $(cut -d. -f1 /proc/uptime)))
            [ "$remaining" -gt 0 ] || break
            if [ "$remaining" -gt 30 ]; then remaining=30; fi
            sleep "$remaining"
        done
    fi
fi
if [ "${CHECK_RUST_API_STATS:-1}" = 1 ]; then
    printf '%s\n' '{"version":2}' > protection.json
    if MINCLASH_PROTECTION_FILE="$PWD/protection.json" ./meow -t -d "$PWD" -f "$PWD/core.yaml" >protection.log 2>&1; then
        echo 'Android accepted a malformed protection policy'; exit 1
    fi
    grep -q 'invalid MinClash protection policy' protection.log
    statistics() { curl -fsS --max-time 3 --unix-socket "$socket" "http://localhost/minclash/statistics$1"; }
    stats=$(statistics '?details=1')
    printf '%s\n' "$stats" | grep -Eq '"uploadTotal":[1-9][0-9]*'
    printf '%s\n' "$stats" | grep -Eq '"downloadTotal":[1-9][0-9]*'
    printf '%s\n' "$stats" | grep -Eq '"connections":[0-9]+'
    session=$(printf '%s\n' "$stats" | sed -n 's/.*"session":"\([0-9a-f-]*\)".*/\1/p')
    [ -n "$session" ] && statistics '' | grep -q "\"session\":\"$session\""
    apps=$(statistics '?apps=1')
    printf '%s\n' "$apps" | grep -Eq '"apps":\[\{'
    if [ -n "$control" ]; then
        printf '%s\n' "$apps" | grep -Eq "\"uid\":$app_uid[,}]"
        echo 'PASS: Rust per-app traffic includes the verified Android UID'
    fi
    echo 'PASS: cumulative traffic, connection count and stable session reporting'
fi
if [ -n "$control" ]; then
    if [ "$mode" = warm ]; then
        rust_pid=$(cat "$trial_data/core.pid")
        sh "$control" keepalive-conservative
        printf '%s\n' "$app_package" | sh "$control" webrtc-set-apps
        sh "$control" webrtc-on
        state=$(sh "$control" status)
        printf '%s\n' "$state" | grep -q '^core_backend=rust$'
        printf '%s\n' "$state" | grep -q '^keepalive_mode=conservative$'
        printf '%s\n' "$state" | grep -q '^keepalive_active=off$'
        printf '%s\n' "$state" | grep -q '^webrtc_pending=1$'
        [ "$(cat "$trial_data/core.pid")" = "$rust_pid" ]
        check_keepalive_config true
        ./tun_probe webrtc "$app_uid" allow
        echo 'PASS: saving TCP keepalive and WebRTC rules preserves the active Rust session'
    fi
    sh "$control" stop
    cmp saved-profile.yaml "$trial_data/config.yaml"
    for family in -4 -6; do
        if ip "$family" rule show | grep -Eq '^(8795|8799|88(0[0-9]|10)):'; then
            echo 'Module left owned trial rules behind'; exit 1
        fi
    done
else
    kill "$core"
    wait "$core" || :
    core=
fi
if ip link show dev "$iface" >/dev/null 2>&1; then
    echo 'nonpersistent TUN survived core exit'; exit 1
fi
echo "PASS: Android Root TUN, TCP/UDP DNS hijack, default-route switch and teardown ($mode)"
if [ -n "$control" ]; then
    if [ "$no_go" = 1 ]; then exit 0; fi
    # The Go monitor expects Android's default policy when two physical paths
    # stay present. For rollback, keep one unambiguous uplink in this sandbox.
    ip link set patha down
    if [ "$mode" = warm ]; then
        start_rust
        i=0
        until started; do
            if [ "$i" -ge 150 ]; then cat "$log"; exit 1; fi
            i=$((i+1)); sleep 0.05
        done
        state=$(sh "$control" status)
        printf '%s\n' "$state" | grep -q '^core_backend=rust$'
        printf '%s\n' "$state" | grep -q '^keepalive_active=conservative$'
        printf '%s\n' "$state" | grep -q '^webrtc_active=1$'
        ./tun_probe webrtc "$app_uid" block
        ./tun_probe webrtc "$app_uid" root
        check_keepalive_config false 180 30
        { cat saved-profile.yaml; printf '\ndisable-keep-alive: true\nkeep-alive-idle: 15\nfind-process-mode: off\n'; } > keepalive-profile.yaml
        reload_profile keepalive-profile.yaml || { cat "$log"; exit 1; }
        check_keepalive_config false 180 30
        sh "$control" mode-direct
        ./tun_probe webrtc "$app_uid" block
        sh "$control" mode-rule
        reload_profile saved-profile.yaml || { cat "$log"; exit 1; }
        sh "$control" webrtc-off
        sh "$control" status | grep -q '^webrtc_pending=1$'
        ./tun_probe webrtc "$app_uid" block
        check_proxy || { cat "$log" peer-proxy.log; exit 1; }
        sh "$control" stop
        echo 'PASS: Rust activates TCP keepalive at the next start and retains it through profile reload'
        echo 'PASS: Rust WebRTC rules block only the selected app on both address families, including STUN on a reused UDP flow'
    fi
    if [ "$mode" = warm ] && [ -f "${control%/*}/rust-default" ]; then
        cp go-only-rule.yaml "$trial_data/config.yaml"
        sh "$control" start
        i=0
        until started; do
            if [ "$i" -ge 150 ]; then cat "$log"; exit 1; fi
            i=$((i+1)); sleep 0.05
        done
        sh "$control" status | grep -qx 'core_backend=go'
        grep -Fq "rules: failed to parse 'DSCP,8-15,REJECT' (strict mode)" "$log"
        cmp go-only-rule.yaml "$trial_data/config.yaml"
        check_proxy || { cat "$log" peer-proxy.log; exit 1; }
        sh "$control" stop
        cp saved-profile.yaml "$trial_data/config.yaml"
        echo 'PASS: normal startup picked Go for a rule Rust cannot parse'

        simulate_rust_start_failure
        sh "$control" start-rust
        i=0
        until [ "$(cat "$trial_data/state")" = retrying ]; do
            if [ "$i" -ge 100 ]; then cat "$log"; exit 1; fi
            i=$((i+1)); sleep 0.05
        done
        sh "$control" status | grep -qx 'core_backend=rust'
        grep -qx 'Simulated Rust startup failure' "$log"
        sh "$control" stop
        sh "$control" start
        wait_for_go_fallback
        check_proxy || { cat "$log" peer-proxy.log; exit 1; }
        cmp saved-profile.yaml "$trial_data/config.yaml"
        sh "$control" stop
        restore_rust_core
        echo 'PASS: automatic startup falls back to Go after Rust exits, and explicit Rust startup retries Rust'
    fi
    sh "$control" start-go
    i=0
    until started; do
        if [ "$i" -ge 150 ]; then cat "$log"; exit 1; fi
        i=$((i+1)); sleep 0.05
    done
    sh "$control" status | grep -q '^app_traffic=1$'
    sh "$control" status | grep -q '^core_backend=go$'
    check_proxy || { cat "$log" peer-proxy.log; exit 1; }
    sh "$control" stop
    echo 'PASS: Go compatibility start preserved the profile'
fi
