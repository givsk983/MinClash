#!/system/bin/sh
# 热点泄漏时间线，在主机手机上以 Root 运行，只读，不留文件。与 leak-check.sh run 同时使用。
#   adb -s "$HOST" shell "su -c 'sh -s 30 wlan2'" < experiments/network-sharing/leak-timeline.sh
# 参数为秒数和下游接口。约每 0.2 秒采样，仅在变化时输出。数字是累计包数，
# 「绕过」继续增加即有流量未经 MinClash 出网，「接管」归零表示接管规则被撤除。
down=${2:-wlan2}
end=$(($(date +%s) + ${1:-30})); last=
while [ $(date +%s) -lt $end ]; do
    counts=$(for f in iptables ip6tables; do for c in tetherctrl_counters MINCLASH_HOTSPOT MINCLASH_GUARD_FWD MINCLASH_GUARD_IN; do
        echo "C $f $c"; $f -w 1 -t filter -nvxL $c 2>/dev/null
    done; done | awk -v down="$down" '
        $1 == "C" { family = $2 == "iptables" ? 4 : 6; chain = $3; next }
        $1 ~ /^[0-9]+$/ {
            for (i = 5; i <= NF; i++) if ($i ~ /^(0\.0\.0\.0\/0|::\/0)$/) break
            if (i > NF || $(i - 2) != down || (chain ~ /GUARD/ && $3 == "RETURN")) next
            kind = chain == "tetherctrl_counters" ? "native" : ($3 == "ACCEPT" ? "tun" : "reject")
            n[kind, family] += $1
        }
        END { printf "绕过4=%d 接管4=%d 拒绝4=%d 绕过6=%d 拒绝6=%d", n["native", 4], n["tun", 4], n["reject", 4], n["native", 6], n["reject", 6] }')
    now="热点=$([ -e "/sys/class/net/$down" ] && echo 1 || echo 0) TUN=$([ -e /sys/class/net/minclash0 ] && echo 1 || echo 0) 状态=$(cat /data/adb/minclash/hotspot-state) $counts"
    [ "$now" = "$last" ] || { echo "$(date +%T.%N | cut -c1-12) $now"; last=$now; }
    sleep 0.1
done
