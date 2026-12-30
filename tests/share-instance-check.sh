#!/system/bin/sh
# Two cores side by side: the phone instance and MINCLASH_INSTANCE=share.
# Run under unshare -n -m in a fresh directory with meow and libc++_shared.so.
set -eu
umask 077
[ "$(readlink /proc/self/ns/net)" != "$(readlink /proc/1/ns/net)" ] || exit 2
[ -z "$(ip -o link show up)" ] || exit 2
# sysfs shows the network namespace that mounted it. Replace it only where the
# mount cannot propagate back to the phone.
[ "$(readlink /proc/self/ns/mnt)" != "$(readlink /proc/1/ns/mnt)" ] || exit 2
mount --make-rprivate / 2>/dev/null || mount -o rprivate none / || exit 2
if grep -q ' shared:' /proc/self/mountinfo; then echo 'mounts are still shared' >&2; exit 2; fi
mount -t sysfs sysfs /sys
[ ! -e /sys/class/net/minclash0 ] || exit 2
ip link set lo up
export MINCLASH_MODULE_TRIAL=1 LD_LIBRARY_PATH="$PWD"
unset MINCLASH_INSTANCE MINCLASH_PROTECTION_FILE MINCLASH_GAME_COMPAT MINCLASH_WEBRTC_APPS \
    MINCLASH_DNS_DIR MINCLASH_DNS_HELPER MINCLASH_TCP_KEEPALIVE
local_pid= share_pid=
trap 'for p in $local_pid $share_pid; do kill -KILL "$p" 2>/dev/null || :; done' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }

mkdir phone share
cat > phone/profile.yaml <<'YAML'
mode: rule
ipv6: true
dns:
  enable: true
  enhanced-mode: fake-ip
  fake-ip-range: 198.18.0.1/16
  nameserver: ['https://192.0.2.53/dns-query#DIRECT']
tun:
  enable: true
  device: minclash0
  inet6-address: ['fdfe:dcba:9876::1/126']
  auto-route: true
  auto-detect-interface: true
  strict-route: true
  iproute2-table-index: 20882
  iproute2-rule-index: 8800
  dns-hijack: ['any:53']
rules: ['MATCH,DIRECT']
YAML
# The fake-IP range stays at the phone's value: the core must replace it.
sed -e 's/minclash0/minclash1/' -e 's/9876::1/9877::1/' -e 's/20882/20883/' \
    -e 's/index: 8800/index: 8796/' phone/profile.yaml > share/profile.yaml

ok() { "$@" > check.log 2>&1 || { cat check.log; fail "refused: $*"; }; }
refused() { # expected message, command
    want=$1; shift
    if "$@" > check.log 2>&1; then fail "accepted: $*"; fi
    grep -q "$want" check.log || { cat check.log; fail "wrong reason: $*"; }
}
phone="./meow -t -d $PWD/phone -f"
shared="env MINCLASH_INSTANCE=share ./meow -t -d $PWD/share -f"
ok $phone "$PWD/phone/profile.yaml"
ok $shared "$PWD/share/profile.yaml"
refused 'minclash0 TUN' $phone "$PWD/share/profile.yaml"
refused 'minclash1 TUN' $shared "$PWD/phone/profile.yaml"
refused 'unknown MinClash instance' env MINCLASH_INSTANCE=minclash1 $phone "$PWD/phone/profile.yaml"
refused 'requires the Root module' env MINCLASH_MODULE_TRIAL=0 $shared "$PWD/share/profile.yaml"
for key in MINCLASH_PROTECTION_FILE MINCLASH_GAME_COMPAT MINCLASH_WEBRTC_APPS; do
    refused "does not accept $key" env "$key=1" $shared "$PWD/share/profile.yaml"
done
for edit in 's/20883/20882/' 's/8796/8800/'; do
    sed "$edit" share/profile.yaml > share/bad.yaml
    refused 'routing policy' $shared "$PWD/share/bad.yaml"
done
sed 's/9877::1/9876::1/' share/profile.yaml > share/bad.yaml
refused 'needs the addresses' $shared "$PWD/share/bad.yaml"
sed "s|inet6-address|inet4-address: 198.18.0.1/30\n  inet6-address|" share/profile.yaml > share/bad.yaml
refused 'needs the addresses' $shared "$PWD/share/bad.yaml"

api() { sock=$1; shift; curl -fsS -m 3 --unix-socket "$PWD/$sock/control.sock" "$@"; }
wait_core() { # name PID
    i=0
    until api "$1" http://localhost/version >/dev/null 2>&1; do
        i=$((i+1))
        if [ "$i" -gt 100 ] || ! kill -0 "$2"; then cat "$1/core.log"; fail "$1 did not start"; fi
        sleep 0.05
    done
}
start_phone() {
    rm -f phone/control.sock
    ./meow -d "$PWD/phone" -f "$PWD/phone/profile.yaml" --ext-ctl-unix "$PWD/phone/control.sock" > phone/core.log 2>&1 &
    local_pid=$!; wait_core phone "$local_pid"
}
start_share() {
    rm -f share/control.sock
    MINCLASH_INSTANCE=share ./meow -d "$PWD/share" -f "$PWD/share/profile.yaml" --ext-ctl-unix "$PWD/share/control.sock" > share/core.log 2>&1 &
    share_pid=$!; wait_core share "$share_pid"
}
has() { ip -o addr show dev "$1" | grep -q " $2 " || { ip addr; fail "$1 lacks $2"; }; }
phone_up() { has minclash0 198.18.0.1/30; has minclash0 fdfe:dcba:9876::1/126; api phone http://localhost/version >/dev/null; }
share_up() { has minclash1 198.19.0.1/30; has minclash1 fdfe:dcba:9877::1/126; api share http://localhost/version >/dev/null; }
gone() { if ip link show "$1" >/dev/null 2>&1; then fail "$1 left behind"; fi; }

start_phone; start_share; phone_up; share_up
api share 'http://localhost/minclash/overview?counters=1' | grep -q '"rx"'
# Reloading the wrong profile must not move the share core onto the phone's TUN.
if api share -X PUT -H 'Content-Type: application/json' -d "{\"path\":\"$PWD/phone/profile.yaml\"}" \
    'http://localhost/configs?force=true' >/dev/null 2>&1; then fail 'share core loaded the phone profile'; fi
phone_up; share_up
for signal in TERM KILL; do
    kill -"$signal" "$share_pid"; wait "$share_pid" 2>/dev/null || :
    share_pid=; gone minclash1; phone_up
    start_share; phone_up; share_up
    kill -"$signal" "$local_pid"; wait "$local_pid" 2>/dev/null || :
    local_pid=; gone minclash0; share_up
    start_phone; phone_up; share_up
done
echo 'PASS: fixed instances, cross-instance profiles refused, stop and crash of either core leave the other running'
