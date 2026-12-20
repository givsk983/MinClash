# Only called from android-split-live.sh with a private data tree and uplink.
client_stage() (
    set -eu
    [ "$(cat /data/adb/witness)" = "$PWD" ] || exit 1
    echo "Client stage: $1"
    resolved=$(sh resolve.sh)
    dir=$(printf '%s\n' "$resolved" | head -1)
    case "$1" in
        old|pending)
            [ "$dir" = "$mod" ]
            printf '%s\n' "$resolved" | grep -qx revision=40 ;;
        split)
            [ "$dir" = "$rt/versions/$(field selected)" ]
            printf '%s\n' "$resolved" | grep -qx revision=45 ;;
        *) exit 1 ;;
    esac
    cp "$data/config.yaml" original.yaml
    ctl status | grep -qx state=stopped
    { wc -c < original.yaml; cat original.yaml; } | ctl validate
    { wc -c < original.yaml; cat original.yaml; } | ctl import
    cmp original.yaml "$data/config.yaml"
    ctl start
    i=0
    until ctl status | grep -qx state=running; do i=$((i+1)); [ "$i" -lt 80 ]; sleep 0.25; done
    read -r pid stamp boot < "$data/core.pid"
    [ "$(readlink "/proc/$pid/exe")" = "$dir/bin/meow" ]
    [ "$(cat /proc/sys/kernel/random/boot_id)" = "$boot" ]
    [ "$(sed 's/.*) //' /proc/$pid/stat | awk '{print $20}')" = "$stamp" ]
    awk '$1 == "VmRSS:" && $2 > 0 {ok=1} END {exit !ok}' "/proc/$pid/status"
    ctl status-notification | grep -qx notification_heartbeat=1
    ctl notification-heartbeat
    grep -q "^$boot " "$data/notification-heartbeat"
    echo 'PASS: validation, import, memory identity and notification heartbeat'
    controller() { curl -fsS --max-time 6 --unix-socket "$data/control.sock" "http://localhost/$1"; }
    ctl mode-direct
    controller configs | grep -Eiq '"mode" *: *"direct"'
    ctl mode-rule
    controller configs | grep -Eiq '"mode" *: *"rule"'
    controller 'proxies/TrialSocks/delay?timeout=3500&expected=200&url=http%3A%2F%2F192.0.2.77%3A43893%2Ftrial' > delay.json
    grep -Eq '"delay" *: *[0-9]+' delay.json
    echo 'PASS: mode and node delay'
    for script in live.sh fallback.sh; do
        { cat original.yaml; echo "# $1 $script"; } > changed.yaml
        size=$(wc -c < changed.yaml)
        hash=$(sha256sum "$data/config.yaml" | cut -d ' ' -f1)
        { printf '%s\n%s\n%s\n' "$size" "$size" "$hash"; cat changed.yaml changed.yaml; } | sh "$script"
        cmp changed.yaml "$data/config.yaml"
        [ "$(cat "$data/core.pid")" = "$pid $stamp $boot" ]
        echo "PASS: $script preserved core"
    done
    traffic
    ctl stop
    ctl status | grep -qx state=stopped
    { wc -c < original.yaml; cat original.yaml; } | ctl import
    cmp original.yaml "$data/config.yaml"
    echo "PASS: $1 client operations"
)
