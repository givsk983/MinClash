#!/usr/bin/env bash
# P09 follow-up: a failed bootstrap boot step leaves its exit code and the end
# of its errors in the module log; a clean step leaves nothing. Runs the
# shipped step() from service.sh against a fixture data directory.
set -eu
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
data=$work
step_src=$(awk '/^step\(\) \{/ { copy=1 } copy { print } copy && /^}$/ { exit }' experiments/lightweight/service.sh | tr -d '\r')
eval "$step_src"
type step >/dev/null
ok() { echo fine; }
bad() { echo 'first problem' >&2; echo 'protection firewall has lost priority or is held' >&2; return 3; }
out=$(step ok)
[ "$out" = fine ] || { echo "stdout changed: $out"; exit 1; }
[ ! -e "$data/core.log" ] || { echo 'A clean step was logged'; exit 1; }
[ ! -e "$data/boot-step.err" ] || { echo 'The temporary error file was left'; exit 1; }
rc=0; step bad arg || rc=$?
[ "$rc" = 3 ] || { echo "The exit code was lost: $rc"; exit 1; }
grep -Eq '^\[[0-9-]+ [0-9:]+\] Boot step "bad arg" failed \(exit 3\): first problem protection firewall has lost priority or is held $' "$data/core.log" &&
    [ "$(wc -l < "$data/core.log")" -eq 1 ] || { cat "$data/core.log"; exit 1; }
[ ! -e "$data/boot-step.err" ] || { echo 'The temporary error file was left'; exit 1; }
# Only the end of a long error is kept.
long() { i=1; while [ "$i" -le 30 ]; do echo "line $i" >&2; i=$((i + 1)); done; return 1; }
: > "$data/core.log"
step long || :
grep -q 'line 11 .*line 30 $' "$data/core.log" && ! grep -q 'line 10 ' "$data/core.log" || { cat "$data/core.log"; exit 1; }
# Callers under set -e still stop at a failed step, as before.
# A separate shell, because an if or || around the call would switch set -e
# off for everything inside it, command substitutions included.
out=$(bash -c 'set -e; eval "$1"; data=$2; bad() { return 3; }; step bad; echo continued' _ "$step_src" "$work" 2>/dev/null) || :
[ -z "$out" ] || { echo 'set -e no longer stops at a failed step'; exit 1; }
echo 'PASS: failed boot steps are logged with their exit code and error tail; clean steps and stdout are unchanged.'
