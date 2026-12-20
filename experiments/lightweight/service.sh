#!/system/bin/sh
set -eu
mod=${0%/*}
cd /data/adb/minclash
. "$mod/bootstrap/paths.sh"
[ "$lab" = 1 ] && [ "$mod" = "$active" ] || exit 1
run() { /system/bin/sh "$mod/bootstrap/deploy.sh" "$@"; }
control() { /system/bin/sh "$mod/control.sh" "$@"; }
control protection-early || :
run takeover
while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 1; done
control protection-early
run boot || echo 'MinClash: boot recovery incomplete' >&2
# Reuse the existing timer. Healthy path uses shell builtins only.
read -r current_boot < /proc/sys/kernel/random/boot_id
supervisor_alive() {
    [ -f "$data/daemon.pid" ] && read -r pid stamp started backend < "$data/daemon.pid" || return 1
    case "$pid" in ''|*[!0-9]*) return 1 ;; esac
    [ "$started" = "$current_boot" ] && read -r info 2>/dev/null < "/proc/$pid/stat" || return 1
    set -- ${info##*) }
    [ "$#" -ge 20 ] && [ "$1" != Z ] && [ "${20}" = "$stamp" ]
}
delay=1
skip=0
while [ ! -e "$mod/disable" ] && [ ! -e "$mod/remove" ] && [ -f "$mod/control.sh" ]; do
    if grep -Eq '^phase=(switching|verifying)$' "$rt/state"; then
        # The trial owns the guard. Reapplying HOLD during verification
        # would invalidate a healthy candidate's freshly activated policy.
        run watch || :
    else
        if [ -f "$data/protection-owned" ]; then control protection-watch || :; fi
        if [ -e "$rt/stop-request" ] || [ ! -f "$rt/supervised-boot" ] ||
            ! read -r armed < "$rt/supervised-boot" || [ "$armed" != "$current_boot" ]; then
            delay=1
            skip=0
        elif supervisor_alive; then
            skip=0
            delay=1
        elif [ "$skip" -gt 0 ]; then
            skip=$((skip-1))
        elif [ ! -e "$pending" ] && ! grep -qx phase=repair "$rt/state"; then
            run watch || :
            skip=$delay
            if [ "$delay" -lt 32 ]; then delay=$((delay*2)); fi
        fi
    fi
    sleep 3
done
