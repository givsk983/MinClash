package io.minclash.app;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Properties;
import java.util.zip.ZipFile;

final class BundledModule {
    static final String LAB_CHECK = """
        [ ! -L /data/adb/minclash ] && [ ! -L /data/adb/minclash/.split-lab ] &&
        [ -f /data/adb/minclash/.split-lab ] &&
        [ "$(stat -c %u:%a /data/adb/minclash/.split-lab)" = 0:600 ] &&
        [ "$(cat /data/adb/minclash/.split-lab)" = split-v1 ]
        """.trim();
    static final String ASSET = "minclash-module.zip";

    record Info(String version, int versionCode, int revision, boolean rustOnly, boolean split,
                String runtimeVersion, int runtimeRevision, String runtimeId) {
        Info(String version, int versionCode, int revision, boolean rustOnly) {
            this(version, versionCode, revision, rustOnly, false, "", 0, "");
        }
        Info(String version, int versionCode, int revision) { this(version, versionCode, revision, false); }
        boolean splitTest() { return split && version.endsWith("-test"); }
        int installRevision(boolean standalone) { return split && standalone ? runtimeRevision : revision; }

        boolean canUpgradeTest(Module.Status s) {
            return valid() && split && !splitTest() && revision >= 50 && runtimeRevision > 44
                && s != null && s.installed() && !s.appManaged && !s.hasPendingModule() && s.migrationLab
                && s.split != null && !s.split.production() && s.split.testBootstrap() && s.split.testUpgrade()
                && s.split.api() == 1 && s.revision == 45 && s.functionalRevision() <= 44
                && s.split.candidateId().isEmpty() && (s.enabled || s.split.repair());
        }

        boolean canStageSplit(Module.Status s, boolean standalone) {
            if (!standalone && canUpgradeTest(s)) return true;
            if (!split || s == null || splitTest() && !s.migrationLab || s.split != null || s.hasPendingModule()) return false;
            if (!s.installed()) return true;
            if (!s.enabled || standalone != s.appManaged || s.functionalRevision() > installRevision(standalone)) return false;
            if (standalone && !splitTest()) {
                if (s.revision == runtimeRevision) return !s.mixed;
                // Published standalone runtimes update in place without a manager migration.
                if (s.revision >= 45) return s.runtime.rustStandalone();
            }
            return s.runtime.rustStandalone() && (s.revision == 40 || s.revision >= 42 && s.revision <= 44);
        }

        boolean offersUpdate(Module.Status s) {
            if (!valid() || s == null || !s.installed() || splitTest()) return false;
            if (split) {
                if (!canStageSplit(s, s.appManaged)) return false;
                if (s.appManaged || canUpgradeTest(s)) return true; // Includes capability upgrades.
            }
            return s.updateAvailable(revision);
        }
        boolean valid() { return !version.isEmpty() && versionCode > 0 && revision > 0; }
        String label() { return version + (rustOnly ? " · Rust 单内核" : ""); }
        String revisionChange(int current) {
            return current > 0 ? "功能修订 " + current + " → " + revision : "模块功能有更新";
        }
    }

    static Info info(Context context) throws IOException {
        Properties values = new Properties();
        try (InputStream input = context.getAssets().open("minclash-module.properties")) {
            values.load(input);
        }
        return parseInfo(values);
    }

    static Info parseInfo(Properties values) throws IOException {
        try {
            Info info = new Info(values.getProperty("version", ""),
                Integer.parseInt(values.getProperty("versionCode", "0")),
                Integer.parseInt(values.getProperty("revision", "0")),
                Boolean.parseBoolean(values.getProperty("rustOnly")), values.containsKey("layout"),
                values.getProperty("runtimeVersion", ""), Integer.parseInt(values.getProperty("runtimeRevision", "0")),
                values.getProperty("runtimeSha256", ""));
            if (info.split() && (!"split-v1".equals(values.getProperty("layout"))
                    || info.runtimeVersion().isEmpty() || info.runtimeRevision() <= 0
                    || !info.runtimeId().matches("[0-9a-f]{64}")))
                throw new IOException("内置运行组件信息无效。");
            if (!info.valid()) throw new IOException("内置模块版本信息无效。");
            return info;
        } catch (NumberFormatException error) { throw new IOException("内置模块版本信息无效。", error); }
    }

    static void copy(Context context, OutputStream output) throws IOException {
        try (InputStream input = context.getAssets().open(ASSET)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }

    private static String standaloneScript(Context context) throws IOException {
        return script(context.getResources().openRawResource(R.raw.skroot_install));
    }

    private static String script(InputStream source) throws IOException {
        try (InputStream input = source;
             java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return bytes.toString("UTF-8").replace("\r\n", "\n");
        }
    }

    static void removeStandalone(Context context) throws Exception {
        Module.runRoot("operation=remove\n" + standaloneScript(context), null, null, 30);
    }

    static byte[] runtimePayload(File archive, String expected) throws Exception {
        if (!expected.matches("[0-9a-f]{64}")) throw new IOException("运行组件摘要无效。");
        try (ZipFile zip = new ZipFile(archive)) {
            var entry = zip.getEntry("payload/runtime.zip");
            if (entry == null || entry.getSize() <= 0 || entry.getSize() > 64L * 1024 * 1024)
                throw new IOException("运行组件缺失或过大。");
            byte[] data = new byte[(int) entry.getSize()];
            try (var input = new java.io.DataInputStream(zip.getInputStream(entry))) {
                input.readFully(data);
                if (input.read() != -1) throw new IOException("运行组件大小不符。");
            }
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
            for (int i = 0; i < hash.length; i++) {
                if ((hash[i] & 255) != Integer.parseInt(expected.substring(i * 2, i * 2 + 2), 16))
                    throw new IOException("运行组件校验失败。");
            }
            return data;
        }
    }

    // The manager owns modules_update. An incomplete extraction must match
    // one verified package throughout. Do not remove files or mix versions.
    static final String CHECK_STAGE = """
        p=/data/adb/modules_update/minclash
        retryable() (
            [ ! -L /data/adb/modules_update ] && [ ! -L "$p" ] || exit 1
            [ -e "$p" ] || exit 0
            [ -d "$p" ] && [ "$(stat -c %u "$p")" = 0 ] || exit 1
            [ ! -e "$p/install-id" ] && [ ! -L "$p/install-id" ] || exit 1
            unzip -p "$stage/module.zip" bootstrap/files.sha256 > "$stage/files" || exit 1
            cd "$p" || exit 1
            # After an App upgrade a prior manager may have left an incomplete
            # extraction. Pin the copied manifest to the published split ZIPs
            # from 4.6.4 through 4.6.6 before reading any of its entries.
            old=bootstrap/files.sha256
            # In release ZIP order the first four files are unchanged, but
            # b.sha256 and deploy.sh precede files.sha256. Authenticate only
            # complete five- or six-file prefixes of the same releases.
            if [ "${marker:-}" = split-production ] && [ ! -L bootstrap ] &&
                [ ! -e "$old" ] && [ ! -L "$old" ] &&
                [ -f bootstrap/b.sha256 ] && [ ! -L bootstrap/b.sha256 ]; then
                set -- bootstrap/a.sha256 bootstrap/a40.sha256 bootstrap/a42.sha256 bootstrap/a43.sha256 bootstrap/b.sha256
                if [ -e bootstrap/deploy.sh ]; then set -- "$@" bootstrap/deploy.sh; fi
                : > "$stage/prefix" || exit 1
                for item do
                    [ -f "$item" ] && [ ! -L "$item" ] || break
                    sum=$(sha256sum "$item") || exit 1
                    printf '%s  %s\\n' "${sum%% *}" "$item" >> "$stage/prefix" || exit 1
                done
                digest=$(sha256sum "$stage/prefix") || exit 1
                case "${digest%% *}" in
                    d1b100a3277ff9606ec3822cb0777140d73100b8c513449aa7c8692d0e1a2ba5|\\
                    fb219cf4d7ae40671ebeeab52b68753f7006fbb7e5de5230120d293b28f09476|\\
                    ab5ded81aa88b4faa09031f615a65bc56e7589d213a3f57bddd341e6b03eebcd|\\
                    3e8f288c9a988f9515c428af8b4966a9bd34449ca8e33551f8580aace1a5db35|\\
                    e296f68c3ea97161df3f8f0292b7f5477f89a4fb873d9736568171aece9b76be|\\
                    4fbae8ed85676e1f3514ac8c8145ac2784dee3ee68a0e19fcc647662eda16d7b)
                        mv "$stage/prefix" "$stage/files" || exit 1 ;;
                esac
            fi
            if [ "${marker:-}" = split-production ] && [ ! -L bootstrap ] &&
                [ ! -L "$old" ] && [ -f "$old" ] && ! cmp -s "$old" "$stage/files"; then
                [ "$(stat -c %u:%h:%s "$old")" = 0:1:2397 ] || exit 1
                cp "$old" "$stage/previous" || exit 1
                digest=$(sha256sum "$stage/previous") || exit 1
                case "${digest%% *}" in
                    00e8257a57125b34bdbe6ec44dd6a9981f13f6013411d9c3174c0f5c7c9e7ec1) ;;
                    69d073b6f11fd63d83179e92b430f4069d1b3e93c4b6253abf905258583b4dd0) ;;
                    fd7013b2b914517b5b0d717c15dc33b700b24cb721dceb9002a64931f1669fe9) ;;
                    *) exit 1 ;;
                esac
                mv "$stage/previous" "$stage/files" || exit 1
            fi
            for file in * .[!.]* ..?* bootstrap/* bootstrap/.[!.]* bootstrap/..?* payload/* payload/.[!.]* payload/..?*; do
                [ ! -L "$file" ] || exit 1
                [ -e "$file" ] || continue
                case "$file" in
                    bootstrap|payload) [ -d "$file" ] || exit 1; continue ;;
                    *[!a-zA-Z0-9_./-]*|install-id|disable|remove) exit 1 ;;
                esac
                [ -f "$file" ] && [ "$(stat -c %h "$file")" = 1 ] || exit 1
                if [ "$file" = bootstrap/files.sha256 ]; then
                    cmp -s "$file" "$stage/files" || exit 1
                else
                    sum=$(sha256sum "./$file") || exit 1
                    grep -Fqx "${sum%% *}  $file" "$stage/files" || exit 1
                fi
            done
            # A concurrent manager may have completed staging during hashing.
            [ ! -e "$p/install-id" ] && [ ! -L "$p/install-id" ]
        )
        retryable || { echo '检测到待生效更新或无法核实的暂存文件，请在 Root 管理器中核对。已保留原文件。'; exit 1; }
        """;

    static void install(Context context, boolean standalone) throws Exception {
        File archive = File.createTempFile("minclash-module-", ".zip", context.getCacheDir());
        try {
            try (OutputStream output = new FileOutputStream(archive)) { copy(context, output); }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = new java.io.FileInputStream(archive)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
            }
            StringBuilder actual = new StringBuilder();
            for (byte value : digest.digest()) actual.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            byte[] checksum = new byte[128];
            String expected;
            try (InputStream input = context.getAssets().open("minclash-module.sha256")) {
                int count = input.read(checksum);
                if (count <= 0) throw new IOException("内置模块校验信息缺失。");
                expected = new String(checksum, 0, count, StandardCharsets.US_ASCII).trim();
            }
            if (!actual.toString().equals(expected)) throw new IOException("内置模块校验失败，请重新安装 App。");
            Properties properties = new Properties();
            try (InputStream input = context.getAssets().open("minclash-module.properties")) {
                properties.load(input);
            }
            boolean split = properties.containsKey("layout");
            if (split) {
                if (parseInfo(properties).splitTest()) Module.runRoot(LAB_CHECK + " || { echo '未启用隔离测试环境。'; exit 1; }", null, null, 10);
            }
            if (split && standalone) {
                String checksumValue = properties.getProperty("runtimeSha256", "");
                byte[] payload = runtimePayload(archive, checksumValue);
                Module.runRoot("operation=install\nexpected=" + checksumValue + "\n" + standaloneScript(context),
                        null, payload, 180);
                return;
            }
            if (standalone) {
                String action = "operation=install\nexpected=" + expected + "\n" + standaloneScript(context);
                Module.runRoot(action, null, java.nio.file.Files.readAllBytes(archive.toPath()), 180);
                return;
            }
            String action = (split ? (parseInfo(properties).splitTest() ? LAB_CHECK : "[ ! -L /data/adb/minclash ]") + " || exit 1; "
                : "") + "umask 077; "
                + "[ ! -f /data/adb/minclash/standalone/.app-managed ] || { echo '请先移除独立安装。'; exit 1; }; "
                + "stage=$(mktemp -d /data/local/tmp/minclash-install.XXXXXX) || exit 1; "
                + "trap 'rm -rf \"$stage\"' EXIT; "
                + "cp " + quote(archive.getAbsolutePath()) + " \"$stage/module.zip\" || exit 1; "
                + "sum=$(sha256sum \"$stage/module.zip\") || exit 1; [ \"${sum%% *}\" = " + expected + " ] || exit 1; "
                + "mc_probe_only=1; "
                + script(context.getAssets().open("root-env.sh")) + "\n"
                + script(context.getResources().openRawResource(R.raw.manager_install)) + "\n"
                + "marker=" + (split ? (parseInfo(properties).splitTest() ? "split-only-test" : "split-production") : "")
                + "; candidate=" + (split ? parseInfo(properties).runtimeId() : "") + "; "
                + (split ? CHECK_STAGE : "")
                + "mc_install || exit $?";
            Module.runRoot(action, null, null, 180);
        } finally {
            archive.delete();
        }
    }

    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }
    private BundledModule() {}
}
