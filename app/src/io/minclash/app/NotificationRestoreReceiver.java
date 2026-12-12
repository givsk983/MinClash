package io.minclash.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** System broadcasts may restore the user's enabled foreground controls without opening the UI. */
public final class NotificationRestoreReceiver extends BroadcastReceiver {
    static void setStandaloneBoot(Context context, boolean enabled) {
        context.getSharedPreferences("standalone", Context.MODE_PRIVATE).edit().putBoolean("boot", enabled).apply();
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
            && context.getSharedPreferences("standalone", Context.MODE_PRIVATE).getBoolean("boot", false)) {
            PendingResult pending = goAsync();
            new Thread(() -> {
                try {
                    // Only launch after explicit opt-in. Never start a manager-owned module here.
                    Module.runRoot(Module.MODULE_DIR + """
                        [ "$MODDIR" = /data/adb/minclash/standalone ] || exit 0
                        [ -f "$MODDIR/.boot-on" ] && [ -s /data/adb/minclash/config.yaml ] || exit 0
                        /system/bin/nohup /system/bin/sh "$MODDIR/control.sh" start </dev/null >>/data/adb/minclash/core.log 2>&1 &
                        """, null, null, 7);
                } catch (Exception error) {
                    android.util.Log.w("MinClash", "Standalone boot request failed", error);
                } finally {
                    pending.finish();
                }
            }, "minclash-standalone-boot").start();
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
            || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            ProxyNotificationService.restore(context);
            SubscriptionReminders.request(context);
        }
    }
}
