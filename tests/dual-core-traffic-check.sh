#!/system/bin/sh
# Both cores carry traffic at once. Stopping, crashing or reloading one must
# not interrupt the other. About 40 seconds.
# Run alone under unshare -n -m in a fresh directory with meow,
# libc++_shared.so, dual_core_flow (tests/dual_core_flow.rs) and share-lab.sh.
#
# This script installs the client rules itself: those of
# module-src/hotspot_firewall.rs for the share target, plus the fallback route
# of module-src/share.rs. OLD_DNS=1 uses the phone's DNS target without that
# route. A stopped share core then lets client DNS fall through to minclash0,
# whose subnet holds 198.18.0.2, and the test must fail.
. ./share-lab.sh
start_share() {
    rm -f share/control.sock
    MINCLASH_INSTANCE=share ./meow -d "$PWD/share" -f "$PWD/share/profile.yaml" --ext-ctl-unix "$PWD/share/control.sock" >> share/core.log 2>&1 & share=$!
    await share; tun_ready minclash1 20883
}
hotspot
start_phone; start_share

phone_rules
for family in -4 -6; do
    ip "$family" rule add pref 8796 iif minclash1 lookup 97
    ip "$family" rule add pref 8797 iif ap0 lookup 97
    ip "$family" rule add pref 8798 iif ap0 lookup 20883
done
DNS_TARGET=198.19.0.2
if [ "${OLD_DNS:-0}" = 1 ]; then DNS_TARGET=198.18.0.2; else
    # Never continue to the phone's tables. Clients still have to time out.
    for family in -4 -6; do ip "$family" route add unreachable default metric 9999 table 20883; done
fi
for proto in udp tcp; do
    iptables -w 2 -t nat -A PREROUTING -i ap0 -p "$proto" --dport 53 -j DNAT --to-destination "$DNS_TARGET"
done

echo "== each side alone"
a=$(used 1) b=$(used 2) t=$(tun_bytes minclash0)
client_flow 2 steady || fail 'client traffic alone'
[ "$(used 1)" = "$a" ] && [ "$(used 2)" -gt "$((b + 1000000))" ] || fail 'client traffic did not use only P2'
[ "$(($(tun_bytes minclash0) - t))" -lt 5000 ] || fail 'client traffic crossed the phone TUN'
a=$(used 1) b=$(used 2) t=$(tun_bytes minclash1)
local_flow 2 steady || fail 'phone traffic alone'
[ "$(used 2)" = "$b" ] && [ "$(used 1)" -gt "$((a + 1000000))" ] || fail 'phone traffic did not use only P1'
[ "$(($(tun_bytes minclash1) - t))" -lt 5000 ] || fail 'phone traffic crossed the share TUN'

echo "== both together, nothing stopped"
client_flow 5 steady > client.log 2>&1 & flow1=$!
local_flow 5 steady > local.log 2>&1 & flow2=$!
wait "$flow1" || { cat client.log; fail 'client baseline'; }
wait "$flow2" || { cat local.log; fail 'phone baseline'; }
flow1= flow2=; cat client.log local.log

disturb() { # victim PID-variable
    sleep 1; echo "$(now) reload $1"; reload "$1"
    for signal in TERM KILL; do
        sleep 1.5; echo "$(now) $signal $1"
        eval "pid=\$$1"; kill -"$signal" "$pid"; wait "$pid" 2>/dev/null || :
        sleep 1; "start_$1"; echo "$(now) $1 is back"
    done
}
echo "== phone core disturbed"
client_flow 10 steady > client.log 2>&1 & flow1=$!
local_flow 10 broken > local.log 2>&1 & flow2=$!
disturb phone
wait "$flow1" || { cat client.log; fail 'the phone core interrupted the client'; }
wait "$flow2" || { cat local.log; fail 'control: phone traffic did not notice its core stopping'; }
flow1= flow2=; cat client.log local.log
local_flow 1 steady > local.log 2>&1 || { cat local.log; fail 'phone traffic did not recover'; }

echo "== share core disturbed"
local_flow 10 steady > local.log 2>&1 & flow1=$!
client_flow 10 broken > client.log 2>&1 & flow2=$!
disturb share
wait "$flow1" || { cat local.log; fail 'the share core interrupted the phone'; }
wait "$flow2" || { cat client.log; fail 'control: client traffic did not notice its core stopping'; }
flow1= flow2=; cat local.log client.log
if grep -q 'is not in 198.19' client.log; then fail 'the phone core answered client DNS'; fi
client_flow 1 steady > client.log 2>&1 || { cat client.log; fail 'client traffic did not recover'; }
echo "== share core stays down"
kill -KILL "$share"; wait "$share" 2>/dev/null || :; share=
t=$(tun_bytes minclash0) u=$(tun_bytes patha)
client_flow 1 broken > client.log 2>&1 || { cat client.log; fail 'client traffic continued without the share core'; }
t=$(($(tun_bytes minclash0) - t)) u=$(($(tun_bytes patha) - u))
echo "phone TUN $t bytes, uplink $u bytes"
# A few ICMP errors for the client match rule 8801 and enter minclash0.
[ "$t" -lt 5000 ] || fail 'client traffic moved to the phone core'
[ "$u" -lt 5000 ] || fail 'client traffic bypassed the proxy'
echo 'PASS: both cores carried traffic through their own nodes, and neither interrupted the other'
