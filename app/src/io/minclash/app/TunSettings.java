package io.minclash.app;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

record TunSettings(String stack, int mtu) {
    static final int MIN_MTU = 1280;
    static final int MAX_MTU = 9000;
    static final List<String> STACKS = List.of("mips", "mixed", "system", "gvisor");
    static final TunSettings DEFAULT = new TunSettings("mips", 1500);

    // Saved settings can come from a different module. Restrict new choices without breaking old backups.
    static List<String> stacksFor(Module.Status installed) {
        return installed.runtime.rustStandalone() ? List.of(DEFAULT.stack()) : STACKS;
    }

    TunSettings {
        if (!STACKS.contains(stack)) throw new IllegalArgumentException("不支持的 TUN 协议栈。");
        if (mtu < MIN_MTU || mtu > MAX_MTU) {
            throw new IllegalArgumentException("MTU 请输入 " + MIN_MTU + " 到 " + MAX_MTU + " 之间的整数。");
        }
    }

    static TunSettings fromJson(JSONObject fields) throws IOException {
        Object stack = fields.opt("stack");
        Object mtu = fields.opt("mtu");
        if (!(stack instanceof String name) || !(mtu instanceof Integer || mtu instanceof Long)) {
            throw new IOException("无法读取 TUN 协议栈或 MTU。");
        }
        try { return new TunSettings(name.toLowerCase(Locale.ROOT), Math.toIntExact(((Number) mtu).longValue())); }
        catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new IOException("TUN 协议栈或 MTU 无效。", invalid);
        }
    }

    String summary() { return stack + "  ·  MTU " + mtu; }
}
