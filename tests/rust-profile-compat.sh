#!/system/bin/sh
# Run under unshare -n in a fresh directory with meow, libc++_shared.so and socket-request.
set -eu
umask 077
[ "$(readlink /proc/self/ns/net)" != "$(readlink /proc/1/ns/net)" ] || exit 2
[ -z "$(ip -o link show up)" ] || exit 2
ip link set lo up
export MINCLASH_MODULE_TRIAL=1 LD_LIBRARY_PATH="$PWD"
unset MINCLASH_PROTECTION_FILE
cat > profile.yaml <<'EOF'
mode: rule
dns:
  enable: true
  nameserver: ['tls://223.5.5.5#DIRECT']
  proxy-server-nameserver: ['https://223.5.5.5/dns-query#DIRECT']
tun:
  enable: true
  device: minclash0
  inet4-address: 198.18.0.1/30
  inet6-address: ['fdfe:dcba:9876::1/126']
  auto-route: true
  auto-detect-interface: true
  strict-route: true
  iproute2-table-index: 20882
  iproute2-rule-index: 8800
  dns-hijack: ['any:53']
proxy-providers:
  minclash-private-nodes:
    type: inline
    payload: [{name: PrivateA, type: socks5, server: 192.0.2.1, port: 1080}]
proxy-groups:
  - {name: Private, type: select, use: [minclash-private-nodes]}
rules:
  - 'DOMAIN-SUFFIX,smartdns链接全球.com,Private'
  - 'MATCH,Private'
EOF
sed 's/payload:.*/payload: []/' profile.yaml > empty.yaml
if ./meow -t -d "$PWD" -f "$PWD/empty.yaml" > empty.log 2>&1; then exit 1; fi
grep -q 'non-empty list of nodes' empty.log
{ echo 'strict: true'; cat profile.yaml; } > strict-dead.yaml
if ./meow -t -d "$PWD" -f "$PWD/strict-dead.yaml" > strict-dead.log 2>&1; then exit 1; fi
grep -q 'dead domain payload' strict-dead.log
sed "s|DOMAIN-SUFFIX,smartdns链接全球.com,Private|NOT,((DOMAIN,smartdns链接全球.com)),Private|" profile.yaml > negated-dead.yaml
if ./meow -t -d "$PWD" -f "$PWD/negated-dead.yaml" > negated-dead.log 2>&1; then exit 1; fi
grep -q 'dead domain payload' negated-dead.log
sed "s|DOMAIN-SUFFIX,smartdns链接全球.com,Private|DOMAIN-KEYWORD,,Private|" profile.yaml > empty-keyword.yaml
if ./meow -t -d "$PWD" -f "$PWD/empty-keyword.yaml" > empty-keyword.log 2>&1; then exit 1; fi
grep -q 'empty DOMAIN-KEYWORD payload' empty-keyword.log
./meow -d "$PWD" -f "$PWD/profile.yaml" --ext-ctl-unix "$PWD/test.sock" > core.log 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || :; wait "$pid" || :' EXIT
api() { curl -fsS -m 3 --unix-socket "$PWD/test.sock" "$@"; }
i=0
until [ -S test.sock ]; do
    i=$((i+1))
    if [ "$i" -gt 100 ] || ! kill -0 "$pid"; then cat core.log; exit 1; fi
    sleep 0.05
done
api http://localhost/proxies/Private | grep -q '"now":"PrivateA"'
# Exercise the supervisor's exact HTTP/1.0 request. Closing the write half
# on stdin EOF used to race Hyper and intermittently yield empty responses.
i=0
while [ "$i" -lt 100 ]; do
    response=$(printf 'GET /version HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n' |
        ./socket-request "$PWD/test.sock")
    case "$response" in 'HTTP/1.0 200 '*|'HTTP/1.1 200 '*) ;; *) exit 1 ;; esac
    i=$((i+1))
done
sed 's/PrivateA/PrivateB/' profile.yaml > changed.yaml
body=$(printf '{"path":"%s/changed.yaml"}' "$PWD")
length=$(printf '%s' "$body" | wc -c)
printf 'PUT /configs?force=true HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\nContent-Type: application/json\r\nContent-Length: %d\r\n\r\n%s' "$length" "$body" |
    ./socket-request "$PWD/test.sock" | grep -Eq '^HTTP/1\.[01] 204 '
api http://localhost/proxies/Private | grep -q '"now":"PrivateB"'
grep -q 'dead domain payload' core.log
if grep -q "looks like it tags proxy 'DIRECT'" core.log; then exit 1; fi
echo 'PASS: encrypted DNS #DIRECT, inline provider validation, dead domain warning, 100 controller probes and reload'
