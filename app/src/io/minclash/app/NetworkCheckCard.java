package io.minclash.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Latency overview card with 3 recessed bento metric tiles and warning banner. */
final class NetworkCheckCard extends LinearLayout {
    private final TextView[] results = new TextView[NetworkCheck.values().length];
    private final GradientDrawable[] dotDrawables = new GradientDrawable[NetworkCheck.values().length];
    private final AppUi ui;
    private final LinearLayout actionPill;
    private final TextView actionText;
    private final TextView warning;

    NetworkCheckCard(Context context, Runnable openServiceCheck, Runnable retest, Runnable openDiagnostics) {
        super(context);
        ui = new AppUi(context);
        setOrientation(VERTICAL);
        setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(16));
        setBackground(ui.overviewCardSurface());
        ui.styleCardElevation(this);

        LinearLayout heading = ui.row();
        LinearLayout titleTarget = ui.row();
        titleTarget.setFocusable(true);
        titleTarget.setMinimumHeight(ui.dp(44));
        titleTarget.setContentDescription("连接延迟，打开封锁测试");
        titleTarget.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE), null, ui.surface(0xFFFFFFFF, 12)));
        titleTarget.setOnClickListener(view -> openServiceCheck.run());
        titleTarget.addView(ui.iconBadge(R.drawable.ic_speed, AppUi.MINT, AppUi.ACCENT_SOFT, 30, 16));
        TextView title = ui.label("连接延迟", 15, AppUi.TEXT, true);
        title.setAccessibilityHeading(true);
        LayoutParams titleParams = new LayoutParams(-2, -2);
        titleParams.setMarginStart(ui.dp(10));
        titleTarget.addView(title, titleParams);
        TextView probeCue = ui.label("封锁测试", 11, AppUi.MUTED, false);
        LayoutParams cueParams = new LayoutParams(-2, -2);
        cueParams.setMarginStart(ui.dp(6));
        titleTarget.addView(probeCue, cueParams);
        LayoutParams chevParams = new LayoutParams(ui.dp(14), ui.dp(14));
        chevParams.setMarginStart(ui.dp(2));
        titleTarget.addView(ui.icon(R.drawable.ic_chevron_right, 14, AppUi.MUTED), chevParams);
        heading.addView(titleTarget, new LayoutParams(0, -2, 1));

        actionPill = ui.row();
        actionPill.setFocusable(true);
        actionPill.setMinimumHeight(ui.dp(36));
        actionPill.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        actionPill.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE_NEUTRAL),
            ui.surface(AppUi.SURFACE_ALT, 100), null));
        actionPill.setAccessibilityDelegate(new AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        actionPill.setOnClickListener(view -> retest.run());
        actionPill.addView(ui.icon(R.drawable.ic_refresh, 13, AppUi.MUTED));
        actionText = ui.label("重测", 12, AppUi.MUTED, true);
        LayoutParams actionTextParams = new LayoutParams(-2, -2);
        actionTextParams.setMarginStart(ui.dp(4));
        actionPill.addView(actionText, actionTextParams);
        heading.addView(actionPill);
        ui.add(this, heading, 0);

        LinearLayout grid = new LinearLayout(context);
        grid.setOrientation(HORIZONTAL);
        grid.setBaselineAligned(false);
        NetworkCheck[] order = {NetworkCheck.GOOGLE, NetworkCheck.CLOUDFLARE, NetworkCheck.BAIDU};
        for (int i = 0; i < order.length; i++) {
            NetworkCheck target = order[i];
            LinearLayout tile = ui.column();
            tile.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
            tile.setBackground(ui.surface(AppUi.SURFACE_ALT, 14));

            LinearLayout top = ui.row();
            View dot = new View(context);
            GradientDrawable dotDrawable = ui.surface(AppUi.SUBTLE, 100);
            dot.setBackground(dotDrawable);
            LayoutParams dotParams = new LayoutParams(ui.dp(6), ui.dp(6));
            dotParams.setMarginEnd(ui.dp(6));
            top.addView(dot, dotParams);
            TextView name = ui.line(11, AppUi.MUTED, false);
            name.setText(target == NetworkCheck.BAIDU ? "百度 · 直连" : target.label);
            top.addView(name, new LayoutParams(0, -2, 1));
            ui.add(tile, top, 0);

            TextView result = ui.line(15, AppUi.MUTED, true);
            result.setText("—");
            ui.tnum(result);
            ui.add(tile, result, 6);

            LayoutParams tileParams = new LayoutParams(0, -2, 1);
            if (i > 0) tileParams.setMarginStart(ui.dp(8));
            grid.addView(tile, tileParams);
            results[target.ordinal()] = result;
            dotDrawables[target.ordinal()] = dotDrawable;
        }
        ui.add(this, grid, 10);

        warning = ui.label("", 12, AppUi.AMBER, false);
        warning.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        warning.setBackground(ui.surface(AppUi.AMBER_SOFT, 12));
        warning.setVisibility(GONE);
        warning.setOnClickListener(view -> openDiagnostics.run());
        ui.add(this, warning, 10);
    }

    String currentText(NetworkCheck target) {
        return results[target.ordinal()].getText().toString();
    }

    void showResult(NetworkCheck target, String value, int color) {
        int index = target.ordinal();
        results[index].setText(value);
        results[index].setTextColor(color);
        dotDrawables[index].setColor(color);
    }

    void updateAction(boolean enabled, boolean pending) {
        actionPill.setEnabled(enabled);
        actionPill.setClickable(enabled);
        actionText.setText(pending ? "测速中" : "重测");
        actionText.setTextColor(enabled ? AppUi.TEXT : AppUi.SUBTLE);
    }

    void showWarning(String text) {
        warning.setText(text);
        warning.setVisibility(text == null || text.isEmpty() ? GONE : VISIBLE);
    }
}
