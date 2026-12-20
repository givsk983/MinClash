# Called via authorized su. Only a verified, App-bundled archive may be installed.
set -e
umask 077
export PATH=/system/bin:/system/xbin
fail() { echo "$*" >&2; exit 1; }
data=/data/adb/minclash
target=$data/standalone
[ ! -e /data/adb/modules/minclash ] && [ ! -L /data/adb/modules/minclash ] &&
    [ ! -e /data/adb/modules_update/minclash ] && [ ! -L /data/adb/modules_update/minclash ] ||
    fail '检测到管理器模块或待生效更新，不能同时使用独立模式。'
[ ! -L "$data" ] && [ ! -L "$target" ] || fail '独立目录异常。'
mkdir -p "$data"
chmod 700 "$data"
exec 9>"$data/action.lock"
flock -n 9 9>&9 || fail '模块操作进行中或系统缺少 flock。'
exec 7>"$data/profile-validation.lock"
flock -n 7 7>&7 || fail '配置校验进行中，请稍后重试。'
if [ -e "$target" ]; then
    [ -f "$target/.app-managed" ] || fail '目录不属于 MinClash 独立模式。'
    state=$(sh "$target/control.sh" status)
    echo "$state" | grep -qx state=stopped || fail '请先停止 TUN。'
fi
[ ! -e "$data/hotspot-on" ] || fail '请先关闭热点共享代理。'
[ ! -e "$data/protection-owned" ] || fail '已有防泄漏策略，请在原管理器中处理。'
if [ "$operation" = remove ]; then
    [ -f "$target/.app-managed" ] || fail '未找到独立安装。'
    rm -rf "$target"
    exit 0
fi
case ",$(getprop ro.product.cpu.abilist)," in
    *,arm64-v8a,*) ;;
    *) fail '独立模式需要 ARM64。' ;;
esac
for tool in awk cat chmod cmp grep head ip mktemp mv nohup sed sha256sum sort stat tail timeout toybox unzip; do
    [ -x "/system/bin/$tool" ] || fail "独立模式缺少系统命令 $tool"
done
[ -c /dev/tun ] || [ -c /dev/net/tun ] || fail '系统缺少 TUN 设备。'
stage=$(mktemp -d "$data/install.XXXXXXXX")
cleanup() {
    if [ -d "$stage/previous" ] && [ ! -e "$target" ]; then
        mv "$stage/previous" "$target" || return 1
    fi
    rm -rf "$stage"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
next=$stage/next
mkdir "$next"
cat > "$stage/module.zip"
digest=$(sha256sum "$stage/module.zip")
[ "${digest%% *}" = "$expected" ] || fail '模块传输校验失败，请检查 su 是否支持二进制标准输入。'
unzip -q "$stage/module.zip" -d "$next"
grep -qx id=minclash "$next/module.prop"
chmod 700 "$next"/*.sh "$next"/bin/*
: > "$next/.app-managed"
[ ! -f "$target/.boot-on" ] || : > "$next/.boot-on"
[ "$("$next/bin/live-profile" --protocol)" = 1 ] || fail '系统不允许执行模块程序。'
state=$(sh "$next/control.sh" status)
echo "$state" | grep -qx state=stopped && echo "$state" | grep -qx app_managed=1 ||
    fail '独立模式检查失败。请检查系统命令和内置模块版本。'
if [ -d "$target" ]; then mv "$target" "$stage/previous"; fi
mv "$next" "$target" || fail '独立模块更新失败。'
