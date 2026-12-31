package io.minclash.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class Module {
    // Disabled manager modules must not fall through to a second installation.
    static final String MODULE_DIR = """
        MODDIR=/data/adb/modules/minclash
        if [ ! -e "$MODDIR" ] && [ ! -L "$MODDIR" ] &&
           [ ! -e /data/adb/modules_update/minclash ] && [ ! -L /data/adb/modules_update/minclash ] &&
           [ -f /data/adb/minclash/standalone/.app-managed ]; then
            MODDIR=/data/adb/minclash/standalone
        fi
        ACTIVE_PROP=$MODDIR/module.prop
        if [ -f "$MODDIR/rust-standalone" ] && [ ! -e "$MODDIR/split-only-test" ] &&
           grep -qx layout=split-v1 "$ACTIVE_PROP" 2>/dev/null; then
            rt=/data/adb/minclash/runtime
            prior=$(cat "$rt/latest-install") || exit 1
            case "$prior" in *[!0-9a-f]*) exit 1 ;; esac
            [ "${#prior}" = 64 ] || exit 1
            saved=$(sed -n 's/^good=//p' "$rt/prepare-$prior") || exit 1
            case "$saved" in *[!0-9a-f]*) exit 1 ;; esac
            [ "${#saved}" = 64 ] || exit 1
            ACTIVE_PROP=$rt/versions/$saved/module.prop
            [ -f "$ACTIVE_PROP" ] && [ ! -L "$ACTIVE_PROP" ] || exit 1
        fi
        """;

    // Resolve once per helper invocation. Manager markers and lifecycle commands stay on MODDIR.
    static final String RUNTIME_DIR = MODULE_DIR + """
        RUNDIR=$MODDIR
        if [ -f "$ACTIVE_PROP" ] && grep -q '^layout=' "$ACTIVE_PROP"; then
            [ "$(grep '^layout=' "$ACTIVE_PROP")" = layout=split-v1 ] || exit 1
            if [ -f "$MODDIR/split-only-test" ] || [ -f "$MODDIR/split-production" ]; then
                exec 4</data/adb/minclash/runtime/update.lock || exit 1
                flock -s -n 0 <&4 || exit 1
            fi
            RUNDIR=$(/system/bin/sh "$MODDIR/control.sh" runtime-dir) || exit 1
            key=${RUNDIR#/data/adb/minclash/runtime/versions/}
            [ "$key" != "$RUNDIR" ] && [ "${#key}" = 64 ] || exit 1
            case "$key" in *[!0-9a-f]*) exit 1 ;; esac
        fi
        """;

    enum Command {
        STATUS("status"), START("start"), STOP("stop"), IMPORT("import"), VALIDATE("validate"), CLEAR_PROFILE("clear-profile"),
        REPLACE_PROFILE("replace-profile"),
        BOOT_ON("boot-on"), BOOT_OFF("boot-off"), LOGS("logs"), API("api"),
        HOTSPOT_ON("hotspot-on"), HOTSPOT_OFF("hotspot-off"),
        HOTSPOT_GUARD_ON("hotspot-guard-on"), HOTSPOT_GUARD_OFF("hotspot-guard-off"),
        SHARE_ON("share-on"), SHARE_OFF("share-off"), SHARE_GUARD_ON("share-guard-on"), SHARE_GUARD_OFF("share-guard-off"),
        SHARE_IMPORT("share-import"),
        GAME_OFF("game-off"), GAME_GET("game-get"), GAME_SET("game-set"),
        PROTECTION_POLICY("protection-policy"), PROTECTION_GET("protection-get"), PROTECTION_SET("protection-set"), PROTECTION_OFF("protection-off"),
        KEEPALIVE_OFF("keepalive-off"), KEEPALIVE_CONSERVATIVE("keepalive-conservative"),
        KEEPALIVE_BALANCED("keepalive-balanced"), KEEPALIVE_AGGRESSIVE("keepalive-aggressive"),
        WEBRTC_ON("webrtc-on"), WEBRTC_OFF("webrtc-off"),
        WEBRTC_GET("webrtc-get"), WEBRTC_SET_APPS("webrtc-set-apps"),
        STATUS_NOTIFICATION("status-notification"), NOTIFICATION_HEARTBEAT("notification-heartbeat"),
        NOTIFICATION_ON("notification-on"), NOTIFICATION_OFF("notification-off"),
        MODE_RULE("mode-rule"), MODE_GLOBAL("mode-global"), MODE_DIRECT("mode-direct");

        final String argument;
        Command(String argument) { this.argument = argument; }
    }

    enum Phase {
        MISSING("需要安装模块", false), DISABLED("模块已禁用", false), STOPPED("已停止", false),
        STARTING("正在建立 TUN", true), WAITING_NETWORK("等待系统网络", true), RETRYING("等待重试", true),
        ORPHANED("需要停止并清理", true), DEGRADED("连接待恢复", true), RUNNING("TUN 运行中", true);
        final String label;
        final boolean active;
        Phase(String label, boolean active) { this.label = label; this.active = active; }
    }

    record RuntimeStatus(boolean reported, boolean core, boolean tun4, boolean tun6, boolean tun6Required, boolean controller,
                         boolean notificationRecovery, boolean notificationEnabled, String hotspotReason,
                         long hotspotSent, long hotspotReceived, boolean trafficSummary, boolean protectionDegraded,
                         String coreSession, boolean notificationHeartbeat, boolean appTraffic, boolean compactOverview,
                         boolean rustStandalone, boolean dualCore) {}

    /** Only runtimes that report the setting support it. Never infer it from a revision. */
    record HotspotGuard(boolean available, boolean configured, String state) {}

    record WebRtcStatus(boolean available, boolean rules, boolean configured, boolean active,
                        boolean pending, boolean legacy, int ruleCount) {
        boolean needsRestart(boolean running) {
            return available && running && (rules ? pending : configured != active);
        }
    }

    static final class Status {
        final String state;
        final boolean appManaged;
        final boolean profile;
        final boolean boot;
        final boolean enabled;
        final boolean control;
        final boolean validate;
        final boolean replaceProfile;
        final String version;
        final String pendingVersion;
        final int revision;
        final int pendingRevision;
        final SplitStatus split;
        final boolean migrationLab;
        final boolean mixed;
        final boolean hotspot;
        final boolean hotspotEnabled;
        final String hotspotState;
        final HotspotGuard hotspotGuard;
        final ShareStatus share;
        final RuntimeStatus runtime;
        final TcpKeepAlive.Status keepAlive;
        final WebRtcStatus webRtc;
        final boolean gameAvailable, gameConfigured, gameActive;
        final boolean protection;
        final boolean protectionArmed;

        Status(String state, boolean appManaged, boolean profile, boolean boot, boolean enabled, boolean control, boolean validate, boolean replaceProfile,
               String version, String pendingVersion, int revision, int pendingRevision,
               boolean hotspot, boolean hotspotEnabled, String hotspotState, HotspotGuard hotspotGuard, ShareStatus share,
               RuntimeStatus runtime, TcpKeepAlive.Status keepAlive, WebRtcStatus webRtc, boolean protection, boolean protectionArmed, SplitStatus split, boolean migrationLab, boolean mixed,
               boolean gameSupported, boolean gameConfigured, boolean gameActive) {
            this.state = state;
            this.appManaged = appManaged;
            this.profile = profile;
            this.boot = boot;
            this.enabled = enabled;
            this.control = control;
            this.validate = validate;
            this.replaceProfile = replaceProfile;
            this.version = version;
            this.pendingVersion = pendingVersion;
            this.revision = revision;
            this.pendingRevision = pendingRevision;
            this.split = split;
            this.migrationLab = migrationLab;
            this.mixed = mixed && (split == null ? appManaged : split.production() && split.api() == 1
                && !split.selectedId().isEmpty() && !split.bootstrapId().isEmpty() && split.writable() && (!split.core() || split.running()==split.selected()));
            this.hotspot = hotspot;
            this.hotspotEnabled = hotspotEnabled;
            this.hotspotState = hotspotState;
            this.hotspotGuard = hotspotGuard;
            this.share = share;
            this.runtime = runtime;
            this.keepAlive = keepAlive;
            this.webRtc = webRtc;
            this.gameAvailable = gameSupported && runtime.rustStandalone() && functionalRevision() >= 47
                && (split == null || split.writable() && (!split.core() || split.selected() == split.running()));
            this.gameConfigured = gameAvailable && gameConfigured;
            this.gameActive = gameAvailable && runtime.core() && gameActive;
            this.protection = protection && !appManaged;
            this.protectionArmed = protectionArmed;
        }

        boolean installed() { return !state.equals("missing"); }

        Phase phase() {
            if (!installed()) return Phase.MISSING;
            if (!enabled) return runtime.core() || !state.equals("stopped") ? Phase.ORPHANED : Phase.DISABLED;
            return switch (state) {
                case "running" -> runtime.reported() && (!runtime.core() || !runtime.tun4() || !runtime.controller()
                    || runtime.tun6Required() && !runtime.tun6())
                    ? Phase.DEGRADED : Phase.RUNNING;
                case "waiting_network" -> Phase.WAITING_NETWORK;
                case "starting" -> Phase.STARTING;
                case "retrying" -> Phase.RETRYING;
                case "orphaned" -> Phase.ORPHANED;
                default -> runtime.core() ? Phase.ORPHANED : Phase.STOPPED;
            };
        }

        boolean active() { return phase().active; }
        boolean running() { return phase() == Phase.RUNNING; }

        String pendingConnectionSettings() {
            if (!running()) return "";
            boolean tcp = keepAlive.needsRestart(true);
            boolean rtc = webRtc.needsRestart(true);
            return tcp && rtc ? "TCP 保活、WebRTC" : tcp ? "TCP 保活" : rtc ? "WebRTC" : "";
        }

        boolean supportsBypass() { return installed() && split == null && !runtime.rustStandalone(); }
        boolean supportsPrivateDns() {
            return mixed && split != null && split.privateDns() && !split.repair()
                && functionalRevision() >= 46 && dnsBackend() == Profile.DnsBackend.RUST;
        }
        boolean requiresProtectionCheck() {
            return protection || split != null && split.production() && split.firstUse();
        }
        boolean supportsProtection() { return installed() && protection && functionalRevision() >= 9; }

        Profile.DnsBackend dnsBackend() {
            if (split != null || runtime.rustStandalone()) return Profile.DnsBackend.RUST;
            return runtime.dualCore() ? Profile.DnsBackend.DUAL : Profile.DnsBackend.MIHOMO;
        }

        boolean protectionBlockingHotspot() {
            return protectionArmed || runtime.protectionDegraded();
        }

        /** Either way of sharing keeps the running component in use. */
        boolean sharing() { return hotspotEnabled || share.enabled(); }

        void checkHotspot(boolean configured) throws IOException {
            if (configured || protectionBlockingHotspot()) {
                throw new IOException("应用防泄漏或严格 DNS 与热点共享代理互斥。请先在保护设置中手动关闭保护，当前设置未更改。");
            }
        }

        void checkProtection() throws IOException {
            if (!supportsProtection()) throw new IOException("当前安装方式或模块不支持应用防泄漏和严格 DNS。");
            if (hotspotEnabled) throw new IOException("请先在「连接与启动」关闭热点共享代理，再启用应用防泄漏或严格 DNS。");
            if (share.enabled()) throw new IOException("请先关闭「独立网络共享」，再启用应用防泄漏或严格 DNS。");
        }

        String hotspotSummary() {
            if (!hotspot && split != null) return split.writable() ? "当前运行组件未提供热点共享。" : split.summary();
            if (!hotspot) return "安装新版内置模块并重启后可用。";
            if (!hotspotEnabled && share.enabled()) return "「独立网络共享」已开启，两者不能同时使用。";
            if (!hotspotEnabled && protectionBlockingHotspot()) return "保护生效或待恢复，开启热点共享代理前需先手动关闭保护。";
            if (!hotspotEnabled) return "热点设备沿用当前模式、规则和节点。首次启用部分系统需重启手机。";
            if (hotspotState.equals("reboot")) return "系统网络共享加速仍在运行，请重启手机后使用共享。";
            if (!running()) return "已开启，等待 TUN 和系统网络就绪。";
            String reason = switch (runtime.hotspotReason()) {
                case "nat4" -> "手机内核不支持 IPv4 NAT，无法共享代理。";
                case "filter6" -> "缺少 IPv6 防火墙能力，无法防止流量绕过代理。";
                case "commands" -> "缺少共享所需的系统命令。";
                case "bpf_unknown" -> "暂时无法确认系统共享加速状态，等待重新检查。";
                case "offload" -> "共享加速设置暂不可用，正在重试；本机 TUN 继续运行。";
                default -> "共享规则建立失败，正在重试，请查看内核日志。";
            };
            return switch (hotspotState) {
                case "unsupported", "error" -> reason;
                case "waiting_network" -> "等待可用的 IPv4 上游网络，恢复后自动共享。";
                case "active", "active_ipv4" -> (hotspotState.equals("active_ipv4")
                    ? "IPv4 兼容共享 · 已阻止热点 IPv6 绕过代理。" : "双栈代理共享。")
                    + (runtime.hotspotReceived() > 0 ? "已检测到热点回包。"
                        : runtime.hotspotSent() > 0 ? "已收到请求，暂未检测到回包。" : "等待热点设备产生流量。")
                    + "应用分流仅适用于手机本机。";
                default -> "等待系统热点接口，热点开启后自动识别。";
            };
        }

        /** Clients stay offline until takeover returns or the user turns blocking or sharing off. */
        boolean hotspotBlocked() {
            return hotspotEnabled && hotspotGuard.configured() && hotspotGuard.state().equals("ready") && !runtime.tun4();
        }

        String hotspotGuardSummary() {
            if (!hotspotGuard.available()) return "当前运行组件不支持，更新后可用。";
            if (!hotspotGuard.configured()) return "关闭时，切换网络、停止 TUN 或内核异常期间，热点设备可能直接联网。开启后改为断网，直到代理恢复。";
            if (!hotspotEnabled) return "已开启，打开上方的共享代理后生效。";
            return switch (hotspotGuard.state()) {
                case "ready" -> hotspotBlocked() ? "热点设备已断网，代理恢复后自动联网。" : "已就绪。代理中断时，热点设备会断网。";
                case "partial" -> "IPv4 和 IPv6 只有一项阻断成功，热点设备仍可能直接联网，正在重试。";
                case "error" -> "阻断规则未生效，热点设备可能直接联网，正在重试。";
                default -> "尚未生效。请在 TUN 运行时打开系统热点，识别后自动生效。";
            };
        }

        boolean verifiedDelayErrors() {
            return running() && runtime.rustStandalone() && functionalRevision() >= 43 && !runtime.coreSession().isEmpty();
        }

        int functionalRevision() {
            if (split != null) return split.functionalRevision();
            return ModuleUpdatePlan.Component.legacyRevision(version, revision, control);
        }

        boolean updateAvailable(int bundledRevision) {
            if (split != null || !installed() || bundledRevision <= 0) return false;
            int current = functionalRevision();
            return current > 0 ? current < bundledRevision : !control;
        }

        boolean hasPendingModule() { return !pendingVersion.isEmpty(); }

        /** Managers copy a staged module.prop over the active one. Split bootstraps
         *  without staged_start then fail their self-check on start until reboot (M16).
         *  Image-mode staging hides the staged copy; bootstraps before staged_image_start
         *  fail the same way even though they report staged_start (M20). */
        boolean restartBlockedUntilReboot() {
            return hasPendingModule() && split != null
                && !(split.stagedImage() ? split.stagedImageStart() : split.stagedStart());
        }

        String restartBlockedMessage() {
            return "模块 " + pendingVersion + " 已暂存，等待重启手机。当前引导在此期间无法重新启动 TUN，停止后要重启手机才能恢复。";
        }

        void requireRestartable() throws IOException {
            if (restartBlockedUntilReboot())
                throw new IOException(restartBlockedMessage() + "此更改需要重连 TUN，请先重启手机再操作。");
        }

        int pendingFunctionalRevision() {
            if (!hasPendingModule()) return 0;
            return ModuleUpdatePlan.Component.legacyRevision(pendingVersion, pendingRevision, true);
        }

        boolean pendingUpdateAvailable(int bundledRevision) {
            int pending = pendingFunctionalRevision();
            return split == null && pending > 0 && pending < bundledRevision && functionalRevision() <= bundledRevision;
        }
    }

    private static final ExecutorService ROOT_IO = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "minclash-root-io");
        thread.setDaemon(true);
        return thread;
    });

    static Status status() throws Exception {
        return parseStatus(run(Command.STATUS, null));
    }

    static byte[] readProfile() throws Exception {
        byte[] bytes = runRootBytes("exec /system/bin/cat /data/adb/minclash/config.yaml", Command.API, null, 15);
        if (bytes.length > Profile.MAX_BYTES) throw new Profile.TooLarge();
        return bytes;
    }

    record TunCounters(long received, long transmitted) {}

    static TunCounters tunCounters() throws Exception {
        String output = runRoot("""
            read -r rx < /sys/class/net/minclash0/statistics/rx_bytes &&
            read -r tx < /sys/class/net/minclash0/statistics/tx_bytes &&
            printf '%s %s\\n' "$rx" "$tx"
            """, null, null, 5);
        String[] parts = output.split(" ");
        if (parts.length != 2) throw new IOException("无法读取 TUN 流量计数。");
        return new TunCounters(Long.parseLong(parts[0]), Long.parseLong(parts[1]));
    }

    static String diagnosticFacts() throws Exception {
        // Raw lines can contain destination addresses and node names. Emit only fixed flags.
        return runRoot("MC_DIAG_UID=" + android.os.Process.myUid() + "\n" + """
            export PATH=/system/bin
            IP=/system/bin/ip
            if "$IP" link show dev minclash0 >/dev/null 2>&1; then echo IFACE; fi
            for family in 4 6; do
                if "$IP" "-$family" route show table 20882 2>/dev/null | grep -Eq ' dev minclash0( |$)' &&
                   "$IP" "-$family" rule show 2>/dev/null | grep -Eq ' lookup 20882( |$)'; then
                    echo "ROUTE$family"
                fi
                if "$IP" "-$family" route show table all 2>/dev/null | awk '
                    $1 == "default" {
                        dev=""; down=0;
                        for(i=1;i<=NF;i++) { if($i=="dev")dev=$(i+1); if($i=="linkdown")down=1; }
                        if(dev!="" && dev!="minclash0" && dev!="lo" && dev !~ /^dummy/ && !down)found=1;
                    }
                    END { exit !found }
                '; then echo "UPLINK$family"; fi
            done
            for firewall in /system/bin/iptables /system/bin/ip6tables; do
                if "$firewall" -w 1 -t filter -C zte_fw_data_align_out -m owner --uid-owner "$MC_DIAG_UID" -j REJECT >/dev/null 2>&1; then
                    echo APP_REJECT_RULE
                    break
                fi
            done
            if recent=$(tail -c 12000 /data/adb/minclash/core.log 2>/dev/null); then
                echo LOG_SAMPLE
                match() { printf '%s\\n' "$recent" | grep -Eiq "$1" && echo "$2"; }
                match 'dns resolve failed|no such host|all DNS requests failed' NODE_DNS
                match 'fake DNS record .* missing' FAKE_DNS_MISSING
                match 'MINCLASH_ORIGIN_UNKNOWN' PROTECTION_ORIGIN_BLOCK
                match 'MINCLASH_(DIRECT_BLOCKED|UNSAFE_OUTBOUND|PROXY_MISSING)' PROTECTION_OUTBOUND_BLOCK
                match "can't download (geo(site|ip)\\.dat|mmdb|asn)|geodata.*(failed|error)" GEODATA
                match 'provider.*(download failed|initial error|update failed|could not)' PROVIDER
                match 'certificate signed by unknown authority|x509:|tls handshake timeout' CORE_TLS
                match 'TUN did not become ready|required TUN routing is unavailable|priorities .* already in use|Interface minclash0 is already in use' TUN_SETUP
                match 'Waiting for a (stable )?system uplink at boot' BOOT_UPLINK_WAIT
                match 'System uplink changed( after boot)?[.]' BOOT_UPLINK_RESTART
                match 'MinClash refreshed Android default network' UPLINK_HANDOFF
                match 'default interface lost by monitor' UPLINK_DEFAULT_LOST
                match 'configuration (file .* )?test failed|parse config error' CONFIG
            fi
            exit 0
            """, null, null, 10);
    }

    static Status parseStatus(String output) throws IOException {
        String state = "";
        boolean appManaged = false;
        boolean profile = false;
        boolean boot = false;
        boolean enabled = false;
        boolean control = false;
        boolean validate = false;
        boolean replaceProfile = false;
        String version = "";
        String pendingVersion = "";
        int revision = 0;
        int pendingRevision = 0;
        boolean protection = false;
        boolean protectionArmed = false;
        boolean webRtcAvailable = false, webRtcConfigured = false, webRtcActive = false;
        boolean gameSupported = false, gameConfigured = false, gameActive = false;
        boolean webRtcRules = false, webRtcPending = false, webRtcLegacy = false;
        int webRtcCount = 0;
        boolean hotspot = false;
        boolean hotspotEnabled = false;
        String hotspotState = "off";
        boolean guardAvailable = false, guardConfigured = false;
        String guardState = "off";
        boolean health = false, core = false, tun4 = false, tun6 = false, tun6Required = false, controller = false;
        boolean rustStandalone = false, dualCore = false;
        boolean trafficSummary = false, appTraffic = false, compactOverview = false, protectionDegraded = false;
        boolean notificationRecovery = false, notificationEnabled = false, notificationHeartbeat = false;
        String coreSession = "";
        String hotspotReason = "none";
        long hotspotSent = 0, hotspotReceived = 0;
        for (String line : output.split("\\r?\\n")) {
            if (line.startsWith("state=")) state = line.substring(6);
            if (line.equals("app_managed=1")) appManaged = true;
            if (line.equals("profile=1")) profile = true;
            if (line.equals("boot=1")) boot = true;
            if (line.equals("enabled=1")) enabled = true;
            if (line.equals("control=1")) control = true;
            if (line.equals("validate=1")) validate = true;
            if (line.equals("replace_profile=1")) replaceProfile = true;
            if (line.equals("protection=1")) protection = true;
            if (line.equals("protection_armed=1")) protectionArmed = true;
            if (line.equals("game_compat=1")) gameSupported = true;
            if (line.equals("game_configured=1")) gameConfigured = true;
            if (line.equals("game_active=1")) gameActive = true;
            if (line.equals("webrtc_filter=1")) webRtcAvailable = true;
            if (line.equals("webrtc_app_rules=1")) webRtcRules = true;
            if (line.equals("webrtc_pending=1")) webRtcPending = true;
            if (line.equals("webrtc_legacy=1")) webRtcLegacy = true;
            if (line.startsWith("webrtc_rule_count=")) {
                webRtcCount = (int) Math.min(128, nonnegativeLong(line.substring("webrtc_rule_count=".length()).trim()));
            }
            if (line.equals("webrtc_configured=1")) webRtcConfigured = true;
            if (line.equals("webrtc_active=1")) webRtcActive = true;
            if (line.equals("protection_degraded=1")) protectionDegraded = true;
            if (line.equals("traffic_summary=1")) trafficSummary = true;
            if (line.equals("app_traffic=1")) appTraffic = true;
            if (line.equals("rust_standalone=1")) rustStandalone = true;
            if (line.equals("dual_core=1")) dualCore = true;
            if (line.equals("compact_overview=1")) compactOverview = true;
            if (line.equals("hotspot=1")) hotspot = true;
            if (line.equals("hotspot_enabled=1")) hotspotEnabled = true;
            if (line.equals("health=1")) health = true;
            if (line.equals("core_running=1")) core = true;
            if (line.equals("tun4=1")) tun4 = true;
            if (line.equals("tun6=1")) tun6 = true;
            if (line.equals("tun6_required=1")) tun6Required = true;
            if (line.equals("controller_ready=1")) controller = true;
            if (line.startsWith("core_session=")) {
                String session = line.substring("core_session=".length());
                if (session.matches("[0-9a-f-]{36}:[0-9]+:[0-9]+")) coreSession = session;
            }
            if (line.equals("notification_recovery=1")) notificationRecovery = true;
            if (line.equals("notification_enabled=1")) notificationEnabled = true;
            if (line.equals("notification_heartbeat=1")) notificationHeartbeat = true;
            if (line.startsWith("hotspot_sent=")) hotspotSent = nonnegativeLong(line.substring(13));
            if (line.startsWith("hotspot_received=")) hotspotReceived = nonnegativeLong(line.substring(17));
            if (line.startsWith("hotspot_reason=")) hotspotReason = switch (line.substring(15)) {
                case "nat4", "filter6", "commands", "bpf_unknown", "offload", "setup", "bpf", "no_uplink4" -> line.substring(15);
                default -> "none";
            };
            if (line.startsWith("hotspot_state=")) {
                String value = line.substring(14);
                hotspotState = switch (value) {
                    case "active", "active_ipv4", "waiting", "waiting_network", "unsupported", "error", "reboot" -> value;
                    default -> "off";
                };
            }
            if (line.equals("hotspot_guard=0") || line.equals("hotspot_guard=1")) {
                guardAvailable = true;
                guardConfigured = line.endsWith("1");
            }
            if (line.startsWith("hotspot_guard_state=")) guardState = switch (line.substring(20)) {
                case "off", "waiting", "ready", "partial" -> line.substring(20);
                default -> "error";
            };
            if (line.startsWith("version=")) version = line.substring(8);
            if (line.startsWith("pending=")) pendingVersion = line.substring(8);
            if (line.startsWith("pending_revision=")) {
                pendingRevision = (int) Math.min(Integer.MAX_VALUE, nonnegativeLong(line.substring(17)));
            }
            if (line.startsWith("revision=")) {
                try { revision = Math.max(0, Integer.parseInt(line.substring(9))); }
                catch (NumberFormatException ignored) { revision = 0; }
            }
        }
        switch (state) {
            case "running", "starting", "waiting_network", "retrying", "orphaned", "stopped", "missing" -> { }
            default -> throw new IOException("无法读取 MinClash 模块状态。");
        }
        return new Status(state, appManaged, profile, boot, enabled, control, validate, replaceProfile, version, pendingVersion, revision, pendingRevision,
            hotspot, hotspotEnabled, hotspotState, new HotspotGuard(hotspot && guardAvailable, hotspot && guardConfigured, guardState),
            ShareStatus.parse(output),
            new RuntimeStatus(health, core, tun4, tun6, tun6Required, controller,
                notificationRecovery, notificationEnabled, hotspotReason, hotspotSent, hotspotReceived, trafficSummary, protectionDegraded,
                core ? coreSession : "", notificationRecovery && notificationHeartbeat, trafficSummary && appTraffic,
                core && compactOverview, rustStandalone, dualCore),
            TcpKeepAlive.parse(output), new WebRtcStatus(webRtcAvailable || webRtcRules, webRtcRules,
                (webRtcAvailable || webRtcRules) && webRtcConfigured,
                (webRtcAvailable || webRtcRules) && core && webRtcActive, core && webRtcPending,
                webRtcRules && webRtcLegacy, webRtcRules ? webRtcCount : 0), protection, protectionArmed && !protectionDegraded, SplitStatus.parse(output, core),
            java.util.Arrays.asList(output.split("\\r?\\n")).contains("migration_lab=1"), SplitStatus.supportsMix(output),
            gameSupported, gameConfigured, gameActive);
    }

    private static long nonnegativeLong(String value) {
        try { return Math.max(0, Long.parseLong(value)); }
        catch (NumberFormatException ignored) { return 0; }
    }

    // Released split bootstraps expose runtime-dir before selection, but reject
    // policy queries. Re-resolve under update.lock and bind to the previewed ID.
    static String firstPolicyScript(SplitStatus split) throws IOException {
        if (!split.firstUse() || !split.production() || split.repair() || split.api() != 1
                || !split.candidateId().matches("[0-9a-f]{64}") || !split.selectedId().isEmpty()
                || !split.bootstrapId().matches("[0-9a-f]{64}"))
            throw new IOException("无法确认首次启动组件，请检查模块状态。");
        return RUNTIME_DIR + """
            [ -f "$MODDIR/split-production" ] && [ "$key" = "@candidate@" ] || exit 1
            cd "$MODDIR" || exit 1
            [ ! -L bootstrap ] && [ ! -L bootstrap/protection ] && [ -x bootstrap/protection ] || exit 1
            [ ! -L bootstrap/files.sha256 ] && [ -f bootstrap/files.sha256 ] || exit 1
            manifest=$(sha256sum bootstrap/files.sha256) || exit 1
            [ "${manifest%% *}" = "@bootstrap@" ] || exit 1
            hash=$(sha256sum bootstrap/protection) || exit 1
            grep -Fqx "${hash%% *}  bootstrap/protection" bootstrap/files.sha256 || exit 1
            bootstrap/protection /data/adb/minclash policy 4>&-
            """.replace("@candidate@", split.candidateId()).replace("@bootstrap@", split.bootstrapId());
    }

    static String readProtectionPolicy(Status status) throws Exception {
        SplitStatus split = status.split;
        if (split != null && split.firstUse() && split.production())
            return runRoot(firstPolicyScript(split), Command.PROTECTION_POLICY, null, 65);
        return run(status.functionalRevision() >= 10 ? Command.PROTECTION_POLICY : Command.PROTECTION_GET, null);
    }

    // A mirrored descriptor alone does not mean that a bootstrap exists.
    // The installer independently authenticates the descriptor and runtime.
    // KernelSU up to 1.0.5 and the KernelSU Next overlayfs build up to 1.1.1
    // keep the staged module in an unmounted modules_update.img (M20). Only
    // the descriptor mirrored into the active directory stays readable, so a
    // split package also needs a preparation record not yet taken over.
    static final String MANAGER_STATUS = """
        p=/data/adb/modules_update/minclash
        if [ -f "$p/module.prop" ] && { [ -e "$p/install-id" ] || [ -L "$p/install-id" ] ||
            ! grep -qx layout=split-v1 "$p/module.prop"; }; then
            sed -n -e 's/^version=/pending=/p' -e 's/^revision=/pending_revision=/p' "$p/module.prop"
        elif [ ! -e "$p" ] && [ ! -L "$p" ]; then
            (
                a=/data/adb/modules/minclash
                img=/data/adb/ksu/modules_update.img
                rt=/data/adb/minclash/runtime
                [ "$MODDIR" = "$a" ] && [ ! -L "$a" ] && [ -f "$img" ] && [ ! -L "$img" ] &&
                    [ -f "$a/update" ] && [ ! -L "$a/update" ] &&
                    [ -f "$a/module.prop" ] && [ ! -L "$a/module.prop" ] &&
                    grep -qx id=minclash "$a/module.prop" || exit 0
                if grep -qx layout=split-v1 "$a/module.prop"; then
                    [ -d "$rt" ] && [ ! -L "$rt" ] && [ -f "$rt/latest-install" ] && [ ! -L "$rt/latest-install" ] &&
                        latest=$(cat "$rt/latest-install") || exit 0
                    if [ -f "$rt/next-install" ] && [ ! -L "$rt/next-install" ] &&
                        read -r staged prior rest < "$rt/next-install" && [ "$prior" = "$latest" ]; then
                        :  # An upgrade staged before the active bootstrap took it over.
                    elif [ ! -e "$rt/state" ] && [ ! -L "$rt/state" ]; then
                        staged=$latest  # A first installation not yet taken over.
                    else
                        exit 0
                    fi
                    case "$staged" in ''|*[!0-9a-f]*) exit 0 ;; esac
                    # The manager commits the image after prepare, so an older image is stale.
                    [ "${#staged}" = 64 ] && [ -f "$rt/prepare-$staged" ] && [ ! -L "$rt/prepare-$staged" ] &&
                        [ ! "$rt/prepare-$staged" -nt "$img" ] &&
                        grep -qx "transaction=$staged" "$rt/prepare-$staged" || exit 0
                fi
                sed -n -e 's/^version=/pending=/p' -e 's/^revision=/pending_revision=/p' "$a/module.prop"
                echo pending_image=1
            )
        fi
        if [ "$MODDIR" = /data/adb/modules/minclash ] && [ ! -L "$MODDIR" ] &&
            [ ! -e "$MODDIR/control.sh" ] && [ ! -L "$MODDIR/control.sh" ] &&
            [ -f "$ACTIVE_PROP" ] && [ ! -L "$ACTIVE_PROP" ] &&
            grep -qx id=minclash "$ACTIVE_PROP" && grep -qx layout=split-v1 "$ACTIVE_PROP" &&
            extra=$(find "$MODDIR" -mindepth 1 ! -name module.prop ! -name update ! -name skip_mount -print) &&
            [ -z "$extra" ]; then
            echo state=missing
            exit 0
        fi
        """;

    // Display only. The lab dispatcher may omit runtime metadata during repair.
    static final String TEST_RUNTIME_INFO = """
        if [ -f "$MODDIR/split-only-test" ] && grep -qx 'layout=split-v1' "$ACTIVE_PROP"; then
            echo test_bootstrap=1
            if [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] &&
               [ ! -e "$MODDIR/split-production" ] && [ ! -L "$MODDIR/bootstrap" ] &&
               [ ! -L "$MODDIR/bootstrap/files.sha256" ] &&
               [ "$(sha256sum "$MODDIR/bootstrap/files.sha256" | cut -d ' ' -f1)" = 88b715047b87ed36878042fd95b880f170c9b408ab1c7cfdfe574de8e427ffce ] &&
               grep -Eq '^phase=(stable|confirmed|rollback)$' /data/adb/minclash/runtime/state &&
               grep -qx 'good=01496d594adc4c08a865cca2dd0c9bfc24faa6ce006d91aa001c85e29272f983' /data/adb/minclash/runtime/state; then
                echo test_upgrade=1
            fi
            (
                read -r pid rest < /data/adb/minclash/core.pid || exit 0
                case "$pid" in ''|*[!0-9]*) exit 0 ;; esac
                exe=$(readlink "/proc/$pid/exe") || exit 0
                printf '%s\\n' "$exe" | grep -Eq '^/data/adb/minclash/runtime/versions/[0-9a-f]{64}/bin/meow$' || exit 0
                dir=$(dirname "$(dirname "$exe")")
                prop=$dir/runtime.prop
                [ -f "$prop" ] && [ ! -L "$prop" ] && [ ! -L "$dir" ] || exit 0
                sed -n 's/^revision=\\([0-9][0-9]*\\)$/observed_revision=\\1/p' "$prop"
            ) 2>/dev/null || :
        fi;
        """;

    static String run(Command command, byte[] payload) throws Exception {
        String script = "$MODDIR/control.sh";
        String metadata = command == Command.STATUS || command == Command.STATUS_NOTIFICATION
            ? BundledModule.LAB_CHECK + " && echo migration_lab=1; "
                + MANAGER_STATUS
                + TEST_RUNTIME_INFO
                + "grep -E '^(version|revision|layout|bootstrapApi)=' $ACTIVE_PROP 2>/dev/null; "
                + "if [ -f $MODDIR/.app-managed ] && [ -f $MODDIR/runtime.prop ]; then "
                + "sed -n 's/^capabilities=/runtime_capabilities=/p' $MODDIR/runtime.prop; fi; "
                + "if [ -f $MODDIR/rust-standalone ]; then echo rust_standalone=1; "
                + "elif [ -f $MODDIR/rust-trial.sh ] && [ -x $MODDIR/bin/mihomo ]; then echo dual_core=1; fi; "
                + "if [ ! -f " + script + " ]; then if grep -q '^layout=' $MODDIR/module.prop 2>/dev/null; then echo state=stopped; echo update_phase=repair; else echo state=missing; fi; exit 0; fi; "
            : "if [ ! -f " + script + " ]; then echo MINCLASH_NO_MODULE; exit 72; fi; ";
        String action = MODULE_DIR + metadata
            + "exec /system/bin/sh " + script + " " + command.argument;
        int timeout = switch (command) {
            case NOTIFICATION_HEARTBEAT -> 8;
            case REPLACE_PROFILE -> 150;
            case IMPORT, VALIDATE -> 135;
            case SHARE_IMPORT -> 160;
            default -> 65;
        };
        return runRoot(action, command, payload, timeout);
    }

    static byte[] replacementPacket(byte[] next, byte[] previous) throws Exception {
        if (next.length == 0 || next.length > Profile.MAX_BYTES) throw new Profile.TooLarge();
        byte[] header = (next.length + "\n" + profileDigest(previous) + "\n").getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream packet = new ByteArrayOutputStream(header.length + next.length);
        packet.write(header);
        packet.write(next);
        return packet.toByteArray();
    }

    static String profileDigest(byte[] content) throws NoSuchAlgorithmException {
        StringBuilder hash = new StringBuilder(64);
        for (byte value : MessageDigest.getInstance("SHA-256").digest(content)) {
            hash.append(Character.forDigit((value & 255) >>> 4, 16)).append(Character.forDigit(value & 15, 16));
        }
        return hash.toString();
    }

    static final class ProfileFailure extends IOException {
        final boolean starting;
        final String code;

        ProfileFailure(String message) { this(false, new ProfileDiagnostics.Reason("PROFILE", message)); }

        ProfileFailure(boolean starting, ProfileDiagnostics.Reason reason) {
            super(reason.message());
            this.starting = starting;
            this.code = reason.code();
        }

        String title() { return starting ? "TUN 启动前检查失败" : "配置校验失败"; }

        String description(String app, String module, int sdk) {
            return getMessage() + "\n\nMinClash " + ProfileDiagnostics.version(app)
                + " · 当前模块 " + ProfileDiagnostics.version(module) + " · Android API " + sdk
                + "\n反馈码  " + code;
        }
    }

    static final class ProfileUnchanged extends IOException {
        ProfileUnchanged() { super("配置或 TUN 状态已变化，本次修改尚未应用。请重试。"); }
    }

    static String runRoot(String action, Command command, byte[] payload, int timeoutSeconds) throws Exception {
        String result = new String(runRootBytes(action, command, payload, timeoutSeconds), StandardCharsets.UTF_8);
        return command == Command.API ? result : result.trim();
    }

    private static final byte[] ROOT_MARKER = "MINCLASH_ROOT_OK\n".getBytes(StandardCharsets.US_ASCII);

    private static byte[] runRootBytes(String action, Command command, byte[] payload, int timeoutSeconds) throws Exception {
        if (command == Command.START || (payload != null && profileCheck(command))) {
            action = ProfileDiagnostics.capture(action, command == Command.SHARE_IMPORT
                ? "/data/adb/minclash/share/core.log" : "/data/adb/minclash/core.log");
        }
        action = "if [ \"$(id -u)\" != 0 ]; then echo MINCLASH_NO_ROOT; exit 71; fi; echo MINCLASH_ROOT_OK; " + action;
        Process process;
        try {
            process = new ProcessBuilder("su", "-c", action).redirectErrorStream(true).start();
        } catch (IOException error) {
            throw new IOException("找不到 su。请在 Root 管理器中为 MinClash 开启 su 授权。SKRoot 需要支持 su -c。", error);
        }
        Future<byte[]> exchange = ROOT_IO.submit(() -> exchange(process, command, payload));
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                throw new IOException("Root 命令超时。请检查 su 授权或查看日志。");
            }
            byte[] raw;
            try {
                raw = exchange.get(3, TimeUnit.SECONDS);
            } catch (TimeoutException error) {
                throw new IOException("读取 Root 命令结果超时。", error);
            } catch (ExecutionException error) {
                if (error.getCause() instanceof IOException io) throw io;
                throw new IOException("读取 Root 命令结果失败。", error.getCause());
            }
            return rootResult(command, raw, process.exitValue());
        } finally {
            exchange.cancel(true);
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    static byte[] rootResult(Command command, byte[] raw, int exit) throws IOException {
        int start = rootPayloadOffset(raw);
        if (start < 0) throw commandFailure(command, "MINCLASH_NO_ROOT");
        if (exit == 0) return java.util.Arrays.copyOfRange(raw, start, raw.length);
        throw commandFailure(command, new String(raw, start, raw.length - start, StandardCharsets.UTF_8));
    }

    static int rootPayloadOffset(byte[] raw) {
        // Some su implementations print a banner before running the shell.
        int start = -1;
        outer: for (int i = 0; i <= raw.length - ROOT_MARKER.length; i++) {
            for (int j = 0; j < ROOT_MARKER.length; j++)
                if (raw[i + j] != ROOT_MARKER[j]) continue outer;
            start = i + ROOT_MARKER.length;
            break;
        }
        return start;
    }

    private static boolean profileCheck(Command command) {
        return command == Command.IMPORT || command == Command.VALIDATE || command == Command.REPLACE_PROFILE
            || command == Command.SHARE_IMPORT;
    }

    static IOException commandFailure(Command command, String output) {
        boolean diagnostic = profileCheck(command) || command == Command.START;
        if (diagnostic) output = output.replace("\r\n", "\n");
        int split = diagnostic ? output.indexOf(ProfileDiagnostics.SEPARATOR) : -1;
        String result = (split < 0 ? output : output.substring(0, split)).trim();
        String log = split < 0 ? "" : output.substring(split + ProfileDiagnostics.SEPARATOR.length());
        if (result.contains("MINCLASH_NO_MODULE")) {
            return new IOException("请到设置页安装内置模块。SKRoot 可选择独立安装。");
        }
        if (result.equals("MINCLASH_NO_ROOT")) {
            return new IOException("请在 Root 管理器中为 MinClash 授予 su 权限。");
        }
        if (result.isEmpty()) {
            return new IOException(command == Command.PROTECTION_GET || command == Command.PROTECTION_POLICY
                ? "无法读取防泄漏策略。请检查模块状态后重试，配置未应用。"
                : "模块命令执行失败，请检查模块状态和日志后重试。");
        }
        String status = result.substring(result.lastIndexOf('\n') + 1);
        if (command == Command.HOTSPOT_GUARD_ON || command == Command.HOTSPOT_GUARD_OFF) {
            if (status.startsWith("Hotspot proxy is busy.")) return new IOException("热点设置正在更新，请稍后重试。");
            if (status.equals("Cannot install hotspot blocking rules.")) return new IOException("阻断规则未能安装，设置未开启。");
            if (status.equals("Could not remove hotspot blocking rules."))
                return new IOException("阻断规则未能完全撤除，热点设备可能仍然断网。请重试，或关闭热点共享代理。");
        }
        if (status.equals("MINCLASH_BUSY")) {
            return new IOException("另一项模块操作仍在进行，TUN 暂未启动。请稍后重试。");
        }
        if (command == Command.START && status.equals(ProfileDiagnostics.RUST_START)) {
            return new ProfileFailure(true, ProfileDiagnostics.diagnose(log, true));
        }
        if (profileCheck(command)) {
            switch (status) {
                case "MINCLASH_PROFILE_GEODATA":
                    return new ProfileFailure("配置依赖的地理规则数据下载失败。请在可访问数据源的网络下重试。");
                case "MINCLASH_PROFILE_TIMEOUT":
                    return new ProfileFailure("配置校验超时。请检查配置依赖的数据源是否可达。");
                case "MINCLASH_PROFILE_REJECTED":
                    return new ProfileFailure(false, ProfileDiagnostics.diagnose(log, false));
                case "MINCLASH_PROFILE_NO_TIMEOUT":
                    return new ProfileFailure("当前系统和 Root 管理器均缺少 timeout 命令，无法安全校验配置。");
                case "MINCLASH_PROFILE_REPLACE_STALE", "MINCLASH_PROFILE_REPLACE_STATE":
                    return new ProfileUnchanged();
                case "Mihomo rejected the profile or validation timed out. Check logs.":
                    return log.isEmpty() ? new ProfileFailure("配置校验失败或超时。请查看内核日志。")
                        : new ProfileFailure(false, ProfileDiagnostics.diagnose(log, false));
            }
        }
        // Published runtimes keep their original signed-off manifests.
        result = result.replace("Enable the MinClash module in Magisk first.", "请先在 Root 管理器中启用 MinClash 并取消卸载。");
        return new IOException(result.length() > 1600 ? result.substring(result.length() - 1600) : result);
    }

    private static byte[] exchange(Process process, Command command, byte[] payload) throws IOException {
        // The import command consumes stdin before returning its result. A denied su can close it early.
        Future<IOException> writer = null;
        if (payload != null) {
            writer = ROOT_IO.submit(() -> {
                try (OutputStream stdin = process.getOutputStream()) {
                    if (command == Command.IMPORT || command == Command.VALIDATE || command == Command.SHARE_IMPORT) {
                        stdin.write((payload.length + "\n").getBytes(StandardCharsets.US_ASCII));
                    }
                    stdin.write(payload);
                    return null;
                } catch (IOException error) {
                    return error;
                }
            });
        } else {
            try (OutputStream ignored = process.getOutputStream()) { }
            catch (IOException ignored) { }
        }
        try (InputStream stdout = process.getInputStream()) {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int limit = command == Command.API ? 8 * 1024 * 1024 : (command == Command.PROTECTION_GET || command == Command.PROTECTION_POLICY) ? 128 * 1024 : 32768;
            boolean truncated = false;
            int count;
            while ((count = stdout.read(buffer)) != -1) {
                int keep = Math.min(count, limit + ROOT_MARKER.length - result.size());
                if (keep > 0) result.write(buffer, 0, keep);
                truncated |= keep < count;
            }
            if (truncated && command == Command.API) throw new IOException("内核返回的代理组数据过大。");
            IOException writeFailure = null;
            if (writer != null) {
                try { writeFailure = writer.get(); }
                catch (ExecutionException error) {
                    writeFailure = error.getCause() instanceof IOException io ? io : new IOException(error.getCause());
                }
            }
            if (writeFailure != null && rootPayloadOffset(result.toByteArray()) == result.size() && process.waitFor(1, TimeUnit.SECONDS)
                && process.exitValue() == 0) throw writeFailure;
            return result.toByteArray();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("读取 Root 命令结果时中断。", error);
        } finally {
            if (writer != null) writer.cancel(true);
        }
    }

    private Module() {}
}
