package io.minclash.app;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Latency overview card with hairline bento metric tiles, unit separation, and quality bars. */
final class NetworkCheckCard extends LinearLayout {
    private final TextView[] results = new TextView[NetworkCheck.values().length];
    private final GradientDrawable[] dotDrawables = new GradientDrawable[NetworkCheck.values().length];
    private final LatencyBar[] qualityBars = new LatencyBar[NetworkCheck.values().length];
    private final AppUi ui;
    private final LinearLayout actionPill;
    private final ImageView actionIcon;
    private final TextView actionText;
    private final TextView warning;
    private final GradientDrawable actionIdleBg;
    private final GradientDrawable actionPendingBg;
    private ObjectAnimator spinAnimator;
    private boolean pending;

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
        titleTarget.setMinimumHeight(ui.dp(48));
        titleTarget.setContentDescription("连接延迟，打开封锁测试");
        titleTarget.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE), null,
            new InsetDrawable(ui.surface(0xFFFFFFFF, 12), 0, ui.dp(4), 0, ui.dp(4))));
        titleTarget.setPadding(0, 0, 0, 0);
        titleTarget.setOnClickListener(view -> {
            AppHaptics.tick(view);
            openServiceCheck.run();
        });
        titleTarget.addView(ui.iconBadge(R.drawable.ic_speed, AppUi.AMBER, AppUi.AMBER_SOFT, 30, 16));
        TextView title = ui.label("连接延迟", 15, AppUi.TEXT, true);
        title.setAccessibilityHeading(true);
        LayoutParams titleParams = new LayoutParams(-2, -2);
        titleParams.setMarginStart(ui.dp(10));
        titleTarget.addView(title, titleParams);

        LinearLayout probePill = ui.row();
        probePill.setPadding(ui.dp(8), ui.dp(3), ui.dp(6), ui.dp(3));
        probePill.setBackground(ui.outlined(AppUi.SURFACE_ALT, 100, ui.tileStrokeColor(), ui.hairlinePx()));
        probePill.addView(ui.label("封锁测试", 11, AppUi.MUTED, false));
        LayoutParams chevParams = new LayoutParams(ui.dp(12), ui.dp(12));
        chevParams.setMarginStart(ui.dp(2));
        probePill.addView(ui.icon(R.drawable.ic_chevron_right, 12, AppUi.MUTED), chevParams);
        LayoutParams cueParams = new LayoutParams(-2, -2);
        cueParams.setMarginStart(ui.dp(8));
        titleTarget.addView(probePill, cueParams);
        heading.addView(titleTarget, new LayoutParams(0, -2, 1));

        actionIdleBg = ui.outlined(AppUi.SURFACE_ALT, 100, ui.tileStrokeColor(), ui.hairlinePx());
        actionPendingBg = ui.outlined(AppUi.ACCENT_SOFT, 100, (AppUi.MINT & 0x00FFFFFF) | 0x55000000, ui.hairlinePx());

        actionPill = ui.row();
        actionPill.setGravity(Gravity.CENTER);
        actionPill.setFocusable(true);
        actionPill.setMinimumWidth(ui.dp(76));
        actionPill.setMinimumHeight(ui.dp(48));
        applyActionBackground(false);
        actionPill.setPadding(ui.dp(13), 0, ui.dp(13), 0);
        actionPill.setAccessibilityDelegate(new AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        actionPill.setOnClickListener(view -> {
            AppHaptics.confirm(view);
            retest.run();
        });
        actionIcon = ui.icon(R.drawable.ic_refresh, 14, AppUi.MUTED);
        actionPill.addView(actionIcon);
        actionText = ui.label("重测", 12, AppUi.MUTED, true);
        LayoutParams actionTextParams = new LayoutParams(-2, -2);
        actionTextParams.setMarginStart(ui.dp(5));
        actionPill.addView(actionText, actionTextParams);
        heading.addView(actionPill);
        ui.add(this, heading, 0);

        var config = getResources().getConfiguration();
        boolean stacked = config.screenWidthDp < 360 || config.fontScale >= 1.25f;
        LinearLayout grid = new LinearLayout(context);
        grid.setOrientation(stacked ? VERTICAL : HORIZONTAL);
        grid.setBaselineAligned(false);
        NetworkCheck[] order = {NetworkCheck.GOOGLE, NetworkCheck.CLOUDFLARE, NetworkCheck.BAIDU};
        for (int i = 0; i < order.length; i++) {
            NetworkCheck target = order[i];
            View dot = new View(context);
            GradientDrawable dotDrawable = ui.surface(AppUi.SUBTLE, 100);
            dot.setBackground(dotDrawable);

            TextView name = ui.label(target == NetworkCheck.BAIDU ? "百度 · 直连" : target.label,
                stacked ? 12 : 11, AppUi.MUTED, false);
            name.setMaxLines(1);
            name.setEllipsize(TextUtils.TruncateAt.END);

            TextView result = ui.label("—", stacked ? 15 : 16, AppUi.MUTED, true);
            result.setMaxLines(1);
            result.setEllipsize(TextUtils.TruncateAt.END);
            ui.tnum(result);

            LinearLayout tile;
            LayoutParams tileParams;
            LatencyBar bar = null;
            if (stacked) {
                tile = ui.row();
                tile.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
                tile.setBackground(ui.tileSurface(14));
                LayoutParams dotParams = new LayoutParams(ui.dp(6), ui.dp(6));
                dotParams.setMarginEnd(ui.dp(8));
                tile.addView(dot, dotParams);
                tile.addView(name, new LayoutParams(0, -2, 1));
                LayoutParams resultParams = new LayoutParams(-2, -2);
                resultParams.setMarginStart(ui.dp(8));
                tile.addView(result, resultParams);
                tileParams = new LayoutParams(-1, -2);
                if (i > 0) tileParams.topMargin = ui.dp(8);
            } else {
                tile = ui.column();
                tile.setPadding(ui.dp(10), ui.dp(11), ui.dp(10), ui.dp(9));
                tile.setBackground(ui.tileSurface(14));
                LinearLayout top = ui.row();
                LayoutParams dotParams = new LayoutParams(ui.dp(6), ui.dp(6));
                dotParams.setMarginEnd(ui.dp(5));
                top.addView(dot, dotParams);
                name.setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, TypedValue.COMPLEX_UNIT_SP);
                top.addView(name, new LayoutParams(0, -2, 1));
                ui.add(tile, top, 0);
                result.setAutoSizeTextTypeUniformWithConfiguration(12, 16, 1, TypedValue.COMPLEX_UNIT_SP);
                ui.add(tile, result, 6);
                bar = new LatencyBar(context, ui);
                LayoutParams barParams = new LayoutParams(-1, Math.max(2, Math.round(ui.dpf(2.5f))));
                barParams.topMargin = ui.dp(8);
                tile.addView(bar, barParams);
                tileParams = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1);
                if (i > 0) tileParams.setMarginStart(ui.dp(6));
            }
            grid.addView(tile, tileParams);
            results[target.ordinal()] = result;
            dotDrawables[target.ordinal()] = dotDrawable;
            qualityBars[target.ordinal()] = bar;
        }
        ui.add(this, grid, 8);

        warning = ui.label("", 12, AppUi.AMBER, false);
        warning.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        warning.setMinimumHeight(ui.dp(48));
        warning.setGravity(Gravity.CENTER_VERTICAL);
        warning.setFocusable(true);
        warning.setCompoundDrawablePadding(ui.dp(8));
        warning.setBackground(new RippleDrawable(
            ColorStateList.valueOf(AppUi.tone(0x28FBBF24, 0x1FD97706)),
            ui.outlined(AppUi.AMBER_SOFT, 12, AppUi.tone(0xFF4D3B1A, 0xFFFDE68A), ui.hairlinePx()),
            null));
        Drawable warningChevron = context.getDrawable(R.drawable.ic_chevron_right);
        if (warningChevron != null) {
            warningChevron = warningChevron.mutate();
            warningChevron.setTint(AppUi.AMBER);
            warningChevron.setBounds(0, 0, ui.dp(16), ui.dp(16));
            warning.setCompoundDrawablesRelative(null, null, warningChevron, null);
        }
        warning.setVisibility(GONE);
        warning.setOnClickListener(view -> {
            AppHaptics.tick(view);
            openDiagnostics.run();
        });
        ui.add(this, warning, 10);
    }

    private void applyActionBackground(boolean isPending) {
        GradientDrawable bg = isPending ? actionPendingBg : actionIdleBg;
        actionPill.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE_NEUTRAL),
            new InsetDrawable(bg, 0, ui.dp(6), 0, ui.dp(6)),
            new InsetDrawable(ui.surface(0xFFFFFFFF, 100), 0, ui.dp(6), 0, ui.dp(6))));
    }

    String currentText(NetworkCheck target) {
        return results[target.ordinal()].getText().toString();
    }

    void showResult(NetworkCheck target, String value, int color) {
        int index = target.ordinal();
        String safe = value == null ? "—" : value;
        TextView view = results[index];
        if (safe.endsWith(" ms") && safe.length() > 3) {
            SpannableString formatted = new SpannableString(safe);
            int unitStart = safe.length() - 3;
            formatted.setSpan(new RelativeSizeSpan(0.64f), unitStart, safe.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            formatted.setSpan(new ForegroundColorSpan(AppUi.MUTED), unitStart, safe.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            view.setText(formatted);
        } else {
            view.setText(safe);
        }
        view.setTextColor(color);
        dotDrawables[index].setColor(color);
        LatencyBar bar = qualityBars[index];
        if (bar != null) {
            float fraction = !safe.endsWith(" ms") ? 0f : color == AppUi.MINT ? 1.0f
                : color == AppUi.AMBER ? 0.62f
                : color == AppUi.RED ? 0.28f : 0f;
            bar.setState(fraction, color);
        }
    }

    void updateAction(boolean enabled, boolean pending) {
        if (this.pending != pending) applyActionBackground(pending);
        this.pending = pending;
        actionPill.setEnabled(enabled);
        actionPill.setClickable(enabled);
        actionText.setText(pending ? "测速中" : "重测");
        int color = pending ? AppUi.MINT : enabled ? AppUi.TEXT : AppUi.SUBTLE;
        actionText.setTextColor(color);
        Drawable iconDrawable = actionIcon.getDrawable();
        if (iconDrawable != null) iconDrawable.setTint(color);
        updateSpinner();
    }

    private void updateSpinner() {
        if (pending && isAttachedToWindow() && getWindowVisibility() == VISIBLE && isShown()) {
            if (spinAnimator == null) {
                actionIcon.resetPivot();
                spinAnimator = ObjectAnimator.ofFloat(actionIcon, View.ROTATION, 0f, 360f);
                spinAnimator.setDuration(900);
                spinAnimator.setRepeatCount(ObjectAnimator.INFINITE);
                spinAnimator.setInterpolator(new LinearInterpolator());
                spinAnimator.start();
            }
        } else if (spinAnimator != null) {
            spinAnimator.cancel();
            spinAnimator = null;
            actionIcon.setRotation(0f);
        }
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateSpinner();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateSpinner();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateSpinner();
    }

    @Override protected void onDetachedFromWindow() {
        if (spinAnimator != null) {
            spinAnimator.cancel();
            spinAnimator = null;
            actionIcon.setRotation(0f);
        }
        super.onDetachedFromWindow();
    }

    void showWarning(String text) {
        warning.setText(text);
        warning.setVisibility(text == null || text.isEmpty() ? GONE : VISIBLE);
    }

    private static final class LatencyBar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final int trackColor;
        private float fraction;
        private int fillColor;

        LatencyBar(Context context, AppUi ui) {
            super(context);
            trackColor = AppUi.tone(0x16FFFFFF, 0x100F172A);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setState(float fraction, int color) {
            if (this.fraction == fraction && this.fillColor == color) return;
            this.fraction = fraction;
            this.fillColor = color;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float r = h / 2f;
            paint.setColor(trackColor);
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, r, r, paint);
            if (fraction > 0f) {
                paint.setColor(fillColor);
                rect.set(0f, 0f, Math.max(h, w * fraction), h);
                canvas.drawRoundRect(rect, r, r, paint);
            }
        }
    }
}
