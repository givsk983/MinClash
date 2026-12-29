#!/system/bin/sh
# 双内核空闲内存对比（阶段 0）。需要 Root，在手机上运行，约 45 秒。
#
#   sh dual-core-memory.sh run
#
# 前提是 MinClash 已在运行。脚本用同一份 meow 程序，在独立网络命名空间中依次启动
# 小型配置和同规模配置（约 4300 条规则、60 个假节点），比较两个内核并存时的内存。
#
# 隔离方式：
# - 新网络命名空间没有任何联网接口，测试内核不能联网，也看不到现有 TUN 和路由。
#   内核固定要求网卡名为 minclash0，该网卡只存在于测试命名空间。
# - 使用 /data/local/tmp 下新建的私有目录和控制套接字，结束后删除。
# - 不读取现有配置内容，不向现有内核发送请求，不启动私人解析，不改系统设置。
# - 测试内核最多存活 45 秒。即使本脚本被强杀，看护子进程也会按时结束它。
# 结果只代表空闲状态，不含连接、测速和代理流量。
set -uf
umask 077
export LC_ALL=C
PROC=${DUAL_PROC:-/proc}
DATA=${DUAL_DATA:-/data/adb/minclash}
TMP=${DUAL_TMP:-/data/local/tmp}
IP=${DUAL_IP:-/system/bin/ip}
UNSHARE=${DUAL_UNSHARE:-unshare}
SHELL_BIN=${DUAL_SHELL:-/system/bin/sh}
SETTLE=${DUAL_SETTLE:-8}
LIFETIME=45

die() { echo "失败：$*" >&2; exit 1; }

stamp_of() { # PID，输出进程启动时间
    local stat
    stat=$(cat "$PROC/$1/stat" 2>/dev/null) || return 1
    set -- ${stat##*) }
    [ "$#" -ge 20 ] && [ "$1" != Z ] && printf '%s\n' "${20}"
}
same_process() { # PID 启动时间
    kill -0 "$1" 2>/dev/null && [ "$(stamp_of "$1")" = "$2" ]
}

# 在新网络命名空间内执行，最终 exec 为 meow，因此 PID 保持不变。
inner() {
    local dir=$1 core=$2 self=$$ stamp
    cd "$dir" || exit 1
    [ "$(readlink "$PROC/$self/ns/net")" != "$(readlink "$PROC/1/ns/net")" ] || { echo '未进入独立网络'; exit 1; }
    [ -z "$("$IP" -o link show up)" ] || { echo '独立网络中存在已启用的接口'; exit 1; }
    stamp=$(stamp_of "$self") || exit 1
    # 看护进程核对启动时间，不会误杀复用同一 PID 的进程。
    (
        trap '' HUP
        left=$LIFETIME
        while same_process "$self" "$stamp"; do
            if [ "$left" -le 0 ]; then kill -KILL "$self"; break; fi
            left=$((left - 1))
            sleep 1
        done
    ) </dev/null >/dev/null 2>&1 &
    unset MINCLASH_PROTECTION_FILE MINCLASH_DNS_DIR MINCLASH_DNS_HELPER MINCLASH_WEBRTC_APPS MINCLASH_TCP_KEEPALIVE
    export MINCLASH_MODULE_TRIAL=1 MINCLASH_GAME_COMPAT=0 LD_LIBRARY_PATH="${core%/*}"
    exec "$core" -d "$dir" -f "$dir/profile.yaml" --ext-ctl-unix "$dir/control.sock"
}

write_profile() { # 规则数 节点数
    # 节点使用文档保留地址，不含真实信息。TUN 字段与 App 固定模板一致。
    awk -v rules="$1" -v nodes="$2" 'BEGIN {
        print "mode: rule\nlog-level: warning\nipv6: true"
        print "dns:\n  enable: true\n  enhanced-mode: fake-ip\n  fake-ip-range: 198.18.0.1/16"
        print "  nameserver: [\"https://192.0.2.53/dns-query#DIRECT\"]"
        print "tun:\n  enable: true\n  device: minclash0"
        print "  inet6-address: [\"fdfe:dcba:9876::1/126\"]"
        print "  auto-route: true\n  auto-detect-interface: true\n  strict-route: true"
        print "  iproute2-table-index: 20882\n  iproute2-rule-index: 8800\n  dns-hijack: [\"any:53\"]"
        print "proxies:"
        for (i = 1; i <= nodes; i++)
            printf "  - {name: Node%d, type: socks5, server: 192.0.2.%d, port: 1080}\n", i, i
        print "proxy-groups:\n  - name: Proxy\n    type: select\n    proxies:"
        for (i = 1; i <= nodes; i++) printf "      - Node%d\n", i
        print "rules:"
        for (i = 1; i <= rules; i++) {
            if (i % 5) printf "  - DOMAIN-SUFFIX,site%05d.example-zone.test,Proxy\n", i
            else printf "  - IP-CIDR,10.%d.%d.0/24,DIRECT,no-resolve\n", int(i / 250), i % 250
        }
        print "  - MATCH,Proxy"
    }' > "$dir/profile.yaml"
}

memory_of() { # PID，输出 PSS 匿名 文件 已换出，单位 KiB
    awk '/^Pss:/{p=$2} /^Pss_Anon:/{a=$2} /^Pss_File:/{f=$2} /^SwapPss:/{s=$2; seen=1}
        END { if (!seen || p == "") exit 1; print p, a + 0, f + 0, s + 0 }' "$PROC/$1/smaps_rollup" 2>/dev/null
}

sample() { # 标签 次数
    local count=0 row
    while [ "$count" -lt "$2" ]; do
        [ "$count" = 0 ] || sleep 2
        same_process "$live" "$live_stamp" || die '现有内核在测试期间发生变化，结果作废。'
        row=$(memory_of "$live") || die '无法读取现有内核内存。'
        echo "$1 live $row" >> "$dir/samples"
        if [ -n "$test_pid" ]; then
            same_process "$test_pid" "$test_stamp" || { tail -n 5 "$dir/core.log" >&2; die '测试内核提前退出。'; }
            row=$(memory_of "$test_pid") || die '无法读取测试内核内存。'
            echo "$1 test $row" >> "$dir/samples"
        fi
        count=$((count + 1))
    done
}

ready() {
    local reply
    [ -S "$dir/control.sock" ] || return 1
    reply=$(printf 'GET /version HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n' |
        "${core%/*}/socket-request" "$dir/control.sock" 2>/dev/null) || return 1
    case "$reply" in 'HTTP/1.0 200 '*|'HTTP/1.1 200 '*) return 0 ;; *) return 1 ;; esac
}

start_test() {
    local count=0
    rm -f "$dir/control.sock"
    "$UNSHARE" -n "$SHELL_BIN" "$script" _inner "$dir" "$core" </dev/null > "$dir/core.log" 2>&1 &
    test_pid=$!
    until test_stamp=$(stamp_of "$test_pid"); do
        [ "$count" -lt 20 ] || die '无法确认测试内核身份。'
        count=$((count + 1))
        sleep 0.1
    done
    count=0
    until ready; do
        if [ "$count" -ge 60 ] || ! same_process "$test_pid" "$test_stamp"; then
            tail -n 5 "$dir/core.log" >&2
            die '测试内核未能启动。'
        fi
        count=$((count + 1))
        sleep 0.2
    done
    [ "$(readlink "$PROC/$test_pid/ns/net")" != "$(readlink "$PROC/$live/ns/net")" ] || die '测试内核未隔离。'
}

stop_test() {
    local count=0
    [ -n "$test_pid" ] || return 0
    # 这是尚未回收的直接子进程，wait 之前 PID 不会被复用。
    kill -TERM "$test_pid" 2>/dev/null
    while stamp_of "$test_pid" >/dev/null && kill -0 "$test_pid" 2>/dev/null && [ "$count" -lt 20 ]; do
        sleep 0.2
        count=$((count + 1))
    done
    kill -KILL "$test_pid" 2>/dev/null
    wait "$test_pid" 2>/dev/null
    test_pid= test_stamp=
}

cleanup() { # 退出状态
    trap - EXIT
    trap '' HUP INT TERM
    stop_test
    case "$dir" in "$TMP"/minclash-dualcore.????????) rm -rf -- "$dir" ;; esac
    exit "$1"
}

# 现有实例的身份、网卡和策略规则，用于证明测试前后未变。
fingerprint() {
    cat "$DATA/core.pid" "$DATA/daemon.pid" 2>/dev/null
    "$IP" -o link show dev minclash0 2>/dev/null | cut -d: -f1
    "$IP" -4 rule show 2>/dev/null | grep -E '^(879[5-9]|880[0-9]|8810):'
    "$IP" -6 rule show 2>/dev/null | grep -E '^(879[5-9]|880[0-9]|8810):'
}

report() {
    awk '
        { n[$1,$2]++; for (i = 3; i <= 6; i++) v[$1,$2,i] += $i }
        function mean(tag, who, i) { return n[tag,who] ? v[tag,who,i] / n[tag,who] / 1024 : 0 }
        function total(tag, who) { return mean(tag, who, 3) + mean(tag, who, 6) }
        function row(name, tag, who) {
            printf "%s  PSS %.1f（匿名 %.1f，文件 %.1f）+ 已换出 %.1f = %.1f MiB\n", name,
                mean(tag, who, 3), mean(tag, who, 4), mean(tag, who, 5), mean(tag, who, 6), total(tag, who)
        }
        END {
            row("现有内核，单独运行        ", "before", "live")
            for (k = 1; k <= 2; k++) {
                tag = k == 1 ? "small" : "large"
                name = k == 1 ? "小型配置" : "同规模配置"
                print ""
                row("现有内核，与" name "并存", tag, "live")
                row("测试内核，" name, tag, "test")
                printf "两个内核合计比单独运行增加 %.1f MiB\n",
                    total(tag, "live") + total(tag, "test") - total("before", "live")
            }
            print ""
            row("现有内核，测试结束后      ", "after", "live")
        }' "$dir/samples"
}

run() {
    local boot free before
    dir= test_pid= test_stamp=
    [ -n "${DUAL_PROC:-}" ] || [ "$(id -u)" = 0 ] || die '需要 Root 权限。'
    read -r live live_stamp boot _ < "$DATA/core.pid" 2>/dev/null || die 'MinClash 未运行。'
    case "$live$live_stamp" in *[!0-9]*|'') die '内核记录无效。' ;; esac
    [ "$boot" = "$(cat "$PROC/sys/kernel/random/boot_id")" ] && same_process "$live" "$live_stamp" ||
        die 'MinClash 未运行。'
    core=$(readlink "$PROC/$live/exe") || die '无法定位内核程序。'
    # 必须是同一个文件，两个进程才会共享程序页。
    case "$core" in */bin/meow) ;; *) die '当前运行的不是 Rust 内核。' ;; esac
    [ -x "$core" ] && [ -x "${core%/*}/socket-request" ] || die '运行组件不完整。'
    free=$(awk '/^MemAvailable:/{print $2}' "$PROC/meminfo")
    [ "${free:-0}" -ge 1048576 ] || die '可用内存不足 1 GiB，暂不测试。'
    dir=$(mktemp -d "$TMP/minclash-dualcore.XXXXXXXX") || die '无法创建临时目录。'
    trap 'cleanup "$?"' EXIT
    trap 'cleanup 1' HUP INT TERM
    before=$(fingerprint)

    sample before 2
    for tag in small large; do
        if [ "$tag" = small ]; then write_profile 20 3; else write_profile 4300 60; fi || die '无法生成测试配置。'
        start_test
        sleep "$SETTLE"
        sample "$tag" 3
        awk -v tag="$tag" '/^VmHWM:/{printf "%s %.1f\n", tag, $2 / 1024}' "$PROC/$test_pid/status" >> "$dir/peaks"
        stop_test
    done
    sample after 1
    report
    awk '{printf "%s内核启动以来的物理内存峰值 %.1f MiB\n", ($1 == "small" ? "\n小型配置" : "同规模配置"), $2}' "$dir/peaks"
    [ "$before" = "$(fingerprint)" ] || die '测试期间现有实例的身份、网卡或策略规则有变化，请检查。'
    echo '现有内核、守护进程、网卡和策略规则在测试前后一致。'
}

case "$0" in /*) script=$0 ;; *) script=$PWD/$0 ;; esac
case "${1:-}" in
    run) run ;;
    _inner) inner "$2" "$3" ;;
    *) die '用法：sh dual-core-memory.sh run' ;;
esac
