#!/system/bin/sh
# USB root on NX769J only. Interrupts Wi-Fi and uses two public HTTPS probes.
# Run from Git Bash: adb -s SERIAL shell sh -s -- --wifi-cycle < tests/android-wifi-recovery.sh
# Optional MARKED_WATCH is the absolute path of the trusted test binary
# compiled from marked-route-watch.c. Use only on a dedicated USB test phone.
# Optional second argument --trace requires tcpdump. Output contains only
# the two test names as labels, no raw packets, addresses or other domains.
set -eu
[ "${1:-}" = --wifi-cycle ] || exit 2
watch=${MARKED_WATCH:-}
if [ -n "$watch" ]; then
  [ -x "$watch" ] && [ -f "$watch" ] || exit 2
fi
trace=0
case "${2:-}" in
  --trace) trace=1; command -v tcpdump >/dev/null ;;
  '') ;;
  *) exit 2 ;;
esac
[ "$(id -u)" = 0 ]
[ "$(getprop ro.product.model)" = NX769J ]
cd /data/adb/minclash
[ "$(settings get global wifi_on)" = 1 ]
[ "$(settings get global mobile_data)" = 1 ]
[ "$(cat hotspot-state)" = off ]
[ "$(cat state)" = running ]
[ "$(getprop sys.usb.state)" = adb ]
old=$(cat core.pid)
stamp() { read -r t rest < /proc/uptime; echo "$t"; }
route_now() { ip -4 rule | grep "fwmark 0x0/0xffff iif lo lookup" | head -1 | sed "s/.*lookup //;s/ .*//"; }
# Dual Wi-Fi devices may bring the network up on wlan0 or wlan1.
on_wifi() { case "$(route_now)" in wlan[0-9]*) return 0 ;; esac; return 1; }
on_wifi
probe() {
  start=$(stamp)
  rc=0
  res=$(curl -sI -o /dev/null --max-time 3 -w "%{http_code} dns=%{time_namelookup} tcp=%{time_connect} tls=%{time_appconnect} first=%{time_starttransfer}" "$2") || rc=$?
  echo "$phase $1 start=$start end=$(stamp) rc=$rc $res"
  # Classify early TLS failures with wifi_recovery_report.py using the
  # timestamped core log. Offline controls are expected to fail.
  case "$phase:$rc" in offline:*|early:35) return 0 ;; esac
  [ "$rc" = 0 ] && [ "${res%% *}" = 200 ]
}
both() {
  probe bd https://www.baidu.com/ &
  p=$!
  fail=0
  probe cf https://cdnjs.cloudflare.com/ajax/libs/jquery/3.7.1/jquery.min.js || fail=1
  wait "$p" || fail=1
  return "$fail"
}
check_validation() {
  j=0
  while [ "$j" -lt 18 ]; do
    if dumpsys connectivity | grep "NetworkAgentInfo.*WIFI" | grep "CONNECTED" | head -1 | grep -q "VALIDATED"; then
      echo "validated=$(stamp)"; return
    fi
    j=$((j+1)); sleep 0.2
  done
  echo "validation_not_seen"
}
marked() {
  ip -4 route get 1.1.1.1 mark 0x1000000 2>/dev/null | grep -q 'dev wlan[0-9]* '
}
marked
phase=baseline
both
failed=0
trap 'exit 130' HUP INT TERM
for round in 1 2 3 4 5; do
  on_wifi
  [ "$(cat hotspot-state)" = off ]
  trap "svc wifi enable" EXIT
  dumpsys power | grep 'mWakefulness=' | head -1
  echo "round=$round wifi_off=$(stamp)"
  svc wifi disable
  sleep 1
  echo "offline=$(stamp) state=$(cat state) route=$(route_now)"
  [ -z "$(route_now)" ] || exit 3
  phase=offline
  both
  echo "offline_tun6=$(ip -6 route show table 20882 | grep -c default)"
  if [ "$trace" = 1 ]; then
    (timeout 8 tcpdump -l -ni any -tt -vv "udp port 53" 2>/dev/null | awk '
      $1~/^[0-9]+\.[0-9]+$/ && ($2=="minclash0" || $2~/^wlan[0-9]+$/) && / IP6 / {
        for(i=1;i<NF;i++) {
          if ($i!="A?" && $i!="AAAA?") continue
          if ($(i+1)!="www.baidu.com." && $(i+1)!="cdnjs.cloudflare.com.") continue
          label=($(i+1)=="www.baidu.com."?"bd":"cf")
          print $1,$2,"v6",($0~/ q: /?"response":"request"),$i,label
          if ($0!~/ q: /) {
            if ($2~/^wlan/) leaked=1
            else seen[label]=1
          }
        }
      }
      END {
        if (leaked) {print "FAIL: test DNS observed on Wi-Fi"; exit 8}
        if (!seen["bd"] || !seen["cf"]) {print "INCONCLUSIVE: missing IPv6 DNS witness"; exit 9}
      }') &
    cap=$!
    sleep 0.2
  fi
  if [ -n "$watch" ]; then
    before=$(wc -l < core.log)
    "$watch" &
    watcher=$!
    (timeout 5 ip -ts monitor route | awk '
      /^\[/ && /default/ && /dev minclash0 / && /table 20882/ {
        print $1,"tun_default",(/Deleted/?"del":"add"),(/pref (low|medium|high)/?"6":"unknown")
      }
      /^\[/ && !/Deleted/ && /default/ && /dev wlan[0-9]+ / {
        print $1,"wlan_default",(/via [^ ]*:/?"6":"4")
      }') &
    mon=$!
  fi
  echo "wifi_on=$(stamp)"
  svc wifi enable
  i=0
  limit=90; interval=0.08
  if [ -n "$watch" ]; then limit=300; interval=0.01; fi
  until on_wifi; do
    i=$((i+1)); [ "$i" -lt "$limit" ] || exit 4
    sleep "$interval"
  done
  echo "route=$(stamp) state=$(cat state) dev=$(route_now)"
  trap - EXIT
  phase=early
  both &
  b=$!
  check_validation &
  cv=$!
  (for k in 1 2 3 4; do echo "snap=$(stamp) tun6=$(ip -6 route show table 20882 | grep -c default) wifi6=$(ip -6 route show table "$(route_now)" 2>/dev/null | grep -c default) rule6=$(ip -6 rule | grep -c 'lookup 20882')"; sleep 0.4; done) &
  snaps=$!
  (
    n=0
    until marked; do
      n=$((n+1)); [ "$n" -lt 60 ] || exit 6
      sleep 0.02
    done
    echo "marked4=$(stamp) state=$(cat state)"
    phase=ready
    both
  ) &
  ready=$!
  sleep 0.55
  echo "recheck=$(stamp) state=$(cat state)"
  phase=recheck
  both || failed=1
  wait "$b" || failed=1
  wait "$ready" || failed=1
  wait "$cv"; wait "$snaps"
  if [ "$trace" = 1 ]; then wait "$cap" || failed=1; fi
  [ "$old" = "$(cat core.pid)" ] || exit 5
  if [ -n "$watch" ]; then
    wait "$mon"; wait "$watcher" || failed=1
    # Include late dial errors from the core's five-second budget.
    sleep 3
    if [ "$(wc -l < core.log)" -lt "$before" ]; then
      echo "INCONCLUSIVE: core log rotated"
      failed=1
    else
      tail -n "+$((before+1))" core.log | awk '
        /www[.]baidu[.]com:443|cdnjs[.]cloudflare[.]com:443/ {
          if (!match($0,/[0-9]+-[0-9]+-[0-9]+T[0-9:.]+Z/)) next
          print substr($0,RSTART,RLENGTH),(/baidu/?"bd":"cf"),
                (/unreachable/?"unreachable":(/timed out/?"timeout":(/dial error/?"other_error":"matched"))),
                (/DIRECT/?"direct":"proxy")
        }'
    fi
  fi
  sleep 1
done
echo "end $(cat state) $(route_now)"
[ "$(cat state)" = running ] && on_wifi || exit 7
exit "$failed"
