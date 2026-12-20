# Shared read-only state parser. No evaluation of file contents.
field() { printf '%s\n' "$snapshot" | sed -n "s/^$1=//p"; }
digest() {
    case "$1" in *[!0-9a-f]*|'') return 1 ;; esac
    [ "${#1}" = 64 ]
}
# Same ordered schema as State.encode(). Never source values from the record.
canonical() {
    for key in format phase selected good previous candidate failed transaction boot session generation intent result; do
        IFS= read -r line || return 1
        [ "${line%%=*}" = "$key" ] && [ "$line" != "$key" ] || return 1
        value=${line#*=}
        case "$key" in
            format) [ "$value" = 1 ] || return 1 ;;
            phase) continue ;;
            intent) case "$value" in start|stop) ;; *) return 1 ;; esac ;;
            result) case "$value" in none|ok|invalid|interrupted|offline) ;; *) return 1 ;; esac ;;
            *) [ "$value" = - ] || digest "$value" || return 1 ;;
        esac
    done
    ! IFS= read -r line
}
read_state() {
    snapshot=$(head -c 2049 "$state") || return 1
    [ "${#snapshot}" -lt 2048 ] || return 1
    printf '%s\n' "$snapshot" | canonical || return 1
    printf '%s\n' "$snapshot" | cmp - "$state" >/dev/null || return 1
    phase=$(field phase)
    case "$phase" in stable|prepared|switching|verifying|confirmed|rollback|repair) ;; *) return 1 ;; esac
    selected=$(field selected)
    candidate=$(field candidate)
    good=$(field good)
    case "$phase" in
        prepared|switching|verifying)
            digest "$candidate" && digest "$(field transaction)" && [ "$candidate" != "$good" ] || return 1 ;;
        *) [ "$candidate" = - ] || return 1 ;;
    esac
    if [ "$phase" = verifying ]; then
        [ "$selected" = "$candidate" ] || return 1
    else
        [ "$selected" = "$good" ] || return 1
    fi
}
