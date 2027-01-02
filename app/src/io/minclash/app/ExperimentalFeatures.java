package io.minclash.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import org.json.JSONObject;

/** Local opt-in and shutdown for experimental routing features. */
final class ExperimentalFeatures {
    static final String KEY = "experimental_features";

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) {
        return SelectionProvider.flag(context, KEY);
    }

    static void enable(Context context) {
        preferences(context).edit().putBoolean(KEY, true).apply();
    }

    // Protection can be switched off live; the module keeps TUN and the other apps running.
    static Module.Status disable(Context context, Module.Status before) throws Exception {
        if (!needsProtectionOff(before)) {
            saveOff(context);
            return before;
        }
        BackupStore.requireResolved(context);
        Module.run(Module.Command.PROTECTION_OFF, null);
        saveOff(context);
        return Module.status();
    }

    private static void saveOff(Context context) throws IOException {
        if (enabled(context) && !preferences(context).edit().putBoolean(KEY, false).commit()) {
            throw new IOException("无法保存总开关状态，请重试。");
        }
    }

    private static boolean needsProtectionOff(Module.Status status) throws Exception {
        if (!status.protection) return false;
        if (status.protectionArmed || status.runtime.protectionDegraded()) return true;
        JSONObject remote = new JSONObject(Module.run(Module.Command.PROTECTION_GET, null));
        return remote.optBoolean("residual") || ProtectionPolicy.parse(remote.getJSONObject("policy")).enabled();
    }

    private ExperimentalFeatures() {}
}
