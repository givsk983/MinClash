package io.minclash.app;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Search the index without constructing lazy pages or opening settings dialogs. */
final class SettingsSearch {
    private final String[] terms;

    SettingsSearch(String query) {
        String normalized = normalize(query).trim();
        terms = normalized.isEmpty() ? new String[0] : normalized.split("\\s+");
    }

    boolean active() { return terms.length != 0; }

    // Null hides the row. Otherwise return the additional labels that explain the match.
    String match(String id, String group, String title, String summary, String description) {
        if (!active()) return "";
        String visible = normalize(group + " " + title + " " + summary).replace(" ", "");
        String[] labels = (description + "|" + keywords(id)).split("\\|");
        Set<String> hints = new LinkedHashSet<>();
        for (String term : terms) {
            if (visible.contains(term)) continue;
            String match = null;
            for (String label : labels) {
                if (normalize(label).replace(" ", "").contains(term)) {
                    match = label;
                    break;
                }
            }
            if (match == null) return null;
            hints.add(match);
        }
        return String.join(" · ", hints);
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "").replace('　', ' ');
    }

    static String experimentalKeywords(boolean bypass, boolean protection) {
        return (bypass ? "|绕过 TUN|游戏直连" : "") + (protection ? "|应用防泄漏保护|域名查询保护|严格 DNS" : "");
    }

    private static String keywords(String id) {
        return switch (id) {
            case "module" -> "运行组件|轻量模块怎么更新|模块更新教程|准备迁移|安装内置模块|模块更新内容|导出模块安装包|SKRoot 独立安装与移除";
            case "notification" -> "节点浮窗使用「代理组与节点」|当前应用分流|悬浮窗权限|使用情况访问权限|后台运行设置|自启动与省电|系统通知设置|通知显示位置与置顶|切换代理模式";
            case "subscription" -> "剩余流量与百分比|有效期|到期提醒天数|通知权限";
            case "private-nodes" -> "私人出口|私人节点 YAML|指定应用分流";
            case "appearance" -> "深色模式|浅色模式|跟随系统|主题颜色|界面氛围|下雪模式|微雪|飘雪|桌面图标";
            case "protection" -> "严格 DNS|域名查询保护|保护出口";
            case "connection" -> "开机自动启动|个人热点共享代理|代理中断时阻止热点直连|热点阻断|游戏加速兼容|系统路由|VPN 服务|加速器";
            case "share" -> "热点设备|热点单独配置|热点节点|双内核|共享失效阻断|热点导入 YAML 文件|共享配置自动更新";
            case "tun-settings" -> "协议栈|MTU";
            case "webrtc" -> "限制 WebRTC 连接|应用规则|直播上传|P2P";
            case "keepalive" -> "TCP 长连接|保活强度（保守、均衡、激进）";
            case "background-guide" -> "省电限制|小米自启动管理|锁屏消息延迟|冻结与后台清理|诊断报告";
            case "proxy-dns" -> "代理 DNS|跟随原配置";
            case "dns-settings" -> "Fake-IP 例外|Redir-Host|IPv6 解析 AAAA|域名嗅探|常规 DNS 上游|节点域名 DNS 上游|DoH / DoT / DoQ|过滤列表";
            case "providers" -> "更新规则集|更新节点提供者|Provider";
            case "experimental" -> "实验功能";
            case "backup" -> "导出备份|从备份恢复|密码加密|应用分流|节点收藏|自定义分类";
            default -> "";
        };
    }
}
