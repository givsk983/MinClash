#!/system/bin/sh
# Giving the share its own profile and node, before and while it serves.
# About 40 seconds. Run alone like share-module-check.sh. An optional
# app.yaml (written by ShareCheck.java) is checked with the real core.
. ./share-module-lab.sh
no_files() { [ -z "$(ls "$S" | grep '^import\.[^l]')" ] || bail 'a temporary file was left'; }
import() { { wc -c < "$1" | tr -d ' '; cat "$1"; } | ctl "$A" share-import && no_files; }
rejected() { # text, then the packet on stdin
    if out=$(ctl "$A" share-import 2>&1); then bail "accepted: $1"; fi
    case "$out" in *"$1"*) ;; *) bail "wrong refusal: $out" ;; esac
    no_files
}
packet() { wc -c < "$1" | tr -d ' '; cat "$1"; }
flow() { client_flow 1 steady > client.log 2>&1 || { cat client.log; bail "$1: no client traffic"; }; }
request() { # method path [body]
    printf '%s %s HTTP/1.0\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: %s\r\n\r\n%s' "$1" "$2" "${#3}" "$3" |
        "$A/bin/socket-request" "$S/control.sock"
}
now_of() { request GET /group '' | tail -n 1 | grep -o '"now":"P[12]"' | head -n 1; }
through() { # node: only its proxy may grow
    a=$(used 1) b=$(used 2); flow "$1"; a=$(($(used 1) - a)) b=$(($(used 2) - b))
    case "$1" in P1) [ "$a" -gt 0 ] && [ "$b" = 0 ] ;; P2) [ "$b" -gt 0 ] && [ "$a" = 0 ] ;; esac || bail "wrong node: $a $b, not $1"
}
# Two nodes to choose from, the first one is the default.
sed -e 's/^proxies:.*/proxies: [{name: P1, type: socks5, server: 192.0.2.77, port: 43901, udp: true}, {name: P2, type: socks5, server: 192.0.2.77, port: 43902, udp: true}]/' \
    -e "s/^rules:.*/proxy-groups: [{name: Proxies, type: select, proxies: [P2, P1]}]\nrules: ['MATCH,Proxies']/" share/profile.yaml > both.yaml
sed 's/\[P2, P1\]/[P1, P2]/; s/Proxies/Other/g' both.yaml > other.yaml
echo 'not: [a profile' > broken.yaml

echo '== before it was ever used'
packet broken.yaml | rejected MINCLASH_PROFILE_REJECTED
packet phone/profile.yaml | rejected MINCLASH_PROFILE_REJECTED
{ echo 999; cat both.yaml; } | rejected incomplete
echo x | rejected 'Invalid profile length'
[ "$(get profile)" = 0 ] && [ "$(get enabled)" = 0 ] && [ ! -e "$S/config.yaml" ] || bail 'a refused import changed something'
import both.yaml || bail 'a valid profile was refused'
cmp both.yaml "$S/config.yaml" && [ "$(get profile)" = 1 ] && [ ! -e "$S/on" ] && [ ! -e "$S/daemon.pid" ] || bail 'importing must not start anything'
[ ! -f app.yaml ] || { import app.yaml || bail 'the profile rendered by the App was refused'; import both.yaml; }

echo '== while waiting and serving'
ctl "$A" share-on || bail 'does not start'
until_is state waiting; import both.yaml || bail 'refused while waiting'
hotspot; until_is state $UP; until_is guard ready; through P2
core=$(get core) daemon=$(cut -d' ' -f1 "$S/daemon.pid")
packet broken.yaml | rejected MINCLASH_PROFILE_REJECTED
cmp both.yaml "$S/config.yaml" && [ "$(get core)" = "$core" ] || bail 'a refused import disturbed the share'
case "$(request PUT /proxies/Proxies '{"name":"P1"}')" in 'HTTP/1.'?' 204 '*) ;; *) bail 'cannot choose a node' ;; esac
through P1

echo '== the chosen node survives new cores'
kill -KILL "$core"; n=0
until [ "$(get core)" != "$core" ] && [ "$(get state)" = $UP ]; do n=$((n+1)); [ "$n" -lt 60 ] || bail 'no new core'; sleep 0.1; done
[ "$(now_of)" = '"now":"P1"' ] || bail "forgot the node: $(now_of)"; through P1
core=$(get core); began=$(now); import both.yaml || bail 'cannot import while serving'
[ "$(get core)" != "$core" ] || bail 'the old core is still running'
until_is state $UP; echo "import while serving: $began to $(now)"
[ "$(now_of)" = '"now":"P1"' ] || bail 'forgot the node after an import'

echo '== another profile'
import other.yaml || bail 'cannot replace the profile'
iptables -w 2 -S | grep -q MINCLASH_GUARD || bail 'blocking was lifted during the change'
until_is state $UP; until_is guard ready
[ "$(cut -d' ' -f1 "$S/daemon.pid")" = "$daemon" ] || bail 'the supervisor was replaced'
request GET /group '' | grep -q Other || bail 'the old profile is still in use'; through P1
# A new profile must not wait for the failures of the last one.
echo 'tun: {}' > "$S/rust-trial/profile.yaml"
until_is state retrying 100; sleep 6
import other.yaml || bail 'cannot replace a failing profile'; until_is state $UP 30; through P1
ctl "$A" share-off || bail 'cannot switch it off'
[ "$(get profile)" = 1 ] && [ "$(get state)" = off ] || bail 'the profile was lost'
echo 'PASS: a checked profile and node belong to the share, and a refused one changes nothing'
