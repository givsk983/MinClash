package io.minclash.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

enum LauncherIcon {
    GRAPHITE("石墨灰", "LauncherGraphite", R.drawable.ic_launcher),
    BLACK("纯黑", "LauncherBlack", R.drawable.ic_launcher_black),
    GREEN("深墨绿", "LauncherGreen", R.drawable.ic_launcher_green),
    BRIGHT_GREEN("绿底白标", "LauncherBrightGreen", R.drawable.ic_launcher_bright_green),
    WHITE("白底黑线", "LauncherWhite", R.drawable.ic_launcher_white);

    final String label;
    final int drawable;
    private final String alias;

    LauncherIcon(String label, String alias, int drawable) {
        this.label = label;
        this.alias = alias;
        this.drawable = drawable;
    }

    private ComponentName component(Context context) {
        return new ComponentName(context.getPackageName(), "io.minclash.app." + alias);
    }

    static LauncherIcon current(Context context) {
        LauncherIcon active = selected(context);
        return active != null ? active : GRAPHITE;
    }

    // The artwork fallback is not evidence of an enabled launcher alias.
    static LauncherIcon selected(Context context) {
        PackageManager packages = context.getPackageManager();
        return resolve(icon -> packages.getComponentEnabledSetting(icon.component(context)));
    }

    static LauncherIcon resolve(ToIntFunction<LauncherIcon> state) {
        boolean graphiteDefault = false;
        for (LauncherIcon icon : values()) {
            int setting = state.applyAsInt(icon);
            if (setting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return icon;
            if (icon == GRAPHITE && setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                graphiteDefault = true;
        }
        return graphiteDefault ? GRAPHITE : null;
    }

    void select(Context context) {
        PackageManager packages = context.getPackageManager();
        int flags = PackageManager.DONT_KILL_APP;
        int enabled = PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        int disabled = PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        if (Build.VERSION.SDK_INT >= 33) {
            List<PackageManager.ComponentEnabledSetting> changes = new ArrayList<>();
            for (LauncherIcon icon : values()) {
                changes.add(new PackageManager.ComponentEnabledSetting(
                    icon.component(context), icon == this ? enabled : disabled, flags));
            }
            packages.setComponentEnabledSettings(changes);
            return;
        }

        // Keep a launcher entry available if the older sequential update is interrupted.
        packages.setComponentEnabledSetting(component(context), enabled, flags);
        for (LauncherIcon icon : values()) {
            if (icon != this) packages.setComponentEnabledSetting(icon.component(context), disabled, flags);
        }
    }
}
