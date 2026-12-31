package io.minclash.app;

import java.util.HashMap;
import java.util.Set;

/** Absent only on a legacy installation. Invalid split metadata requires repair. */
record SplitStatus(int api, int selected, int running, int previous, int candidate,
                   String phase, String transaction, String error, boolean core,
                   String selectedId, String previousId, String candidateId, String failedId, boolean lab, boolean production, String bootstrapId, boolean mixed, boolean wifiHandoff, boolean privateDns, String resolverState,
                   boolean testBootstrap, boolean testUpgrade, int observedRevision, boolean stagedStart,
                   boolean stagedImage, boolean stagedImageStart) {
    private static final Set<String> FIELDS = Set.of("test_upgrade", "test_bootstrap", "observed_revision", "system_dns", "bootstrap_id", "split_live", "split_lab", "layout", "bootstrapApi", "runtime_revision",
            "running_revision", "previous_revision", "candidate_revision", "update_phase",
            "transaction_id", "last_error", "selected_id", "previous_id", "candidate_id", "failed_id", "staged_start",
            "pending_image", "staged_image_start");

    static SplitStatus parse(String output, boolean core) {
        var fields = new HashMap<String, String>();
        boolean invalid = false;
        for (String line : output.split("\\r?\\n")) {
            int equal = line.indexOf('=');
            if (equal < 0) continue;
            String key = line.substring(0, equal);
            if (!FIELDS.contains(key)) continue;
            String value = line.substring(equal + 1);
            if (fields.put(key, value) != null) invalid = true;
            if (key.endsWith("_id") && !value.matches("[0-9a-f]{64}")
                    && !(key.equals("transaction_id") && value.equals("-"))) invalid = true;
        }
        // Standalone cores also report system_dns, and manager status reports
        // pending_image for any staged package, independently of the install layout.
        if (fields.keySet().stream().allMatch(key -> key.equals("system_dns") || key.equals("pending_image"))) return null;
        String phase = fields.getOrDefault("update_phase", "repair");
        if (invalid || fields.containsKey("split_live") && fields.containsKey("split_lab") || !"split-v1".equals(fields.get("layout"))
                || !Set.of("stable", "prepared", "switching", "verifying", "confirmed", "rollback", "repair").contains(phase))
            phase = "repair";
        return new SplitStatus(number(fields.get("bootstrapApi")), number(fields.get("runtime_revision")),
                core ? number(fields.get("running_revision")) : 0, number(fields.get("previous_revision")),
                number(fields.get("candidate_revision")), phase, fields.getOrDefault("transaction_id", ""),
                fields.getOrDefault("last_error", ""), core,
                identity(fields.get("selected_id")), identity(fields.get("previous_id")),
                identity(fields.get("candidate_id")), identity(fields.get("failed_id")), "1".equals(fields.get("split_lab")) || "1".equals(fields.get("split_live")), "1".equals(fields.get("split_live")),
                identity(fields.get("bootstrap_id")), supportsMix(output), supports(output, "wifi-handoff"), supports(output, "private-system-dns"), fields.getOrDefault("system_dns",""),
                "1".equals(fields.get("test_bootstrap")), !invalid && "1".equals(fields.get("test_upgrade")), number(fields.get("observed_revision")),
                "1".equals(fields.get("staged_start")), "1".equals(fields.get("pending_image")),
                "1".equals(fields.get("staged_image_start")));
    }

    /** The private resolver reports its own health, e.g. "starting" to "ready 3", outside any update task. */
    boolean sameUpdateState(SplitStatus other) {
        return other != null && equals(new SplitStatus(other.api, other.selected, other.running, other.previous,
                other.candidate, other.phase, other.transaction, other.error, other.core, other.selectedId,
                other.previousId, other.candidateId, other.failedId, other.lab, other.production, other.bootstrapId,
                other.mixed, other.wifiHandoff, other.privateDns, resolverState, other.testBootstrap,
                other.testUpgrade, other.observedRevision, other.stagedStart, other.stagedImage,
                other.stagedImageStart));
    }

    String resolverSummary() {
        if (resolverState.matches("ready [0-9]+")) return "系统解析已隔离 " + resolverState.substring(6) + " 个 UID";
        return switch (resolverState) {
            case "starting" -> "正在启动独立解析网络";
            case "error uid" -> "存在共享 UID、系统应用或未安装的应用，部分解析未接管";
            case "error helper" -> "独立解析网络启动失败，请检查系统兼容性";
            default -> "未确认独立解析网络生效";
        };
    }

    static boolean supportsMix(String output) {
        return supports(output, "multi-subscription");
    }

    private static boolean supports(String output, String capability) {
        return java.util.Arrays.stream(output.split("\\r?\\n")).filter(line -> line.startsWith("runtime_capabilities="))
            .anyMatch(line -> java.util.Arrays.asList(line.substring(21).split(",")).contains(capability));
    }

    private static String identity(String value) {
        return value != null && value.matches("[0-9a-f]{64}") ? value : "";
    }

    private static String suffix(String id) {
        return id.isEmpty() ? "" : " · " + id.substring(0, 12);
    }

    private static int number(String value) {
        try { return Math.max(0, Integer.parseInt(value)); }
        catch (NumberFormatException ignored) { return 0; }
    }

    boolean firstUse() {
        return phase.equals("prepared") && selected == 0 && !core && candidate > 0
                && transaction.matches("[0-9a-f]{64}");
    }

    boolean repair() {
        return api == 0 || selected == 0 && !firstUse() || core && running == 0 || phase.equals("repair")
                || phase.equals("prepared") && (candidate == 0 || !selectedId.isEmpty() && selectedId.equals(candidateId));
    }

    boolean writable() {
        return !repair() && !firstUse() && !phase.equals("switching") && !phase.equals("verifying");
    }

    String candidateLabel() {
        if (candidate <= 0) return "候选运行组件";
        if (candidate > selected) return "升级至修订 " + candidate;
        if (candidate < selected || (!candidateId.isEmpty() && candidateId.equals(previousId)))
            return "回退至修订 " + candidate;
        return "切换至修订 " + candidate;
    }

    String summary() {
        if (repair()) return "运行组件需要修复";
        if (firstUse()) return "已安装，等待首次启动验证";
        if ((phase.equals("switching") || phase.equals("verifying"))
                && (error.equals("invalid") || error.equals("interrupted"))) return "正在恢复上一版本";
        return switch (phase) {
            case "prepared", "switching", "verifying" -> "verifying".equals(phase) && "offline".equals(error)
                    ? "等待系统网络" : ModuleUpdatePlan.transaction(ModuleUpdatePlan.Phase.valueOf(
                            phase.toUpperCase(java.util.Locale.ROOT))).reason();
            case "rollback" -> "已回退到上一可用版本" + failure();
            default -> core ? "运行中 · 修订 " + running : "已停止 · 已选修订 " + selected;
        };
    }

    private String failure() {
        return switch (error) {
            case "invalid" -> "，候选组件未通过检查";
            case "interrupted" -> "，上次切换中断";
            default -> "";
        };
    }

    String details(String version) {
        boolean settled = phase.equals("stable") || phase.equals("confirmed");
        return "引导版本 " + version + " · 引导协议 " + api + suffix(bootstrapId)
                + "\n运行组件 · " + summary()
                + (settled ? suffix(selectedId) : "")
                + (selected > 0 && !settled
                    ? "\n已选修订 " + selected + suffix(selectedId)
                        + (core && running > 0 ? " · 运行修订 " + running : "") : "")
                + (candidate > 0 ? "\n候选组件 · 修订 " + candidate + suffix(candidateId) : "")
                + (previous > 0 ? "\n上一组件 · 修订 " + previous + suffix(previousId) : "")
                + (failedId.isEmpty() ? "" : "\n上次失败的组件" + suffix(failedId));
    }

    int functionalRevision() { return repair() ? 0 : core ? running : selected; }
}
