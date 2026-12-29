#!/bin/sh
# Only run the three control calls against a stub. Never source the uninstaller.
set -eu
script=${1:-experiments/lightweight/uninstall.sh}
calls=$(sed -n '/^control stop$/,/^exec 8</{ /^exec 8</!p; }' "$script")
[ -n "$calls" ]
for failure in none stop hotspot-off protection-off; do
    set +e
    result=$(
        set -eu
        control() {
            echo "$1"
            [ "$1" != "$failure" ]
        }
        eval "$calls"
    )
    status=$?
    set -e
    case "$failure" in
        stop) [ "$result" = stop ] && [ "$status" = 1 ] || exit 1 ;;
        *)
            [ "$result" = "$(printf '%s\n' stop hotspot-off protection-off)" ] || exit 1
            if [ "$failure" = none ]; then [ "$status" = 0 ]; else [ "$status" = 1 ]; fi ;;
    esac
done
echo 'PASS: failed cleanup preserves recovery material and attempts protection-off.'
