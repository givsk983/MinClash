# Git Bash FIFOs are not native Windows handles. Use anonymous pipes for the mock
# transaction and keep the same protocol as Android sh.
coproc REPLAY { "$SUPERVISOR" --supervisor hotspot-replay "$1" "$DATA" "$BOOT_ID" "$2"; }
worker=$REPLAY_PID
exec 3<&"${REPLAY[0]}" 4>&"${REPLAY[1]}"
