#!/system/bin/sh
# Run as shell from a fresh private directory containing core, probe and socket-request.
set -eu
umask 077
port=${1:?expected an unused local port}
case "$port" in ''|*[!0-9]*) exit 2 ;; esac
[ "$port" -ge 1024 ] && [ "$port" -le 65535 ] || exit 2
[ ! -e config.yaml ] && [ ! -e control.sock ] || exit 2
cat > config.yaml <<EOF
socks-port: $port
bind-address: 127.0.0.1
allow-lan: false
mode: rule
ipv6: true
dns: {enable: false}
tun: {enable: false}
rules: ['IP-CIDR,127.0.0.0/8,DIRECT,no-resolve', 'IP-CIDR6,::1/128,DIRECT,no-resolve', 'MATCH,REJECT']
EOF
./core -t -d "$PWD" -f "$PWD/config.yaml"
./core -d "$PWD" -f "$PWD/config.yaml" -ext-ctl-unix "$PWD/control.sock" >core.log 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true' EXIT
trap 'exit 1' HUP INT TERM
i=0
while [ ! -S control.sock ]; do
    if ! kill -0 "$pid" 2>/dev/null || [ "$i" -ge 100 ]; then cat core.log; exit 1; fi
    i=$((i + 1))
    sleep 0.1
done
for path in /version /configs /minclash/statistics; do
    response=$(printf 'GET %s HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n' "$path" |
        ./socket-request "$PWD/control.sock")
    printf 'GET %s: %s\n' "$path" "$(printf '%s\n' "$response" | head -n 1)"
    case "$path" in
        /version|/configs) case "$response" in HTTP/*' 200 '*) ;; *) exit 1 ;; esac ;;
    esac
done
timeout 15 ./probe "127.0.0.1:$port"
