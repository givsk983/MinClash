# Only the canonical root-owned installation can run a production session.
base=$(pwd -P)
[ "$base" = /data/adb/minclash ] && [ "$(id -u)" = 0 ] &&
    [ ! -L "$base" ] && [ "$(stat -c %u "$base")" = 0 ] || exit 1
live=1
data=$base
active=/data/adb/modules/minclash
pending=/data/adb/modules_update/minclash
old=$active
rt=$data/runtime

# A removed bootstrap may have held the only copy of b.sha256. Bind the
# surviving inner manifest to the exact published runtime ZIP before using it.
released_manifest() (
    case "$1" in
        19d3ddaf9b37713f7bc060cda9fd0984a6aeb69f75dbf2c29eec6537e8051fac) hash=da07509aa99048bcd01932cdbc17ece856e4e03cb3549cb19b1b7eb1b0dfa0cf ;;
        445b9851d7fe388a208d10ff254a2d1ed6d0ead6cd59df39e5abf59fbb00b265) hash=7890ca7a3dd8f4f16a3f8c123ab4da132c25868cf314cf749d464436d5a7d56c ;;
        5864135da400aa94399a022b90d4f9b84061a0cab71ddc8675ac949e729612d3) hash=2f399e921b82f3d6c65731edef419d90e303737f0b0c3ed98c5624d5d1125460 ;;
        f2fe4a9bdf86b465847d94c4efce3792aff08d03c2ccf698945fd77a3ad55877) hash=85b7810f2f4c016d7abeee15ea2c8613db69bcaa9aeab5b7defbc3e4bef427fd ;;
        *) exit 1 ;;
    esac
    dir=$rt/versions/$1
    [ -d "$dir" ] && [ ! -L "$dir" ] && regular "$dir/runtime.sha256" || exit 1
    cp "$dir/runtime.sha256" "$tmp/inner" || exit 1
    [ "$(file_digest "$tmp/inner")" = "$hash" ] || exit 1
    printf '%s  runtime.sha256\n' "$hash" >> "$tmp/inner" || exit 1
    LC_ALL=C sort -k2 "$tmp/inner"
)

# A pre-45 runtime cannot isolate dynamic names during provider updates.
compatible_mix() {
    [ -s "$data/config.yaml" ] || return 0
    if grep -Eq 'MC[0-9a-f]{16}::' "$data/config.yaml"; then
        grep -Eq '^capabilities=(.*,)?multi-subscription(,.*)?$' "$rt/versions/$1/runtime.prop"
    fi
}
