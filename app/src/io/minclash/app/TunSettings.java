package io.minclash.app;

import java.io.IOException;
import org.json.JSONObject;

// meow runs a single TUN stack, so MTU is the only device setting the App manages.
record TunSettings(int mtu) {
    static final int MIN_MTU = 1280;
    static final int MAX_MTU = 9000;
    static final TunSettings DEFAULT = new TunSettings(1500);

    TunSettings {
        if (mtu < MIN_MTU || mtu > MAX_MTU) {
            throw new IllegalArgumentException("MTU 请输入 " + MIN_MTU + " 到 " + MAX_MTU + " 之间的整数。");
        }
    }

    // Older Apps and backups also saved a "stack" choice. It no longer has any effect and is ignored.
    static TunSettings fromJson(JSONObject fields) throws IOException {
        Object mtu = fields.opt("mtu");
        if (!(mtu instanceof Integer || mtu instanceof Long)) throw new IOException("无法读取 TUN MTU。");
        try { return new TunSettings(Math.toIntExact(((Number) mtu).longValue())); }
        catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new IOException("TUN MTU 无效。", invalid);
        }
    }

    String summary() { return "MTU " + mtu; }
}
