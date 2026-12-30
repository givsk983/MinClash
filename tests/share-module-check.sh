#!/system/bin/sh
# Independent sharing through the packaged module: switches, exclusions, boot,
# component switches, disabling and uninstalling. About 70 seconds.
# Run alone under unshare -n -m in a fresh directory with share-lab.sh,
# share-module-lab.sh, dual_core_flow and runtime/ (an unpacked runtime ZIP).
. ./share-module-lab.sh
snapshot() {
    for family in -4 -6; do ip "$family" rule | grep -v '^21000:'; ip "$family" route show table 20883; done
    for tool in iptables ip6tables; do
        for table in filter nat; do "$tool" -w 2 -t "$table" -S 2>/dev/null || :; done
    done
    ip -o link show dev minclash1 2>/dev/null || :
    offload
}
clean() { [ "$before" = "$(snapshot)" ] || { snapshot; bail "$1: something was left behind"; }; }
flow() { client_flow 1 steady > client.log 2>&1 || { cat client.log; bail "$1: no client traffic"; }; }
core_of() { readlink "/proc/$(get core)/exe"; }
before=$(snapshot)

echo '== off until it is asked for'
[ "$(ctl "$A" status | grep '^share' | tr '\n' ' ')" = 'share=1 share_profile=0 share_blocking=1 share_enabled=0 share_state=off ' ] || bail 'wrong idle status'
ctl "$A" boot; ctl "$A" hotspot-off
[ ! -e "$S" ] || bail 'a directory appeared without a request'
refused 准备配置 ctl "$A" share-on
mkdir -p "$S"; echo 'not: [a profile' > "$S/config.yaml"
refused 未通过校验 ctl "$A" share-on
[ ! -e "$S/on" ] && [ "$(offload)" = '0 null' ] || bail 'a refused start changed something'
cp share/profile.yaml "$S/config.yaml"
for policy in '{"version":1,"apps":["a.b"],"strictDns":false,"dnsProxy":"","bootstrap":false}' '{'; do
    echo "$policy" > $D/protection.json; refused 防泄漏 ctl "$A" share-on
done
# A saved policy that protects nothing. It stays for the rest of the test.
echo '{"version":1,"apps":null,"strictDns":false,"dnsProxy":"","bootstrap":false}' > $D/protection.json

echo '== exclusion in both directions'
ctl "$A" hotspot-on || bail 'the existing mode does not start'
refused 热点共享代理 ctl "$A" share-on
ctl "$A" hotspot-off; clean 'existing mode'
ctl "$A" share-on || bail 'does not start'
[ "$(offload)" = '1 false' ] || bail 'acceleration is still on'
refused 独立网络共享 ctl "$A" hotspot-on
refused 独立网络共享 ctl "$A" protection-set
[ ! -e $D/hotspot-on ] && grep -q '"apps":null' $D/protection.json || bail 'a refusal left a switch on'
until_is state waiting; hotspot; until_is state $UP; flow start
core=$(get core)

echo '== the phone session does not touch it'
cp phone/profile.yaml $D/config.yaml; : > $D/boot-off
ctl "$A" start || bail 'the phone core does not start'
n=0; until ctl "$A" status | grep -qx core_running=1; do n=$((n+1)); [ "$n" -lt 50 ] || bail 'no phone core'; sleep 0.1; done
sleep 4 # more than one pass of the phone supervisor
[ "$(offload)" = '1 false' ] || bail 'the phone session restored acceleration'
[ "$(get core)" = "$core" ] && [ "$(get state)" = $UP ] || bail 'starting the phone disturbed the share'
flow 'both running'
ctl "$A" stop || bail 'the phone does not stop'
[ "$(get core)" = "$core" ] && [ "$(get state)" = $UP ] || bail 'stopping the phone disturbed the share'
flow 'phone stopped'

echo '== blocking switch'
guarded() { iptables -w 2 -S | grep -q MINCLASH_GUARD; }
guarded || bail 'blocking is not on by default'
ctl "$A" share-guard-off || bail 'cannot switch blocking off'
if guarded; then bail 'blocking is still there'; fi
[ "$(get guard)" = off ] || bail 'wrong blocking status'
ctl "$A" share-guard-on || bail 'cannot switch blocking on'
guarded && [ "$(get guard)" = ready ] && [ "$(get core)" = "$core" ] || bail 'blocking did not return'

echo '== component switch'
switching() { printf 'format=1\nphase=%s\n' "$1" > $D/runtime/state; }
switching switching; : > $D/runtime/stop-request
ctl "$A" stop; [ "$(get core)" = "$core" ] || bail 'the user stop paused the share during a switch'
rm $D/runtime/stop-request
ctl "$A" stop; [ -e "$S/on" ] && [ "$(get core)" = - ] || bail 'not paused'
if ip rule | grep -q '^879'; then bail 'rules remain while paused'; fi
[ "$(offload)" = '1 false' ] || bail 'pausing restored acceleration'
ctl "$B" start || bail 'the new version does not start'
until_is state $UP; [ "$(core_of)" = "$PWD/adb/minclash/runtime/versions/${B##*/}/bin/meow" ] || [ "$(core_of)" = "$B/bin/meow" ] || bail "wrong version: $(core_of)"
switching confirmed; flow 'after the switch'
ctl "$B" stop
# The user stopped the phone in between: the next start moves the share.
ctl "$A" boot; until_is state $UP
case "$(core_of)" in */"${A##*/}"/bin/meow) ;; *) bail "not moved back: $(core_of)" ;; esac
flow 'moved back'

echo '== boot after losing every process'
rm "$S/on"; for name in daemon core; do kill -KILL "$(cut -d' ' -f1 "$S/$name.pid")"; done
n=0; while ip rule | grep -q '^879'; do n=$((n+1)); [ "$n" -lt 60 ] || bail 'the guardian did not clean up'; sleep 0.1; done
rm -f $D/config.yaml; : > "$S/on"
ctl "$A" boot; until_is state $UP; flow boot

echo '== module disabled'
: > $MANAGER/disable
n=0; while [ -e "$S/daemon.pid" ]; do n=$((n+1)); [ "$n" -lt 200 ] || bail 'ignored the disabled module'; sleep 0.1; done
clean disabled
refused 启动 ctl "$A" share-on
rm $MANAGER/disable; ctl "$A" share-on; until_is state $UP

echo '== uninstall uses hotspot-off only'
ctl "$A" stop; ctl "$A" hotspot-off || bail 'hotspot-off failed'
[ ! -e "$S/on" ] && [ "$(get state)" = off ] || bail 'still on'
clean uninstall

echo '== recovery without the native component'
ctl "$A" share-on; until_is state $UP
rm "$A/bin/live-profile"
ctl "$A" hotspot-off || bail 'the emergency path failed'
clean emergency
[ ! -e "$S/daemon.pid" ] && [ ! -e "$S/core.pid" ] || bail 'records remain'
ctl "$B" share-on; until_b() { [ "$(ctl "$B" status | sed -n 's/^share_state=//p')" = $UP ]; }
n=0; until until_b; do n=$((n+1)); [ "$n" -lt 60 ] || bail 'version B does not serve'; sleep 0.1; done
worker=$(cut -d' ' -f1 "$S/daemon.pid"); guardian=$(sed -n 's/^PPid:[[:space:]]*//p' "/proc/$worker/status")
[ "$guardian" -gt 1 ] && kill -KILL "$guardian" "$worker"; sleep 0.3
kill -0 "$(cut -d' ' -f1 "$S/core.pid")" || bail 'control: the core should have survived'
rm "$B/bin/live-profile"
ctl "$B" hotspot-off || bail 'the emergency path failed without a supervisor'
clean 'emergency without a supervisor'
[ ! -e "$S/daemon.pid" ] && [ ! -e "$S/core.pid" ] || bail 'records remain without a supervisor'
echo 'PASS: module switches, exclusions, updates, disabling and uninstalling handle the share and nothing else'
