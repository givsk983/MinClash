#!/system/bin/sh
# 网络共享信号时序探针（阶段 0，SH11）。需要 Root，在手机上运行。
#
#   sh probe.sh start [秒]    后台采集，默认 60，范围 10-600。每次只测一个场景
#   sh probe.sh mark <名称>   写入操作标记，仅限字母、数字、点、下划线和连字符
#   sh probe.sh stop          提前结束
#
# 只读取路由、策略规则、接口、系统共享状态和加速设置，不修改网络或 MinClash。
# 仅写入 /data/local/tmp/minclash-share-probe，并尝试把自身移到根 cgroup，
# 避免切换 USB 功能重启 adbd 时被一起结束。
# 只记录解析后的白名单字段，不记录 IP、MAC、SSID、应用 UID 或原始系统输出。
set -uf
umask 022
export LC_ALL=C
IP=${PROBE_IP:-/system/bin/ip}
DUMPSYS=${PROBE_DUMPSYS:-/system/bin/dumpsys}
base=${PROBE_ROOT:-/data/local/tmp}/minclash-share-probe

die() { echo "$*" >&2; exit 1; }

# 结果写入变量，避免每个事件都创建子进程。
now() {
    if [ -n "${EPOCHREALTIME:-}" ]; then t=$EPOCHREALTIME
    elif [ -r /proc/uptime ]; then read -r t _ < /proc/uptime
    else t=$(date +%s)
    fi
}
uptime_now() {
    if [ -r /proc/uptime ]; then read -r up _ < /proc/uptime; else up=$(date +%s); fi
}
emit() { printf '%s %s\n' "$t" "$*" >> "$dir/events.log"; }

# 接口名等标识只允许安全字符，其余一律记为 invalid。
token() {
    word=${1%%@*}
    word=${word%:}
    case "$word" in ''|*[!A-Za-z0-9_.-]*) word=invalid ;; esac
}

value_after() { # 关键字 字段...
    word=
    key=$1
    shift
    while [ "$#" -ge 2 ]; do
        if [ "$1" = "$key" ]; then token "$2"; return 0; fi
        shift
    done
    return 1
}

# 来源为 live4、live6（实时事件）或 base4、base6（开始时的快照）。
record() {
    local src=$1 action=add pref target dev kind
    shift
    if [ "${1:-}" = Deleted ]; then action=del; shift; fi
    case "${1:-}" in
        ''|link/*) return 0 ;;
        [0-9]*:)
            pref=${1%:}
            case "$pref" in *[!0-9]*) return 0 ;; esac
            case "${2:-}" in
                from|not)
                    # 仅保留指定了入接口的规则，不记录按 UID 区分的规则。
                    case " $* " in *" uidrange "*) return 0 ;; esac
                    value_after iif "$@" || return 0
                    dev=$word
                    [ "$dev" != lo ] || return 0
                    if value_after lookup "$@"; then target=$word; else target=other; fi
                    emit "$src" rule "$action" "pref=$pref" "iif=$dev" "lookup=$target" ;;
                *)
                    token "${2:-}"
                    dev=$word
                    if value_after state "$@"; then target=$word; else target=UNKNOWN; fi
                    emit "$src" link "$action" "dev=$dev" "state=$target" ;;
            esac ;;
        default)
            value_after dev "$@" || return 0
            dev=$word
            if value_after table "$@"; then target=$word; else target=main; fi
            emit "$src" route "$action" "dev=$dev" "table=$target" kind=default ;;
        [0-9a-f]*[.:]*)
            value_after table "$@" || return 0
            case "$word" in 97|local_network) ;; *) return 0 ;; esac
            value_after dev "$@" || return 0
            emit "$src" route "$action" "dev=$word" table=97 kind=lan ;;
    esac
    return 0
}

follow() { # 地址族
    local line
    while IFS= read -r line; do
        now
        record "live$1" $line
        # 主进程被强杀时也不会无限期记录。
        if [ -e "$dir/stop" ] || [ -e "$dir/done" ]; then break; fi
    done < "$dir/fifo$1"
}

snapshot() { # 地址族 对象 参数...
    local family=$1 line
    shift
    "$IP" "-$family" "$@" 2>/dev/null </dev/null | while IFS= read -r line; do
        now
        record "base$family" $line
    done
}

describe() { # 接口的硬件特征，每个接口记录一次
    local dev=$1 path=/sys/class/net/$1 wifi=0 bridge=0 bus=none members= item
    case " $described " in *" $dev "*) return 0 ;; esac
    [ -d "$path" ] || return 0
    described="$described $dev"
    if [ -e "$path/phy80211" ] || [ -e "$path/wireless" ]; then wifi=1; fi
    if [ -d "$path/bridge" ]; then
        bridge=1
        for item in $(ls "$path/brif" 2>/dev/null); do token "$item"; members="$members,$word"; done
    fi
    item=$(readlink "$path/device/subsystem" 2>/dev/null) && { token "${item##*/}"; bus=$word; }
    now
    emit iface "dev=$dev" "wifi=$wifi" "bridge=$bridge" "members=${members#,}" "bus=$bus"
}

last_state= last_start=- described= regexes=0
sample() {
    local begin output line state= upstream= bpf=unknown item
    now
    begin=$t
    # 原始输出含客户端信息，只经管道过滤，不落盘。
    output=$("$DUMPSYS" -t 5 tethering 2>/dev/null </dev/null | grep -E \
        '^ *[^ ]+ - [A-Za-z]+State - lastError = |^ *Current upstream interface|^ *mIsBpfEnabled: |^ *tetherable(Usb|Ncm|Wifi|WifiP2p|Bluetooth)Regexs: ')
    now
    while IFS= read -r line; do
        set -- $line
        case "$line" in
            *' - lastError = '*)
                token "$1"
                item=$word
                token "$3"
                state="$state,$item:$word" ;;
            *'Current upstream interface'*)
                shift 3
                for item in "$@"; do
                    item=${item#[\[\{]}
                    item=${item%[\]\}]}
                    token "${item%,}"
                    upstream="$upstream,$word"
                done ;;
            *mIsBpfEnabled:*) token "${2:-}"; bpf=$word ;;
            *Regexs:*)
                # 系统内置的接口名模式，用于核对类型。
                if [ "$regexes" = 0 ]; then emit pattern "$@"; fi ;;
        esac
    done <<LINES
$output
LINES
    regexes=1
    if [ -z "$output" ]; then state=,unavailable:unavailable; fi
    state="ifaces=${state#,} upstream=${upstream#,} bpf=$bpf"
    if [ "$state" != "$last_state" ]; then
        # 实际变化发生在 after 与本行时间之间。
        emit tether "after=$last_start" $state
        last_state=$state
        for item in $(printf '%s' "${state%% *}" | sed 's/^ifaces=//; s/:[A-Za-z]*//g; s/,/ /g'); do
            describe "$item"
        done
    fi
    last_start=$begin
    uptime_now
    now
    emit clock "uptime=$up"
}

context() {
    local release=unknown sdk=unknown hardware=unknown flag=unknown hotspot=0 state=none owned=0 clock=date
    local data=${PROBE_DATA:-/data/adb/minclash}
    if [ -x /system/bin/getprop ]; then
        token "$(/system/bin/getprop ro.build.version.release)"; release=$word
        token "$(/system/bin/getprop ro.build.version.sdk)"; sdk=$word
    fi
    if [ -x /system/bin/settings ]; then
        token "$(/system/bin/settings get global tether_offload_disabled 2>/dev/null </dev/null)"; hardware=$word
    fi
    if [ -x /system/bin/device_config ]; then
        token "$(/system/bin/device_config get connectivity override_tether_enable_bpf_offload 2>/dev/null </dev/null)"
        flag=$word
    fi
    [ ! -f "$data/hotspot-on" ] || hotspot=1
    [ ! -f "$data/hotspot-owned" ] || owned=1
    if [ -f "$data/state" ]; then token "$(cat "$data/state" 2>/dev/null)"; state=$word; fi
    if [ -n "${EPOCHREALTIME:-}" ]; then clock=epoch; elif [ -r /proc/uptime ]; then clock=uptime; fi
    now
    emit context format=1 "clock=$clock" "android=$release" "sdk=$sdk" "offload_disabled=$hardware" \
        "bpf_override=$flag" "minclash=$state" "hotspot_on=$hotspot" "hotspot_owned=$owned" "cgroup=$cgroup"
}

finish() {
    trap - EXIT
    # 仅结束本次启动的监听进程。
    for pid in $m4 $m6; do kill "$pid" 2>/dev/null; done
    for pid in $r4 $r6; do wait "$pid" 2>/dev/null; done
    rm -f "$dir/fifo4" "$dir/fifo6"
    now
    if grep -qi 'buffer' "$dir/errors" 2>/dev/null; then emit fault overrun
    elif [ -s "$dir/errors" ]; then emit fault stderr
    fi
    emit end "reason=$1"
    : > "$dir/done"
}

run() {
    dir=$1
    local limit=$2 begin alive=1
    cgroup=unchanged m4= m6= r4= r6=
    trap '' HUP
    for path in /sys/fs/cgroup/cgroup.procs /acct/cgroup.procs; do
        if [ -w "$path" ] && echo $$ 2>/dev/null > "$path"; then cgroup=root; fi
    done
    echo $$ > "$dir/pid"
    mkfifo "$dir/fifo4" "$dir/fifo6" || exit 1
    trap 'finish failed' EXIT
    trap 'exit 1' INT TERM
    follow 4 & r4=$!
    follow 6 & r6=$!
    # 每族一个进程，保证同族的路由与规则事件顺序不变。
    "$IP" -4 monitor link route rule > "$dir/fifo4" 2>> "$dir/errors" </dev/null & m4=$!
    "$IP" -6 monitor route rule > "$dir/fifo6" 2>> "$dir/errors" </dev/null & m6=$!
    sleep 0.3
    context
    for family in 4 6; do
        snapshot "$family" rule show
        snapshot "$family" route show table all
    done
    sample
    kill -0 "$m4" 2>/dev/null && kill -0 "$m6" 2>/dev/null || { now; emit fault monitor; exit 1; }
    now
    emit ready
    : > "$dir/ready"
    uptime_now
    begin=${up%%.*}
    while [ ! -e "$dir/stop" ]; do
        uptime_now
        [ "$((${up%%.*} - begin))" -lt "$limit" ] || break
        sleep 0.4
        sample
        if [ "$alive" = 1 ] && ! { kill -0 "$m4" 2>/dev/null && kill -0 "$m6" 2>/dev/null; }; then
            alive=0
            now
            emit fault monitor
        fi
    done
    finish complete
}

current() { # 最近一次仍在运行的采集
    [ -f "$base/latest" ] && read -r name < "$base/latest" || return 1
    case "$name" in run-*[!0-9-]*|'') return 1 ;; run-*) ;; *) return 1 ;; esac
    dir=$base/$name
    [ -f "$dir/pid" ] && [ ! -e "$dir/done" ] && read -r pid < "$dir/pid" || return 1
    case "$pid" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$pid" 2>/dev/null || return 1
    # 避免 PID 复用时误认。
    [ ! -r "/proc/$pid/cmdline" ] || grep -q "$name" "/proc/$pid/cmdline"
}

await() { # 文件 次数
    local count=0
    until [ -e "$1" ]; do
        [ "$count" -lt "$2" ] && [ ! -e "$dir/done" ] || return 1
        sleep 0.2
        count=$((count + 1))
    done
}

case "${1:-}" in
    start)
        limit=${2:-60}
        case "$limit" in ''|*[!0-9]*|????*) die '时长须为 10-600 的整数秒。' ;; esac
        [ "$limit" -ge 10 ] && [ "$limit" -le 600 ] || die '时长须为 10-600 的整数秒。'
        [ -n "${PROBE_ROOT:-}" ] || [ "$(id -u)" = 0 ] || die '需要 Root 权限。'
        [ -x "$IP" ] && [ -x "$DUMPSYS" ] || die '缺少 ip 或 dumpsys 命令。'
        [ ! -L "$base" ] && mkdir -p "$base" || die '无法使用输出目录。'
        ! current || die "已有采集正在运行：$dir"
        name=run-$(date +%Y%m%d-%H%M%S)
        dir=$base/$name
        mkdir "$dir" || die '无法创建输出目录，请稍后重试。'
        echo "$name" > "$base/latest"
        launch=nohup
        if command -v setsid >/dev/null 2>&1; then launch=setsid; fi
        "$launch" "${PROBE_SHELL:-/system/bin/sh}" "$0" _run "$dir" "$limit" </dev/null >/dev/null 2>> "$dir/errors" &
        await "$dir/ready" 75 || die "采集未能启动，请查看 $dir"
        echo "已开始，$limit 秒后自动结束。现在可以操作热点或 USB 共享，请保持屏幕亮起。"
        echo "输出：$dir/events.log" ;;
    mark)
        current || die '没有正在运行的采集。'
        case "${2:-}" in ''|*[!A-Za-z0-9_.-]*) die '标记仅限字母、数字、点、下划线和连字符。' ;; esac
        now
        emit mark "name=$2" ;;
    stop)
        current || die '没有正在运行的采集。'
        : > "$dir/stop"
        await "$dir/done" 60 || [ -e "$dir/done" ] || die "采集尚未结束，请稍后查看 $dir"
        echo "已结束：$dir/events.log" ;;
    _run) run "$2" "$3" ;;
    *) die '用法：sh probe.sh start [秒] | mark <名称> | stop' ;;
esac
