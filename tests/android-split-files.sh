#!/system/bin/sh
# Runs solely inside the private directory created by android-split-files.py.
set -eu
case "$PWD" in /data/local/tmp/minclash-split.????????) ;; *) exit 1 ;; esac
base=$PWD
mkdir old pending data data/runtime data/runtime/staging data/runtime/versions
unzip -q legacy.zip -d old
unzip -q module.zip -d pending
rt=$base/data/runtime
prepare() { sh pending/bootstrap/deploy.sh prepare; }
takeover() { sh active/bootstrap/deploy.sh takeover; }
printf '%s\n' '{"version":1,"apps":[],"strictDns":false,"dnsProxy":"","bootstrap":false}' > data/protection.json
(
    exec 9>"$rt/update.lock"
    flock -n 0 <&9
    if prepare 2>/dev/null; then exit 1; fi
    [ ! -e pending/install-id ]
)
touch old/disable
if prepare 2>/dev/null; then exit 1; fi
rm old/disable
prepare
if [ "${1:-}" = tasks ]; then
    mv pending active
    takeover
    cp expected-states/confirmed "$rt/state"
    exit 0
fi
cancelled=$(cat pending/install-id)
mv pending cancelled
mkdir pending
unzip -q module.zip -d pending
prepare
tx=$(cat pending/install-id)
[ "$cancelled" != "$tx" ] && [ "$(cat "$rt/latest-install")" = "$tx" ] || exit 1
mv cancelled active
if takeover 2>/dev/null; then exit 1; fi
[ ! -e "$rt/state" ] || exit 1
mv active cancelled
a=$(sed -n 's/^good=//p' "$rt/prepare-$tx")
b=$(sed -n 's/^candidate=//p' "$rt/prepare-$tx")
[ "${#a}" = 64 ] && [ "${#b}" = 64 ] || exit 1
pending/bootstrap/protection "$base/data" policy > expected
grep -q '"policy"' expected
probe() (
    dir=$rt/versions/$1
    [ "$(cat "$dir/.owned")" = "$1" ]
    [ "$("$dir/bin/live-profile" --protocol)" = 1 ]
    if "$dir/bin/socket-request" 2>error; then exit 1; fi
    grep -q 'absolute Unix socket' error
    "$dir/bin/protection" "$base/data" policy > actual
    cmp expected actual
)
probe "$a"
probe "$b"
echo 'PASS: ARM64 recovery and candidate, helper protocol, offline policy'
(cd old && sha256sum -c ../pending/bootstrap/recovery.sha256 >/dev/null)
[ ! -e "$rt/state" ] && [ ! -e pending/payload/runtime.zip ] || exit 1
mv pending active
printf '%064d' 1 > active/install-id
if takeover 2>/dev/null; then exit 1; fi
[ ! -e "$rt/state" ]
printf %s "$tx" > active/install-id
touch active/remove
if takeover 2>/dev/null; then exit 1; fi
rm active/remove
mv "$rt/versions/$b/control.sh" control.saved
takeover
grep -qx phase=rollback "$rt/state"
grep -qx "selected=$a" "$rt/state"
grep -qx "failed=$b" "$rt/state"
mv "$rt/state" rollback.saved
mv control.saved "$rt/versions/$b/control.sh"
touch "$rt/versions/$b/.app-managed"
takeover
cmp rollback.saved "$rt/state"
rm "$rt/versions/$b/.app-managed"
mv "$rt/state" rollback.extra
chmod 644 "$rt/versions/$a/bin/meow"
takeover
grep -qx phase=repair "$rt/state"
mv "$rt/state" repair.saved
chmod 755 "$rt/versions/$a/bin/meow"
takeover
cmp "$rt/prepare-$tx" "$rt/state"
[ -z "$(ls -A "$rt/staging")" ]
# Only run the path resolver. Never dispatch the legacy script or invoke hold.
sed "s|^data=/data/adb/minclash$|data=$base/data|" active/control.sh > active/local.sh
[ "$(sh active/local.sh runtime-dir)" = "$rt/versions/$a" ]
touch active/disable
if sh active/local.sh runtime-dir; then exit 1; fi
rm active/disable
sed 's/^phase=prepared/phase=stable/;s/^candidate=.*/candidate=-/' "$rt/state" > saved
cp saved "$rt/state"
takeover
cmp saved "$rt/state"
echo 'PASS: temporary staging, bad identity, missing file, disable, remove and idempotent takeover'
# Start with a synthetic confirmed record. No command in this test confirms a live service.
cp expected-states/confirmed "$rt/state"
update_id=$(cat trusted-id)
manifest_id=$(cat trusted-manifest)
worker() { sh active/bootstrap/deploy.sh "$@" "$update_id" "$manifest_id" > reply; }
one=$(printf '%064d' 0 | tr 0 1)
two=$(printf '%064d' 0 | tr 0 2)
three=$(printf '%064d' 0 | tr 0 3)
four=$(printf '%064d' 0 | tr 0 4)
before=$(sha256sum active/module.prop active/install-id data/protection.json)
touch data/core.pid
if worker update "$two" "$one"; then exit 1; fi
rm data/core.pid
mv incoming/runtime.zip good.zip
printf invalid > incoming/runtime.zip
if worker update "$two" "$one"; then exit 1; fi
mv good.zip incoming/runtime.zip
mv incoming/c.sha256 good.manifest
cp active/bootstrap/b.sha256 incoming/c.sha256
if worker update "$two" "$one"; then exit 1; fi
mv good.manifest incoming/c.sha256
cmp expected-states/confirmed "$rt/state"
# A disposable child shell exits immediately before or after the actual rename.
# This exercises the package unmodified and releases its own update lock.
interrupt_update() {
    sh -c '
        mv() {
            if [ "$2" = "$rt/state" ]; then
                if [ "$checkpoint" = after ]; then command mv "$@"; fi
                exit 77
            fi
            command mv "$@"
        }
        checkpoint=$1; shift
        . active/bootstrap/deploy.sh
    ' active/bootstrap/deploy.sh "$1" update "$two" "$one" "$update_id" "$manifest_id" && return 1
    [ "$?" = 77 ]
}
interrupt_update before
cmp expected-states/confirmed "$rt/state"
interrupt_update after
cmp expected-states/prepared "$rt/state"
worker update "$two" "$one"
cmp expected-states/prepared reply
if worker cancel "$one"; then exit 1; fi
for phase in switching verifying; do
    sed "s/phase=prepared/phase=$phase/" expected-states/prepared > "$rt/state"
    if [ "$phase" = verifying ]; then
        sed "s/^selected=.*/selected=$update_id/" "$rt/state" > verifying
        mv verifying "$rt/state"
    fi
    worker recover
    cmp expected-states/recovered reply
    worker recover
    cmp expected-states/recovered "$rt/state"
done
if worker update "$three" "$two"; then exit 1; fi
worker retry "$three" "$two"
grep -qx phase=prepared reply
worker cancel "$three"
grep -qx phase=stable reply
if worker rollback "$four" "$one"; then exit 1; fi
worker rollback "$four" "$three"
cmp expected-states/manual "$rt/state"
# Inject a later confirmed selection. Recovery must work after delivery files disappear.
mv incoming delivered
sed "s/^good=.*/good=$update_id/;s/^selected=.*/selected=$update_id/;s/^previous=.*/previous=$b/" \
    expected-states/confirmed > "$rt/state"
worker rollback "$two" "$one"
grep -qx "candidate=$b" reply
grep -qx "good=$update_id" reply
echo 'PASS: before/after atomic replacement, independent manifest and rollback without inbox'
[ "$before" = "$(sha256sum active/module.prop active/install-id data/protection.json)" ]
[ ! -e pending ] && [ ! -e data/core.pid ] && [ ! -e data/daemon.pid ] || exit 1
echo 'PASS: offline package, idempotent request, interruption, retry, cancellation and manual rollback preparation'
mv active migrated
mv old retired
mv data migrated-data
mkdir pending data data/runtime data/runtime/staging data/runtime/versions
unzip -q module.zip -d pending
prepare
mv pending active
takeover
grep -qx 'good=-' "$rt/state"
grep -qx "candidate=$b" "$rt/state"
sed "s|^data=/data/adb/minclash$|data=$base/data|" active/control.sh > active/local.sh
sh active/local.sh status | grep -qx candidate_revision=44
sh active/local.sh status | grep -qx "candidate_id=$b"
echo 'PASS: Android lock contention and fresh installation without a recovery version'
for bb in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    [ -x "$bb" ] || continue
    BB="$bb" "$bb" sh pid-check.sh "$base/migrated-data/runtime/versions/$a/control.sh"
    exit 0
done
echo 'SKIP: manager BusyBox unavailable for pid-check.sh'
