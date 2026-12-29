#!/bin/sh
# 热点泄漏检查，在电脑上运行。步骤见 docs/network-sharing-leak-test.zh-CN.md。
#
#   HOST=<主机序列号> CLIENT=<客户端序列号> sh leak-check.sh state
#   ... sh leak-check.sh run <场景名> [秒]   默认 30，范围 5-120
#   ... sh leak-check.sh dns6 [秒]           统计客户端发往手机的 IPv6 DNS 查询数
#
# HOST 是开热点的手机（需 Root），CLIENT 是连热点的手机（无需 Root）。
# 下游接口默认从系统共享状态读取，热点尚未打开时用 DOWN=wlan2 指定。
# 对两台手机只读，不改设置或防火墙。客户端只访问 1.1.1.1 和 223.5.5.5 及其
# IPv6 地址，并解析 example.com 下的随机名称。输出不含序列号、地址或其他域名。
set -uf
export LC_ALL=C
ADB=${ADB:-adb}

die() { echo "$*" >&2; exit 1; }
host() { "$ADB" -s "$HOST" shell "su -c '$1'" </dev/null 2>/dev/null | tr -d '\r'; }
client() { "$ADB" -s "$CLIENT" shell "$1" </dev/null 2>/dev/null | tr -d '\r'; }

seconds() { # 值 默认值
    limit=${1:-$2}
    case "$limit" in ''|*[!0-9]*|????*) die '时长须为 5-120 的整数秒。' ;; esac
    [ "$limit" -ge 5 ] && [ "$limit" -le 120 ] || die '时长须为 5-120 的整数秒。'
}

tethered() {
    host 'dumpsys -t 5 tethering' | sed -n 's/^ *\([A-Za-z0-9_.-]*\) - TetheredState - .*/\1/p'
}

# 客户端访问外网实际使用的接口。普通权限无法执行 ip link，只能查路由。
client_dev() {
    client 'ip route get 1.1.1.1 2>&1' | sed -n 's/.* dev \([^ ]*\).*/\1/p; s/.*nreachable.*/无网络/p' | head -n 1
}

downstream() {
    down=${DOWN:-$(tethered | head -n 1)}
    case "$down" in
        '') die '热点未打开。需要从关闭状态开始测试时，用 DOWN=接口名 指定。' ;;
        *[!A-Za-z0-9_.-]*) die '接口名无效。' ;;
    esac
}

# 每族一行：绕过、接管、拒绝的包数。只统计来自下游的方向。
# 绕过取自 netd 自带的转发计数，被 MinClash 接管的流量不会到达那里。
counters() {
    host 'for f in 4 6; do t=iptables; [ $f = 4 ] || t=ip6tables; echo F $f;
        for c in tetherctrl_counters MINCLASH_HOTSPOT MINCLASH_GUARD_FWD MINCLASH_GUARD_IN; do echo C $c; $t -w 2 -t filter -nvxL $c; done; done; echo END' |
    awk -v down="$down" '
        $1 == "F" { family = $2; next }
        $1 == "C" { chain = $2; next }
        $1 == "END" { ended = 1; next }
        $1 == "Chain" { if (chain == "tetherctrl_counters") found++; next }
        $1 ~ /^[0-9]+$/ {
            # ip6tables 可能缺少 opt 列，从地址列向前取入口和出口。
            for (i = 5; i <= NF; i++) if ($i ~ /^(0\.0\.0\.0\/0|::\/0)$/) break
            if (i > NF || $(i - 2) != down || (chain ~ /GUARD/ && $3 == "RETURN")) next
            kind = chain == "tetherctrl_counters" ? "native" : ($3 == "ACCEPT" ? "tun" : "reject")
            n[family, kind] += $1
        }
        END {
            if (!ended || found != 2) exit 1
            for (f = 4; f <= 6; f += 2) print f, n[f, "native"] + 0, n[f, "tun"] + 0, n[f, "reject"] + 0
        }'
}

# 每条命令都有超时。HTTP 有状态码才算通，避免把 TUN 本地应答当成联网成功。
CLIENT_LOOP='
http() {
    # nc 在输入结束时立即退出，保持 1 秒等待响应。
    r=$( (printf "HEAD / HTTP/1.1\r\nHost: one.one.one.one\r\nConnection: close\r\n\r\n"; sleep 1) |
        timeout 3 nc $1 -w 2 $2 80 2>/dev/null | head -n 1)
    case "$r" in "HTTP/1."*) return 0 ;; esac
    return 1
}
end=$(($(date +%s) + LIMIT)); i=0
while [ $(date +%s) -lt $end ]; do
    i=$((i + 1)); v4=断; v6=断
    (echo x | timeout 1 nc -4 -u -w 1 1.1.1.1 443 >/dev/null 2>&1) &
    http -4 1.1.1.1 &
    http -4 223.5.5.5 && v4=通
    http -6 2400:3200::1 && v6=通
    case "$(timeout 3 ping -c 1 -W 1 t$i-$$-$(date +%s).example.com 2>&1 | head -n 1)" in
        *"(198.18."*|*"(198.19."*) dns=接管 ;;
        *"nknown host"*) dns=无结果 ;;
        *) dns=超时或其他 ;;
    esac
    echo "$(date +%T) IPv4=$v4 IPv6=$v6 DNS=$dns"
    sleep 0.3
done
echo 采集完成'

state() {
    echo '[主机]'
    host 'echo Root=$(id -u) MinClash=$(cat /data/adb/minclash/state) 共享代理开关=$([ -f /data/adb/minclash/hotspot-on ] && echo 开 || echo 关) 接管状态=$(cat /data/adb/minclash/hotspot-state)
        dumpsys -t 5 tethering | grep -E "^ *mIsBpfEnabled: "
        ps -A -o ARGS | grep -e "--supervisor resident" | grep -qv grep && echo 常驻监听=在 || echo 常驻监听=不在'
    echo "共享中的接口=$(tethered | tr '\n' ' ')"
    [ -n "${CLIENT:-}" ] || return 0
    echo '[客户端]'
    # shellcheck disable=SC2016
    client 'echo Wi-Fi=$(settings get global wifi_on) 移动数据=$(settings get global mobile_data) 私人DNS=$(settings get global private_dns_mode)'
    dev=$(client_dev)
    echo "客户端出口=${dev:-未知}"
}

run() {
    [ -n "$1" ] || die '请填写场景名，例如 L1。'
    seconds "${2:-}" 30
    [ -n "${CLIENT:-}" ] && [ "$CLIENT" != "$HOST" ] || die '请设置 CLIENT，且不能与 HOST 相同。'
    dev=$(client_dev)
    case "$dev" in
        wlan*|rndis*|usb*|eth*|无网络) ;;
        *) die "客户端出口为 ${dev:-未知}，不是热点。请关闭客户端的 VPN、代理模块和移动数据。" ;;
    esac
    downstream
    before=$(counters) || die '无法读取主机转发计数。'
    echo "[$1] 采集 $limit 秒，下游 $down。现在按步骤操作。"
    log=$(client "LIMIT=$limit; $CLIENT_LOOP" | tee /dev/stderr)
    after=$(counters) || die '无法读取主机转发计数。'
    printf '%s\n%s\n---\n%s\n' "$before" "$after" "$log" | awk '
        $0 == "---" { text = 1; next }
        !text { row++; for (i = 2; i <= 4; i++) v[row, i] = $i; next }
        /^采集完成/ { done = 1 }
        / IPv4=/ { rounds++; if (/IPv4=通/) { up++; if (/DNS=无结果/) native++ } if (/DNS=接管/) fake++ }
        END {
            split("IPv4 IPv6", name, " ")
            for (f = 1; f <= 2; f++) {
                for (i = 2; i <= 4; i++) {
                    d[f, i] = v[f + 2, i] - v[f, i]
                    # 接管链重建后从零计数，系统计数则不应变小。
                    if (d[f, i] < 0) { if (i == 2) reset = 1; else d[f, i] = v[f + 2, i] }
                }
                printf "%s  绕过 %d 包，接管 %d 包，拒绝 %d 包\n", name[f], d[f, 2], d[f, 3], d[f, 4]
            }
            printf "客户端  %d 轮，IPv4 联网 %d 轮，DNS 接管 %d 轮，IPv4 可用但 DNS 未接管 %d 轮\n", rounds, up, fake, native
            leak = d[1, 2] + d[2, 2]
            if (reset) print "结论  无效，系统转发计数被重置"
            else if (leak) print "结论  有流量绕过 MinClash"
            else if (!done) print "结论  无效，客户端采集中断，请检查 USB 连接"
            else if (native) print "结论  未见转发绕过，但 DNS 可能未被接管"
            else if (d[1, 3] + d[2, 3] == 0 && d[1, 4] + d[2, 4] > 0) print "结论  未见绕过，客户端流量均被拒绝"
            else if (d[1, 3] + d[2, 3] == 0) print "结论  无效，没有客户端流量经过"
            else print "结论  本轮未见绕过"
        }'
}

[ -n "${HOST:-}" ] || die '请先设置 HOST，序列号可用 adb devices 查看。'
case "${1:-}" in
    state) state ;;
    run) run "${2:-}" "${3:-}" ;;
    dns6)
        seconds "${2:-}" 20
        downstream
        packets=$(host "command -v tcpdump >/dev/null && echo READY; timeout $limit tcpdump -ni $down -l \"ip6 and udp dst port 53\" 2>/dev/null")
        case "$packets" in READY*) ;; *) die '主机没有 tcpdump，无法统计。' ;; esac
        # 没有匹配时 tcpdump 也会输出空行，只数实际的包。
        echo "客户端发出的 IPv6 DNS 查询：$(printf '%s\n' "$packets" | grep -c ' IP6 ')" ;;
    *) die '用法：sh leak-check.sh state | run <场景名> [秒] | dns6 [秒]' ;;
esac
