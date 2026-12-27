package io.minclash.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A single overview action with optional leading icon badge and summary chip. */
final class OverviewActionRow extends LinearLayout {
    private final TextView detail;

    OverviewActionRow(Context context, String title, boolean withSummary, Runnable action) {
        this(context, title, withSummary, 0, 0, 0, action);
    }

    OverviewActionRow(Context context, String title, boolean withSummary, int iconRes, int iconTint, int iconBg,
                      Runnable action) {
        super(context);
        AppUi ui = new AppUi(context);
        setGravity(Gravity.CENTER_VERTICAL);
        setPaddingRelative(ui.dp(16), ui.dp(12), ui.dp(14), ui.dp(12));
        setMinimumHeight(ui.dp(54));
        setFocusable(true);
        setScreenReaderFocusable(true);
        setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE), null, ui.surface(Color.WHITE, 0)));
        setOnClickListener(view -> action.run());

        if (iconRes != 0) {
            View badge = ui.iconBadge(iconRes, iconTint, iconBg, 32, 16);
            LayoutParams badgeParams = new LayoutParams(ui.dp(32), ui.dp(32));
            badgeParams.setMarginEnd(ui.dp(12));
            addView(badge, badgeParams);
        }

        TextView name = ui.label(title, 14, AppUi.TEXT, true);
        name.setDuplicateParentStateEnabled(true);
        name.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
            new int[] {AppUi.SUBTLE, AppUi.TEXT}));

        if (withSummary) {
            detail = ui.line(12, AppUi.MUTED, false);
            detail.setText("—");
            detail.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            detail.setBackground(ui.outlined(AppUi.SURFACE_ALT, 100, ui.tileStrokeColor(), ui.hairlinePx()));
        } else {
            detail = null;
        }

        var configuration = getResources().getConfiguration();
        boolean stack = withSummary && (configuration.screenWidthDp < 360 || configuration.fontScale >= 1.3f);
        if (stack) {
            LinearLayout text = ui.column();
            text.setDuplicateParentStateEnabled(true);
            ui.add(text, name, 0);
            LayoutParams chipParams = new LayoutParams(-2, -2);
            chipParams.topMargin = ui.dp(4);
            text.addView(detail, chipParams);
            addView(text, new LayoutParams(0, -2, 1));
        } else if (withSummary) {
            addView(name, new LayoutParams(-2, -2));
            FrameLayout chipSlot = new FrameLayout(context);
            chipSlot.addView(detail, new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL));
            LayoutParams slotParams = new LayoutParams(0, -2, 1);
            slotParams.setMarginStart(ui.dp(10));
            addView(chipSlot, slotParams);
        } else {
            addView(name, new LayoutParams(0, -2, 1));
        }

        ImageView chevron = ui.icon(R.drawable.ic_chevron_right, 16, AppUi.SUBTLE);
        LayoutParams arrowParams = new LayoutParams(ui.dp(16), ui.dp(16));
        arrowParams.setMarginStart(ui.dp(8));
        addView(chevron, arrowParams);
    }

    void summary(String value) {
        if (detail == null) return;
        String safe = value == null ? "—" : value;
        if (!TextUtils.equals(detail.getText(), safe)) detail.setText(safe);
        boolean unavailable = safe.isEmpty() || "—".equals(safe) || "暂不可用".equals(safe);
        detail.setTextColor(unavailable ? AppUi.MUTED : AppUi.TEXT);
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.55f);
    }

    @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
}
