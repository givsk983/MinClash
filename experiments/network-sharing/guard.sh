#!/system/bin/sh
# 共享侧失效阻断原型，在主机手机上以 Root 运行。仅供实验，未接入模块。
#
#   adb -s "$HOST" shell "su -c 'sh -s on wlan2'" < experiments/network-sharing/guard.sh
#   ... sh -s check wlan2    规则完整时返回 0
#   ... sh -s off            撤除全部阻断规则
#
# 对给定下游，只放行进入共享 TUN 的转发，其余转发和直达手机 53 端口的查询一律拒绝。
# 规则按接口名匹配，不依赖内核、TUN 或接口是否存在，可在热点打开前预装。
# MinClash 要求 MINCLASH_HOTSPOT 是 FORWARD 的第一条，否则会反复重装，
# 因此阻断排在它后面。它撤除后，阻断自动成为第一条。
# 规则不跨重启保留。重启手机即可清除。
set -uf
TUN=${TUN:-minclash0}
FWD=MINCLASH_GUARD_FWD
IN=MINCLASH_GUARD_IN
OWNER=MINCLASH_HOTSPOT

die() { echo "$*" >&2; exit 1; }
fw() { # 地址族 参数
    case "$1" in 4) t=iptables ;; *) t=ip6tables ;; esac
    shift
    "$t" -w 2 -t filter "$@"
}

# 上游接口上的转发回包也从该接口进入，误加阻断会切断其他共享方式。
validate() {
    [ $# -gt 0 ] || die '请给出下游接口名，例如 wlan2。'
    for dev in "$@"; do
        case "$dev" in ''|*[!A-Za-z0-9_.-]*|????????????????*) die "接口名无效：$dev" ;; esac
        [ "$dev" != "$TUN" ] && [ "$dev" != lo ] || die "不能阻断 $dev。"
        for family in -4 -6; do
            routes=$(ip "$family" route show table all default dev "$dev" 2>/dev/null) || routes=
            [ -z "$routes" ] || die "$dev 有默认路由，是上游接口，未加阻断。"
        done
    done
}

body() { # 地址族 接口...
    reject=icmp-port-unreachable
    [ "$1" = 4 ] || reject=icmp6-adm-prohibited
    shift
    for dev in "$@"; do
        echo "-A $FWD -i $dev -o $TUN -j RETURN"
        echo "-A $FWD -i $dev -j REJECT --reject-with $reject"
        for proto in udp tcp; do
            echo "-A $IN -i $dev -p $proto -m $proto --dport 53 -j REJECT --reject-with $reject"
        done
    done
}

# FORWARD 中阻断应在的位置：紧跟 MINCLASH_HOTSPOT，没有它时为第一条。
slot() {
    [ "$(printf '%s\n' "$1" | grep -m 1 '^-A FORWARD ')" = "-A FORWARD -j $OWNER" ] && echo 2 || echo 1
}

placed() { # 地址族。跳转须各有一条，且之前没有其他规则。
    rules=$(fw "$1" -S FORWARD) && input=$(fw "$1" -S INPUT) || return 1
    [ "$(printf '%s\n' "$rules" | grep -c -- "^-A FORWARD -j $FWD\$")" = 1 ] &&
        [ "$(printf '%s\n' "$rules" | grep '^-A FORWARD ' | sed -n "$(slot "$rules")p")" = "-A FORWARD -j $FWD" ] &&
        [ "$(printf '%s\n' "$input" | grep -c -- "^-A INPUT -j $IN\$")" = 1 ] &&
        [ "$(printf '%s\n' "$input" | grep -m 1 '^-A INPUT ')" = "-A INPUT -j $IN" ]
}

complete() { # 地址族 接口...
    family=$1; shift
    have=$(fw "$family" -S "$FWD" 2>/dev/null && fw "$family" -S "$IN" 2>/dev/null) || return 1
    want=$(body "$family" "$@")
    [ "$(printf '%s\n' "$have" | grep '^-A ' | sort)" = "$(printf '%s\n' "$want" | sort)" ] && placed "$family"
}

install() { # 地址族 接口...
    family=$1; shift
    complete "$family" "$@" && return 0
    rules=$(fw "$family" -S FORWARD) && input=$(fw "$family" -S INPUT) || return 1
    restore=iptables-restore
    [ "$family" = 4 ] || restore=ip6tables-restore
    # 整批一次提交，新旧规则之间没有空档。
    {
        echo '*filter'
        echo ":$FWD - [0:0]"
        echo ":$IN - [0:0]"
        body "$family" "$@"
        printf '%s\n' "$rules" | grep -- "^-A FORWARD -j $FWD\$" | sed 's/^-A/-D/'
        printf '%s\n' "$input" | grep -- "^-A INPUT -j $IN\$" | sed 's/^-A/-D/'
        echo "-I FORWARD $(slot "$rules") -j $FWD"
        echo "-I INPUT 1 -j $IN"
        echo COMMIT
    } | "$restore" -w 2 --noflush || return 1
    complete "$family" "$@"
}

remove() { # 地址族
    rules=$(fw "$1" -S) || return 1
    for spec in "FORWARD $FWD" "INPUT $IN"; do
        parent=${spec% *}; chain=${spec#* }
        n=$(printf '%s\n' "$rules" | grep -c -- "^-A $parent -j $chain\$")
        while [ "$n" -gt 0 ]; do fw "$1" -D "$parent" -j "$chain" || return 1; n=$((n - 1)); done
        if printf '%s\n' "$rules" | grep -q "^-N $chain\$"; then
            fw "$1" -F "$chain" && fw "$1" -X "$chain" || return 1
        fi
    done
}

action=${1:-}
[ $# = 0 ] || shift
bad=
case "$action" in
    on)
        validate "$@"
        # 某一族失败时保留另一族，并如实报告。
        for f in 4 6; do install "$f" "$@" || bad="$bad IPv$f"; done
        [ -z "$bad" ] || die "保护未就绪：$bad"
        echo "已阻断：$*" ;;
    check)
        validate "$@"
        for f in 4 6; do complete "$f" "$@" || bad="$bad IPv$f"; done
        [ -z "$bad" ] || die "规则不完整：$bad"
        echo "规则完整：$*" ;;
    off)
        for f in 4 6; do remove "$f" || bad="$bad IPv$f"; done
        [ -z "$bad" ] || die "未能撤除：$bad"
        echo '已撤除阻断' ;;
    *) die '用法：guard.sh on <下游接口>... | check <下游接口>... | off' ;;
esac
