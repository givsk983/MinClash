package io.minclash.app;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.VpnService;
import java.util.HashMap;
import java.util.Map;

/** Package metadata ranks suggestions only. It never authorizes a bypass. */
final class GameRouting {
    @SuppressWarnings("deprecation")
    static Map<String, String> hints(PackageManager manager) {
        Map<String, String> hints = new HashMap<>();
        try {
            for (ApplicationInfo app : manager.getInstalledApplications(0)) {
                if (app.category == ApplicationInfo.CATEGORY_GAME || (app.flags & ApplicationInfo.FLAG_IS_GAME) != 0) {
                    hints.put(app.packageName, "游戏");
                }
            }
        } catch (SecurityException ignored) { }
        try {
            for (ResolveInfo result : manager.queryIntentServices(new Intent(VpnService.SERVICE_INTERFACE), 0)) {
                var service = result.serviceInfo;
                if (service == null || !android.Manifest.permission.BIND_VPN_SERVICE.equals(service.permission)) continue;
                boolean system = (service.applicationInfo.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                hints.put(service.packageName, system ? "系统 VPN 服务" : "VPN 服务");
            }
        } catch (SecurityException ignored) { }
        return hints;
    }

    private GameRouting() {}
}
