#!/usr/bin/env bash
# Exercise the shipped dispatcher with mock binaries and a disposable data directory.
set -eu
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
boot=$tmp/modules/minclash
data=$tmp/data
id=$(printf '%064d' 1)
runtime=$data/runtime/versions/$id
mkdir -p "$boot/bootstrap" "$runtime"
tr -d '\r' < experiments/lightweight/state.sh > "$boot/bootstrap/state.sh"
sed -e "s|/data/adb/minclash|$data|g" -e 's|/system/bin/sh|/usr/bin/sh|g' experiments/lightweight/control.sh > "$boot/control.sh"
printf '%s' "$id" > "$runtime/.owned"
printf 'revision=44\n' > "$runtime/module.prop"
cat > "$runtime/control.sh" <<'MOCK'
case "$1" in status*) echo state=stopped ;; *) echo "$1" ;; esac
MOCK
cat > "$boot/bootstrap/protection" <<'MOCK'
#!/usr/bin/sh
echo "$2" > "$1/guard"
MOCK
chmod +x "$boot/bootstrap/protection"
run() { sh "$boot/control.sh" "$@"; }
touch "$data/protection.json"
run protection-early
[ "$(cat "$data/guard")" = hold ]
run status | grep -x update_phase=repair
state=$data/runtime/state
write_state() {
    printf 'format=1\nphase=%s\nselected=%s\ngood=%s\nprevious=-\ncandidate=%s\nfailed=-\ntransaction=%s\nboot=-\nsession=-\ngeneration=-\nintent=stop\nresult=none\n' "$1" "$2" "$id" "${3:--}" "${4:--}" > "$state"
}
write_state stable "$id"
[ "$(run runtime-dir)" = "$runtime" ]
run status-notification | grep -x runtime_revision=44
run status | grep -x "selected_id=$id"
for command in import validate start api mode-rule logs; do [ "$(run "$command")" = "$command" ]; done
for command in start-go start-rust run bypass stack; do
    if run "$command"; then exit 1; fi
done
touch "$boot/disable"
if run start; then exit 1; fi
[ "$(run stop)" = stop ]
rm "$boot/disable"
write_state switching "$id" "$(printf '%064d' 2)" "$(printf '%064d' 3)"
if run import; then exit 1; fi
rm "$data/guard"
run protection-watch
[ "$(cat "$data/guard")" = hold ]
write_state stable "../$id"
run status | grep -x update_phase=repair
write_state stable "$id"
printf 'selected=%s\n' "$id" >> "$state"
run status | grep -x update_phase=repair
write_state stable "$id"
printf 'unknown=1\n' >> "$state"
run status | grep -x update_phase=repair
write_state prepared "$id" "$id" "$id"
run status | grep -x update_phase=repair
write_state prepared - "$id" "$(printf '%064d' 3)"
sed -i 's/^good=.*/good=-/' "$state"
run status | grep -x candidate_revision=44
run status | grep -x "candidate_id=$id"
for command in protection-get protection-policy import validate; do
    [ "$(run "$command")" = "$command" ]
done
for command in protection-set protection-off runtime-dir; do
    if run "$command"; then exit 1; fi
done
# M23: in the split layout, commands wait briefly for a short exclusive
# holder of update.lock, then report busy instead of failing silently.
write_state stable "$id"
touch "$boot/split-only-test" "$data/.split-lab"
lock=$data/runtime/update.lock
: > "$lock"
hold() {
    rm -f "$tmp/held"
    flock -x -o "$lock" sh -c ': > "$1"; sleep "$2"' hold "$tmp/held" "$1" &
    holder=$!
    until [ -e "$tmp/held" ]; do sleep 0.05; done
}
hold 1
[ "$(run api)" = api ]
wait "$holder"
hold 5
if run api 2> "$tmp/err"; then exit 1; fi
grep -qx MINCLASH_BUSY "$tmp/err"
kill "$holder"
wait "$holder" || :
write_state switching "$id" "$(printf '%064d' 2)" "$(printf '%064d' 3)"
for command in api runtime-dir; do
    if run "$command" 2> "$tmp/err"; then exit 1; fi
    grep -qx MINCLASH_BUSY "$tmp/err"
done
rm "$boot/split-only-test" "$data/.split-lab"
echo "PASS: split commands wait for a short update lock and report busy"
mv "$boot/bootstrap/state.sh" "$boot/bootstrap/missing"
run status | grep -x update_phase=repair
echo "PASS: bootstrap dispatch, independent hold, manager disable, transaction and path guards"
