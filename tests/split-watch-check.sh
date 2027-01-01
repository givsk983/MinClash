#!/usr/bin/env bash
# M23: a watchdog pass that waits for update.lock steps aside once a
# protection restart has brought the supervisor back. Runs the shipped
# deploy.sh up to its lock with fixture paths and simulated /proc records.
set -eu
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
data=$work/data
mod=$work/active
mkdir -p "$mod/bootstrap" "$data/runtime/versions" "$data/runtime/staging"
sed -e "s|/proc/sys/kernel/random/boot_id|$data/boot-id|g" \
    -e "s|\"/proc/\$pid/stat\"|\"$data/proc-\$pid-stat\"|g" \
    experiments/lightweight/deploy.sh | tr -d '\r' > "$mod/bootstrap/deploy.sh"
grep -q "$data/proc-" "$mod/bootstrap/deploy.sh"
cat > "$mod/bootstrap/paths.sh" <<EOF
lab=1
data=$data
rt=\$data/runtime
active=$mod
pending=$work/pending
staged_image=$work/modules_update.img
old=\$active
flock() { [ ! -e "\$data/busy" ]; }
EOF
: > "$mod/split-only-test"
echo test-boot > "$data/boot-id"
echo '4242 777 test-boot rust' > "$data/daemon.pid"
# Fields after "pid (comm) ": state, 18 more, then the start time (field 22).
alive="S $(seq -s ' ' 1 18) 777 0"
watch() {
    printf '4242 (supervisor) %s\n' "$1" > "$data/proc-4242-stat"
    started=$SECONDS
    if bash "$mod/bootstrap/deploy.sh" watch 2> "$work/err"; then code=0; else code=$?; fi
    elapsed=$((SECONDS - started))
}

touch "$data/busy"
watch "$alive"
[ "$code" = 0 ]
[ "$elapsed" -lt 3 ]
if grep -q MINCLASH_BUSY "$work/err"; then exit 1; fi
echo 'PASS: waiting watchdog yields to a restarted supervisor'

watch "S $(seq -s ' ' 1 18) 778 0"
[ "$code" != 0 ]
[ "$elapsed" -ge 7 ]
[ "$(tail -n 1 "$work/err")" = MINCLASH_BUSY ]
echo 'PASS: a stale supervisor record still waits and reports busy'

rm "$data/busy"
watch "$alive"
# Past the lock, deploy.sh would fail its package checks in this fixture.
[ "$code" = 0 ]
echo 'PASS: watchdog that gets the lock after the restart exits at once'

watch "Z $(seq -s ' ' 1 18) 777 0"
[ "$code" != 0 ]
echo 'PASS: a zombie supervisor does not count'
