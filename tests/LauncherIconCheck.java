package io.minclash.app;

import static android.content.pm.PackageManager.*;
import static io.minclash.app.LauncherIcon.*;

public final class LauncherIconCheck {
    public static void main(String[] args) {
        if (resolve(i -> COMPONENT_ENABLED_STATE_DEFAULT) != GRAPHITE) throw new AssertionError();
        if (resolve(i -> i == GRAPHITE ? COMPONENT_ENABLED_STATE_DISABLED
                : COMPONENT_ENABLED_STATE_DEFAULT) != null) throw new AssertionError();
        if (resolve(i -> COMPONENT_ENABLED_STATE_DISABLED) != null) throw new AssertionError();
        for (LauncherIcon selected : values()) {
            if (resolve(i -> i == selected ? COMPONENT_ENABLED_STATE_ENABLED
                    : COMPONENT_ENABLED_STATE_DEFAULT) != selected) throw new AssertionError(selected);
        }
        System.out.println("PASS: launcher defaults, missing alias and five explicit choices");
    }
}
