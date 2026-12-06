package io.minclash.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Primary status hero card on the Overview screen with pulsing beacon and primary CTA button. */
final class ConnectionHeroCard extends LinearLayout {
    private final AppUi ui;
    private final StatusBeacon beacon;
    private final TextView stateText;
    private final TextView detailText;
    private final Button toggle;
    private boolean lastPrimary = true;
    private int lastIconTint;

    ConnectionHeroCard(Context context, Runnable onToggle) {
        super(context);
        ui = new AppUi(context);
        setOrientation(VERTICAL);
        setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(18));

        GradientDrawable connected = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[] {AppUi.tone(0xFF132C24, 0xFFE7F8F0), AppUi.CARD});
        connected.setCornerRadius(ui.dp(24));
        connected.setStroke(ui.dp(1), AppUi.tone(0xFF214A3D, 0xFFBBE8D3));

        GradientDrawable idle = AppUi.isLightMode()
            ? ui.surface(AppUi.CARD, 24)
            : ui.outlined(AppUi.CARD, 24, AppUi.BORDER, ui.dp(1));

        StateListDrawable surface = new StateListDrawable();
        surface.addState(new int[] {android.R.attr.state_activated}, connected);
        surface.addState(new int[] {}, idle);
        setBackground(surface);
        ui.styleCardElevation(this);

        LinearLayout heading = ui.row();
        LinearLayout titleGroup = ui.row();
        beacon = new StatusBeacon(context, ui);
        LinearLayout.LayoutParams beaconParams = new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20));
        beaconParams.setMarginEnd(ui.dp(8));
        titleGroup.addView(beacon, beaconParams);

        stateText = ui.title("准备连接", 22);
        stateText.setAccessibilityHeading(true);
        stateText.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        titleGroup.addView(stateText, new LayoutParams(0, -2, 1));
        heading.addView(titleGroup, new LayoutParams(0, -2, 1));

        toggle = new Button(context);
        toggle.setAllCaps(false);
        toggle.setTextSize(13);
        toggle.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        toggle.setMinWidth(0);
        toggle.setMinimumWidth(0);
        toggle.setMinHeight(ui.dp(46));
        toggle.setMinimumHeight(ui.dp(46));
        toggle.setPadding(ui.dp(14), ui.dp(10), ui.dp(16), ui.dp(10));
        toggle.setGravity(Gravity.CENTER);
        toggle.setStateListAnimator(null);
        toggle.setElevation(0);
        toggle.setCompoundDrawablePadding(ui.dp(6));
        toggle.setOnClickListener(view -> onToggle.run());
        applyButtonStyle(true);

        var configuration = getResources().getConfiguration();
        boolean stack = configuration.screenWidthDp < 360 || configuration.fontScale >= 1.3f;
        if (!stack) {
            LayoutParams action = new LayoutParams(-2, -2);
            action.setMarginStart(ui.dp(10));
            heading.addView(toggle, action);
        }
        ui.add(this, heading, 0);

        detailText = ui.label("先检测环境，再导入你的配置。", 13, AppUi.MUTED, false);
        ui.add(this, detailText, 8);
        if (stack) ui.add(this, toggle, 14);
    }

    void render(String title, String detail, String buttonText, boolean running, boolean pulsing,
                int beaconColor, boolean primaryAction, boolean enabled) {
        setActivated(running);
        beacon.setStatus(beaconColor, pulsing);
        if (!TextUtils.equals(stateText.getText(), title)) stateText.setText(title);
        if (!TextUtils.equals(detailText.getText(), detail)) detailText.setText(detail);
        if (!TextUtils.equals(toggle.getText(), buttonText)) toggle.setText(buttonText);
        toggle.setEnabled(enabled);
        if (lastPrimary != primaryAction) {
            lastPrimary = primaryAction;
            applyButtonStyle(primaryAction);
        }
        updateIconTint(enabled, primaryAction);
    }

    private void applyButtonStyle(boolean primary) {
        toggle.setActivated(primary);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {-android.R.attr.state_enabled}, ui.surface(AppUi.SURFACE_ALT, 100));
        states.addState(new int[] {}, primary
            ? ui.surface(AppUi.MINT, 100)
            : ui.outlined(AppUi.SURFACE_ALT, 100, AppUi.BORDER, ui.dp(1)));
        toggle.setBackground(new RippleDrawable(
            ColorStateList.valueOf(primary ? 0x24000000 : AppUi.RIPPLE_NEUTRAL), states, null));
        toggle.setTextColor(new ColorStateList(
            new int[][] {{-android.R.attr.state_enabled}, {}},
            new int[] {AppUi.SUBTLE, primary ? AppUi.ACCENT_ON : AppUi.TEXT}));
    }

    private void updateIconTint(boolean enabled, boolean primary) {
        int tint = !enabled ? AppUi.SUBTLE : primary ? AppUi.ACCENT_ON : AppUi.TEXT;
        if (tint == lastIconTint) return;
        lastIconTint = tint;
        Drawable icon = getContext().getDrawable(R.drawable.ic_power);
        if (icon == null) return;
        icon = icon.mutate();
        int size = ui.dp(16);
        icon.setBounds(0, 0, size, size);
        icon.setTint(tint);
        toggle.setCompoundDrawablesRelative(icon, null, null, null);
    }

    private static final class StatusBeacon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private int color = AppUi.MUTED;
        private boolean pulsing;
        private float phase;
        private ValueAnimator animator;

        StatusBeacon(Context context, AppUi ui) {
            super(context);
            density = ui.dpf(1f);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setStatus(int color, boolean pulsing) {
            this.color = color;
            this.pulsing = pulsing;
            updateAnimation();
            invalidate();
        }

        private void updateAnimation() {
            if (isAttachedToWindow() && getWindowVisibility() == VISIBLE && isShown() && pulsing) {
                if (animator == null) {
                    animator = ValueAnimator.ofFloat(0f, 1f);
                    animator.setDuration(1800);
                    animator.setRepeatCount(ValueAnimator.INFINITE);
                    animator.setRepeatMode(ValueAnimator.RESTART);
                    animator.setInterpolator(new AccelerateDecelerateInterpolator());
                    animator.addUpdateListener(a -> {
                        phase = (float) a.getAnimatedValue();
                        invalidate();
                    });
                    animator.start();
                }
            } else if (animator != null) {
                animator.cancel();
                animator = null;
                phase = 0f;
            }
        }

        @Override protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            updateAnimation();
        }

        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            updateAnimation();
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            updateAnimation();
        }

        @Override protected void onDetachedFromWindow() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            if (pulsing) {
                int alpha = Math.round(90 * (1f - phase));
                paint.setColor((color & 0x00FFFFFF) | (alpha << 24));
                float radius = (4.5f + 5.0f * phase) * density;
                canvas.drawCircle(cx, cy, radius, paint);
            } else {
                paint.setColor((color & 0x00FFFFFF) | (0x26 << 24));
                canvas.drawCircle(cx, cy, 8f * density, paint);
            }
            paint.setColor(color);
            canvas.drawCircle(cx, cy, 4.5f * density, paint);
        }
    }
}
