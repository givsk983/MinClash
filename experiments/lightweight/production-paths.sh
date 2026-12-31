# Only the canonical root-owned installation can run a production session.
base=$(pwd -P)
[ "$base" = /data/adb/minclash ] && [ "$(id -u)" = 0 ] &&
    [ ! -L "$base" ] && [ "$(stat -c %u "$base")" = 0 ] || exit 1
live=1
data=$base
active=/data/adb/modules/minclash
pending=/data/adb/modules_update/minclash
# KernelSU <= 1.0.5 and the KernelSU Next overlayfs build <= 1.1.1 stage
# into this image and unmount it before the installer returns (M20).
staged_image=/data/adb/ksu/modules_update.img
old=$active
rt=$data/runtime

# A removed bootstrap may have held the only copy of b.sha256. Bind the
# surviving inner manifest to the exact published runtime ZIP before using it.
# Add every published runtime here, including pre-releases (M10).
released_manifest() (
    case "$1" in
        19d3ddaf9b37713f7bc060cda9fd0984a6aeb69f75dbf2c29eec6537e8051fac) hash=da07509aa99048bcd01932cdbc17ece856e4e03cb3549cb19b1b7eb1b0dfa0cf ;;
        445b9851d7fe388a208d10ff254a2d1ed6d0ead6cd59df39e5abf59fbb00b265) hash=7890ca7a3dd8f4f16a3f8c123ab4da132c25868cf314cf749d464436d5a7d56c ;;
        5864135da400aa94399a022b90d4f9b84061a0cab71ddc8675ac949e729612d3) hash=2f399e921b82f3d6c65731edef419d90e303737f0b0c3ed98c5624d5d1125460 ;;
        f2fe4a9bdf86b465847d94c4efce3792aff08d03c2ccf698945fd77a3ad55877) hash=85b7810f2f4c016d7abeee15ea2c8613db69bcaa9aeab5b7defbc3e4bef427fd ;;
        a9a9f0d80bb0656fa295a42b4b7c7d4570143b0232ddedf297778ca9cf9845fa) hash=70261bbd684efa5f9a88ace684906e53bace74981fe02957aa9b792abed3059d ;;
        03cff8bf62c926cffbc782d5420e4bec3876a2a16288279653c06104dd9dab1d) hash=1b370c9236d8642a1ba446f346061539ab5c2fdb99b5a42012732955da5fe552 ;;
        2dc5cd91a452038a66b284a69db1fbcfab6885f8fc72fd9e2048c166baba5aeb) hash=dfb6b2533cc8006e914b9caa20883aba77f2bad0a4c07cdfacacfa507b4b19db ;;
        873e9b9a261d867915fc89bd737c5b47189ec421ac5facfad23a2f3ae21cd636) hash=70a6175c1715b3c14e575a401fe5b9c5bbb190e8e37582e52397e384b1b55d8e ;;
        8a9ec3471732bfeccb64088cae44fd553cc8e6d8e8b5d57acfa214983fd0c6c3) hash=e0f2139038dd3984507335d02aa76c3bcba458d77e8dafb5c5159b44357f6fa4 ;;
        a81d0aca4ae8b33da05d05e43e2d0f3f1dd123fd4179b7bd2701135241797a27) hash=2767849a54ce070899051d1011f4d56fbbf6f0d9df1a009b1ae062d03c068b48 ;;
        3e4ab3868507ee99cb74092ca87dae9a1ba215eb429393c5e032d7b2b7663505) hash=bf56cd31f8cdf7677007af0b2f86b9dfc9f9ecb99c9a2d804590104f37fdb8d2 ;;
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

# Only prepare may import the known 1.3.3-test installation. Never execute
# its bootstrap. check_active still authenticates the receipt and both manifests,
# and check_pointers verifies the installed runtimes before promotion.
check_source_marker() {
    if regular "$active/split-production"; then
        absent "$active/split-only-test"
        return
    fi
    reason="A03 旧测试模块未通过完整性检查，已保留当前安装"
    absent "$active/split-production" &&
        regular "$active/split-only-test" && [ ! -s "$active/split-only-test" ] &&
        regular "$data/.split-lab" && [ "$(stat -c %u:%a "$data/.split-lab")" = 0:600 ] &&
        [ "$(cat "$data/.split-lab")" = split-v1 ] &&
        regular "$active/bootstrap/files.sha256" &&
        [ "$(file_digest "$active/bootstrap/files.sha256")" = 88b715047b87ed36878042fd95b880f170c9b408ab1c7cfdfe574de8e427ffce ] &&
        [ "$good" = 01496d594adc4c08a865cca2dd0c9bfc24faa6ce006d91aa001c85e29272f983 ] &&
        [ "$candidate" = - ] &&
        { [ "$(field previous)" = - ] || [ "$(field previous)" = "$(file_digest "$boot/a40.sha256")" ]; }
}
