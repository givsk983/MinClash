#!/system/bin/sh
# H10-05. Dedicated USB test phone only. A reload may drop unrelated flows.
# Requires the saved profile to match the active session. No disk profile writes.
set -eu
[ "${1:-}" = --reload-same-profile ] || exit 2
[ "$(id -u)" = 0 ]
[ "$(getprop sys.usb.state)" = adb ]
cd /data/adb/minclash
sock=$(sh /data/adb/modules/minclash/control.sh runtime-dir)/bin/socket-request
exec 9>action.lock
flock -n 9 9>&9
session=$(cat core.pid)
tun=$(cat /sys/class/net/minclash0/ifindex)
saved=$(sha256sum config.yaml protection.json mode)
check() {
  [ "$(cat state)" = running ]
  [ "$(cat hotspot-state)" = off ]
  [ "$(cat mode)" = rule ]
  grep -qx 'mode: rule' config.yaml
  [ "$session" = "$(cat core.pid)" ]
  [ "$tun" = "$(cat /sys/class/net/minclash0/ifindex)" ]
  [ "$saved" = "$(sha256sum config.yaml protection.json mode)" ]
  # Dual Wi-Fi phones may be on wlan1.
  ip -4 rule | grep -Eq 'fwmark 0x0/0xffff iif lo lookup wlan[0-9]+'
}
url=https://cdnjs.cloudflare.com/ajax/libs/jquery/3.7.1/jquery.min.js
profile=$PWD/config.yaml
read -r core _ < core.pid
# meow-rs v0.34 reloads only the startup -f file or paths inside -d.
if tr '\0' '\n' < "/proc/$core/cmdline" | grep -qx "$PWD/rust-trial/profile.yaml"; then
  profile=$PWD/rust-trial/profile.yaml
fi
body="{\"path\":\"$profile\"}"
stamp() { read -r t rest </proc/uptime; echo "$t"; }
for phase in idle reload idle reload; do
  check
  echo "$phase start=$(stamp)"
  curl -sSI --max-time 5 --rate 1/3s -o /dev/null -o /dev/null \
    -w 'http=%{http_code} new=%{num_connects} first=%{time_starttransfer} total=%{time_total}\n' "$url" "$url" &
  pid=$!
  sleep 1.35
  echo "change=$(stamp)"
  if [ "$phase" = reload ]; then
    response=$(printf 'PUT /configs HTTP/1.0\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s' "${#body}" "$body" |
      "$sock" "$PWD/control.sock")
    case "$response" in HTTP/1.?\ 204*) ;; *) wait "$pid" || :; exit 3 ;; esac
  fi
  echo "ack=$(stamp)"
  wait "$pid"
  check
done
