#!/system/bin/sh
# Disposable root-only directory, one private node aliased to selected.
set -eu
umask 077
cd /data/adb/mc-systemdns-check
[ "$(id -u)" = 0 ]
[ "$(grep -c 'minclash-private-apps: \[io.minclash.dnslab.a\]' test.yaml)" = 1 ]
[ "$(grep -c 'type: vless' test.yaml)" = 1 ]
[ ! -e ctl ]
export LD_LIBRARY_PATH=$PWD
export MINCLASH_DNS_HELPER=$PWD/rust-trial.sh
export MINCLASH_DNS_DIR=$PWD
query() {
    pkg=io.minclash.dnslab.$1
    am force-stop "$pkg"
    am broadcast --user 0 -f 0x20 -n "$pkg/io.minclash.dnslab.Query" --es name "$2" | tail -1
}
select_node() {
    body="{\"name\":\"$1\"}"
    printf 'PUT /proxies/%%E7%%A7%%81%%E4%%BA%%BA%%E5%%87%%BA%%E5%%8F%%A3 HTTP/1.0\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: %s\r\n\r\n%s' "$(printf %s "$body" | wc -c)" "$body" |
        toybox nc -w 4 -U "$PWD/ctl" | head -1
}
echo baseline
query b example.com
./mc-core -d "$PWD" -f "$PWD/test.yaml" --ext-ctl-unix "$PWD/ctl" > core.log 2>&1 </dev/null &
pid=$!
stop_test() {
    kill "$pid" 2>/dev/null || :
    wait "$pid" || :
}
trap stop_test EXIT
for n in $(seq 1 70); do
    kill -0 "$pid" 2>/dev/null || { echo core-failed; exit 1; }
    if grep -qx 'ready 1' system-dns.state 2>/dev/null; then break; fi
    sleep 0.15
done
cat system-dns.state; echo
grep -qx 'ready 1' system-dns.state
echo private
query a example.com
query b example.com
query a example.org &
job=$!
query b example.org
wait "$job"
echo rejected
select_node REJECT
query a example.net
query b example.net
echo restored
select_node selected
query a example.net
query b example.net
trap - EXIT
stop_test
echo after
query b example.com
