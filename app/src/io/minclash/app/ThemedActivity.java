package io.minclash.app;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/** Applies the saved palette and edge-to-edge system bar styling before widgets are created. */
public abstract class ThemedActivity extends Activity {
    private boolean lightTheme;
    private final Set<Dialog> trackedDialogs = new LinkedHashSet<>();

    @Override protected void onCreate(Bundle state) {
        lightTheme = AppUi.isLight(this);
        AppUi.configure(this);
        setTheme(lightTheme ? R.style.AppThemeLight : R.style.AppTheme);
        super.onCreate(state);
        configureSystemBars();
    }

    @Override protected void onResume() {
        super.onResume();
        if (lightTheme != AppUi.isLight(this)) recreate();
    }

    protected final boolean isLightTheme() {
        return lightTheme;
    }

    protected final <T extends Dialog> T trackDialog(T dialog) {
        trackedDialogs.removeIf(d -> !d.isShowing());
        if (dialog != null) trackedDialogs.add(dialog);
        return dialog;
    }

    @Override protected void onDestroy() {
        for (Dialog dialog : new ArrayList<>(trackedDialogs)) {
            try {
                if (dialog.isShowing()) dialog.dismiss();
            } catch (Exception ignored) { }
        }
        trackedDialogs.clear();
        super.onDestroy();
    }

    private void configureSystemBars() {
        Window window = getWindow();
        if (window == null) return;
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
            window.setStatusBarContrastEnforced(false);
        }
        View decor = window.getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(lightTheme ? mask : 0, mask);
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (lightTheme) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    static void applyEdgeToEdge(View target, int leftDp, int topDp, int rightDp, int bottomDp, boolean includeIme) {
        AppUi ui = new AppUi(target.getContext());
        int baseLeft = ui.dp(leftDp);
        int baseTop = ui.dp(topDp);
        int baseRight = ui.dp(rightDp);
        int baseBottom = ui.dp(bottomDp);
        target.setPadding(baseLeft, baseTop, baseRight, baseBottom);
        target.setOnApplyWindowInsetsListener((view, insets) -> {
            int left;
            int top;
            int right;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = safe.left;
                top = safe.top;
                right = safe.right;
                bottom = includeIme
                    ? Math.max(safe.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom)
                    : safe.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(baseLeft + left, baseTop + top, baseRight + right, baseBottom + bottom);
            return insets;
        });
        target.requestApplyInsets();
    }
}
