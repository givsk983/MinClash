#!/system/bin/sh
set -eu
export PATH=/system/bin:/system/xbin
data=/data/adb/minclash
control=$data/standalone/control.sh
[ "$(readlink /proc/self/ns/net)" != "$(readlink /proc/1/ns/net)" ]
[ "$(cat "$data/.trial-isolation")" = "$PWD" ]
[ ! -e /data/adb/modules ] && [ ! -e /data/adb/ksu ]
export expected=$1
install_zip() { sh -c "operation=install; $(cat ../install.sh)" < ../module.zip; }
if expected=invalid operation=install sh ../install.sh < ../module.zip; then exit 1; fi
[ ! -e "$control" ]
mkdir -p /data/adb/modules_update/minclash
if install_zip; then exit 1; fi
rmdir /data/adb/modules_update/minclash
install_zip
sh "$control" status | grep -qx boot=0
sh "$control" boot-on
exec 7>"$data/profile-validation.lock"
flock -n 7 7>&7
if install_zip; then exit 1; fi
exec 7>&-
install_zip
sh "$control" status | grep -qx boot=1
sh "$control" boot-off
if sh "$control" protection-set </dev/null; then exit 1; fi
echo 'PASS: standalone checksums, conflicts, update, boot and protection gating'
MINCLASH_TRIAL_CONTROL=$control MINCLASH_TRIAL_DATA=$data sh ../check.sh no-go
operation=remove sh ../install.sh
[ ! -e "$data/standalone" ]
cmp replacement.yaml "$data/config.yaml"
echo 'PASS: removing standalone keeps the user profile'
