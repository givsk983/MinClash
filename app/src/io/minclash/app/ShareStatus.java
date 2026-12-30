package io.minclash.app;

import java.util.List;

/** What the module reports about independent sharing, and how the App words it.
 *  `blocking` is the saved choice, `guard` is what the rules really do. */
record ShareStatus(boolean available, boolean profile, boolean enabled, boolean blocking, String state, String reason,
                   String guard, List<String> devices, String core) {
    enum Tone { NEUTRAL, GOOD, WAITING, PROBLEM }

    static ShareStatus parse(String output) {
        boolean available = false, profile = false, enabled = false, blocking = true;
        String state = "off", reason = "none", guard = "unknown", core = "";
        List<String> devices = List.of();
        for (String line : output.split("\\r?\\n")) {
            int split = line.indexOf('=');
            if (split < 0 || !line.startsWith("share")) continue;
            String value = line.substring(split + 1);
            switch (line.substring(0, split)) {
                case "share" -> available = value.equals("1");
                case "share_profile" -> profile = value.equals("1");
                case "share_blocking" -> blocking = !value.equals("0");
                case "share_enabled" -> enabled = value.equals("1");
                case "share_state" -> state = switch (value) {
                    case "off", "waiting", "starting", "retrying", "active", "active_ipv4", "stopped" -> value;
                    default -> "error";
                };
                case "share_reason" -> reason = value.matches("[a-z_]{1,20}") ? value : "none";
                case "share_guard" -> guard = switch (value) {
                    case "off", "ready", "waiting", "partial", "error" -> value;
                    default -> "unknown";
                };
                case "share_devices" -> {
                    if (value.matches("[A-Za-z0-9_.,-]{1,200}") && !value.equals("-")) devices = List.of(value.split(","));
                }
                case "share_core" -> core = value.matches("[1-9][0-9]{0,9}") ? value : "";
                default -> { }
            }
        }
        return new ShareStatus(available, profile, available && enabled, blocking, state, reason, guard, devices, core);
    }

    boolean active() { return enabled && (state.equals("active") || state.equals("active_ipv4")); }
    /** Clients are connected, or were a moment ago, but nothing serves them. */
    boolean broken() { return enabled && List.of("retrying", "error", "stopped").contains(state); }

    Tone tone() {
        if (!enabled) return Tone.NEUTRAL;
        return active() ? Tone.GOOD : broken() ? Tone.PROBLEM : Tone.WAITING;
    }

    String title() {
        if (!enabled) return "未开启";
        return switch (state) {
            case "active", "active_ipv4" -> "热点设备已使用独立配置";
            case "waiting" -> "等待热点开启";
            case "starting", "off" -> "正在启动";
            case "retrying" -> "启动失败，正在重试";
            case "stopped" -> "共享服务已停止";
            default -> "暂时无法接管热点";
        };
    }

    String detail() {
        if (!enabled) return profile ? "开启后，热点设备使用下面选择的配置和节点，与手机本机的代理互不影响。"
            : "请先在下面选择一份配置，再开启。";
        return switch (state) {
            case "active" -> "手机停止代理或切换配置时，热点设备不受影响。";
            case "active_ipv4" -> "当前仅支持 IPv4，热点设备的 IPv6 流量已阻止，避免绕过代理。";
            case "waiting" -> "打开系统热点或 USB 网络共享后自动开始，无需手动启动。";
            case "starting", "off" -> "通常需要几秒。" + offline();
            case "stopped" -> "请关闭后重新开启。如果反复出现，请查看模块日志。";
            default -> cause() + offline();
        };
    }

    private String cause() {
        return switch (reason) {
            case "profile" -> "找不到共享配置，请重新选择配置。";
            case "core" -> "共享内核未能启动。可更换配置后再试，或查看模块日志。";
            case "address" -> "其他网络占用了共享所需的地址（198.19 网段）。断开该网络或 VPN 后会自动恢复。";
            case "device" -> "共享所需的虚拟网卡被占用，重启手机后再试。";
            case "bpf" -> "系统的热点硬件加速仍在运行，请重启手机一次。";
            case "bpf_unknown" -> "暂时无法确认热点硬件加速是否已关闭，正在重新检查。";
            case "offload" -> "暂时无法关闭系统的热点硬件加速，正在重试。";
            case "routes", "firewall" -> "系统未接受共享所需的网络规则，正在重试。";
            case "cleanup" -> "上一次的共享规则未能清理，正在重试。";
            default -> "正在重试。";
        };
    }

    private String offline() {
        return switch (guard) {
            case "ready" -> "热点设备暂时断网，恢复后自动联网。";
            case "off" -> "恢复前，热点设备可能直接联网。";
            default -> "";
        };
    }

    String guardSummary() {
        if (!blocking) return "关闭后，共享中断期间热点设备可能直接联网，暴露真实地址。";
        if (!enabled) return "共享中断时，热点设备会断网，不会绕过代理直接联网。";
        return switch (guard) {
            case "ready" -> "已就绪。共享中断时，热点设备会断网。";
            case "waiting" -> "热点打开后生效。";
            case "partial" -> "IPv4 和 IPv6 只有一项阻断成功，热点设备仍可能直接联网，正在重试。";
            case "error" -> "阻断规则未生效，热点设备仍可能直接联网，正在重试。";
            default -> "共享中断时，热点设备会断网。";
        };
    }
}
