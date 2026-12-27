package io.minclash.app;

public final class SettingsSearchCheck {
    private static String notification(String query) {
        return new SettingsSearch(query).match("notification", "常用", "通知栏控制",
            "已开启 · 连接、网速与快捷切换", "连接、网速与快捷切换");
    }

    public static void main(String[] args) {
        require(new SettingsSearch("更新教程").match("module", "设置", "内核与模块", "", "")
            .contains("模块更新教程"), "lightweight module update guide");
        require("".equals(notification(" 　")), "clear restores the index");
        require("".equals(notification("常用 通知栏 已开启")), "section, title and live summary");
        require(notification("悬浮窗").contains("悬浮窗权限"), "nested permission label");
        require(notification("节点　代理组").equals("节点浮窗使用「代理组与节点」"), "deduplicated switch match");
        require(notification("通知 代理组").contains("代理组"), "match across title and switch");
        require(notification("通知 MTU") == null, "all query terms are required");
        require(notification("不存在") == null, "no results");
        require(new SettingsSearch("游戏 VPN").match("connection", "连接", "连接与启动", "", "")
            .contains("游戏加速兼容"), "game and VPN routing settings");
        require(new SettingsSearch("Tun  mtu").match("tun-settings", "连接", "TUN 高级设置",
            "调整协议栈和 MTU", "").isEmpty(), "case-insensitive multiple words");
        String fixed = "协议栈固定为 mips，可调整 MTU";
        require(new SettingsSearch("mips").match("tun-settings", "连接", "TUN 高级设置", fixed, "").isEmpty(),
            "mips is searchable on Rust");
        for (String stack : new String[] {"mixed", "system", "gVisor"}) {
            require(new SettingsSearch(stack).match("tun-settings", "连接", "TUN 高级设置", fixed, "") == null,
                "do not advertise unavailable stacks through hints");
            require(new SettingsSearch(stack).match("tun-settings", "连接", "TUN 高级设置",
                "MTU 与协议栈 · mips / mixed / system / gvisor", "").isEmpty(), "compatible module keeps stack search");
        }
        require(new SettingsSearch("fake_ip").match("dns-settings", "DNS 与规则集", "DNS 高级设置",
            "解析器", "").contains("Fake-IP"), "DNS aliases");
        require(new SettingsSearch("dns查询").match("proxy-dns", "DNS 与规则集", "DNS 查询出口",
            "", "").isEmpty(), "optional space inside a bilingual title");
        require(new SettingsSearch("密码").match("backup", "管理", "备份与恢复",
            "", "").contains("加密"), "lazy settings available before opening");
        require(new SettingsSearch("下雪模式").match("appearance", "常用", "外观",
            "深色模式 · 石墨灰", "深浅色、氛围与桌面图标").contains("下雪模式"), "snow switch keyword");
        require(new SettingsSearch("下雪").match("appearance", "常用", "外观",
            "深色模式 · 石墨灰", "深浅色、氛围与桌面图标").contains("下雪"), "snow atmosphere keyword");
        require(new SettingsSearch("微雪").match("appearance", "常用", "外观",
            "深色模式 · 石墨灰", "深浅色、氛围与桌面图标").contains("微雪"), "subtle snow keyword");
        System.out.println("PASS: settings search, nested options, multi-term, empty and no results.");
    }

    private static void require(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
}
