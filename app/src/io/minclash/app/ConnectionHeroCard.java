package io.minclash.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Primary status hero card on the Overview screen with animated tone surface, ambient glow, and pulsing beacon. */
final class ConnectionHeroCard extends LinearLayout {
    private static final int TONE_IDLE = 0;
    private static final int TONE_RUNNING = 1;
    private static final int TONE_AMBER = 2;

    private final AppUi ui;
    private final StatusBeacon beacon;
    private final TextView stateText;
    private final TextView detailText;
    private final Button toggle;
    private final GradientDrawable surface;
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final RectF cardRect = new RectF();
    private final float cornerRadiusPx;
    private final int strokePx;

    private int currentTone = -1;
    private int curStart;
    private int curEnd;
    private int curStroke;
    private float curGlowAlpha;
    private int glowColor = AppUi.MINT;
    private ValueAnimator toneAnimator;

    private boolean lastPrimary = true;
    private boolean lastEnabled = true;
    private int lastIconTint;

    ConnectionHeroCard(Context context, Runnable onToggle) {
        super(context);
        ui = new AppUi(context);
        setOrientation(VERTICAL);
        setWillNotDraw(false);
        setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(18));

        cornerRadiusPx = ui.dp(24);
        strokePx = ui.hairlinePx();
        surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[] {idleStart(), idleEnd()});
        surface.setCornerRadius(cornerRadiusPx);
        surface.setStroke(strokePx, ui.cardStrokeColor());
        setBackground(surface);
        ui.styleCardElevation(this);

        applyTone(TONE_IDLE, false);

        LinearLayout heading = ui.row();
        LinearLayout titleGroup = ui.row();
        beacon = new StatusBeacon(context, ui);
        LinearLayout.LayoutParams beaconParams = new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22));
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
        toggle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        toggle.setMinWidth(0);
        toggle.setMinimumWidth(0);
        toggle.setMinHeight(ui.dp(46));
        toggle.setMinimumHeight(ui.dp(46));
        toggle.setPadding(ui.dp(15), ui.dp(10), ui.dp(17), ui.dp(10));
        toggle.setGravity(Gravity.CENTER);
        toggle.setStateListAnimator(null);
        toggle.setCompoundDrawablePadding(ui.dp(6));
        toggle.setOnClickListener(view -> {
            AppHaptics.confirm(view);
            onToggle.run();
        });
        applyButtonStyle(true, true);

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
        int nextTone = running ? TONE_RUNNING : beaconColor == AppUi.AMBER ? TONE_AMBER : TONE_IDLE;
        if (nextTone != currentTone) applyTone(nextTone, currentTone >= 0);

        beacon.setStatus(beaconColor, pulsing, running);
        if (!TextUtils.equals(stateText.getText(), title)) stateText.setText(title);
        if (!TextUtils.equals(detailText.getText(), detail)) detailText.setText(detail);
        if (!TextUtils.equals(toggle.getText(), buttonText)) toggle.setText(buttonText);
        toggle.setEnabled(enabled);
        if (lastPrimary != primaryAction || lastEnabled != enabled) {
            lastPrimary = primaryAction;
            lastEnabled = enabled;
            applyButtonStyle(primaryAction, enabled);
        }
        updateIconTint(enabled, primaryAction);
    }

    private int idleStart() { return AppUi.tone(0xFF171C24, 0xFFFFFFFF); }
    private int idleEnd() { return AppUi.tone(AppUi.CARD, 0xFFFFFFFF); }

    private void applyTone(int tone, boolean animate) {
        currentTone = tone;
        int targetStart = switch (tone) {
            case TONE_RUNNING -> AppUi.tone(0xFF123026, 0xFFE4F8EE);
            case TONE_AMBER -> AppUi.tone(0xFF282113, 0xFFFEF7E4);
            default -> idleStart();
        };
        int targetEnd = switch (tone) {
            case TONE_RUNNING -> AppUi.tone(0xFF141B20, 0xFFFFFFFF);
            case TONE_AMBER -> AppUi.tone(0xFF15191F, 0xFFFFFFFF);
            default -> idleEnd();
        };
        int targetStroke = switch (tone) {
            case TONE_RUNNING -> AppUi.tone(0xFF245746, 0xFFA7E3C6);
            case TONE_AMBER -> AppUi.tone(0xFF4F3E1C, 0xFFF5D88B);
            default -> ui.cardStrokeColor();
        };
        float targetGlow = switch (tone) {
            case TONE_RUNNING -> AppUi.isLightMode() ? 0.16f : 0.22f;
            case TONE_AMBER -> AppUi.isLightMode() ? 0.13f : 0.18f;
            default -> 0f;
        };
        int nextGlowColor = tone == TONE_AMBER ? AppUi.AMBER : AppUi.MINT;
        if (glowColor != nextGlowColor && targetGlow > 0f) {
            glowColor = nextGlowColor;
            rebuildGlowShader();
        } else if (tone != TONE_IDLE) {
            glowColor = nextGlowColor;
        }

        if (toneAnimator != null) {
            toneAnimator.cancel();
            toneAnimator = null;
        }
        if (!animate || !isAttachedToWindow()) {
            setSurfaceColors(targetStart, targetEnd, targetStroke, targetGlow);
            return;
        }
        int startFrom = curStart;
        int endFrom = curEnd;
        int strokeFrom = curStroke;
        float glowFrom = curGlowAlpha;
        toneAnimator = ValueAnimator.ofFloat(0f, 1f);
        toneAnimator.setDuration(260);
        toneAnimator.setInterpolator(new DecelerateInterpolator());
        toneAnimator.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            setSurfaceColors(
                AppUi.lerpColor(startFrom, targetStart, t),
                AppUi.lerpColor(endFrom, targetEnd, t),
                AppUi.lerpColor(strokeFrom, targetStroke, t),
                glowFrom + (targetGlow - glowFrom) * t);
        });
        toneAnimator.start();
    }

    private void setSurfaceColors(int start, int end, int stroke, float glowAlpha) {
        curStart = start;
        curEnd = end;
        curStroke = stroke;
        curGlowAlpha = glowAlpha;
        surface.setColors(new int[] {start, end});
        surface.setStroke(strokePx, stroke);
        invalidate();
    }

    private void rebuildGlowShader() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        int rgb = glowColor & 0x00FFFFFF;
        float radius = Math.max(w * 0.65f, h * 1.35f);
        glowPaint.setShader(new RadialGradient(w * 0.14f, h * 0.18f, radius,
            new int[] {rgb | 0xFF000000, rgb}, new float[] {0f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cardRect.set(0f, 0f, w, h);
        clipPath.reset();
        clipPath.addRoundRect(cardRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);
        rebuildGlowShader();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (curGlowAlpha > 0.005f && glowPaint.getShader() != null) {
            glowPaint.setAlpha(Math.round(curGlowAlpha * 255f));
            canvas.save();
            canvas.clipPath(clipPath);
            canvas.drawRect(cardRect, glowPaint);
            canvas.restore();
        }
    }

    private void applyButtonStyle(boolean primary, boolean enabled) {
        toggle.setActivated(primary);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {-android.R.attr.state_enabled}, ui.surface(AppUi.SURFACE_ALT, 100));
        if (primary) {
            GradientDrawable primaryFill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {AppUi.tone(0xFF3CE0A5, 0xFF10B981), AppUi.tone(0xFF2BC48D, 0xFF059669)});
            primaryFill.setCornerRadius(ui.dp(100));
            primaryFill.setStroke(strokePx, 0x30FFFFFF);
            states.addState(new int[] {}, primaryFill);
        } else {
            states.addState(new int[] {}, ui.outlined(
                AppUi.tone(0x16FFFFFF, 0xEBFFFFFF), 100,
                AppUi.tone(0x28FFFFFF, 0x1C0F172A), strokePx));
        }
        toggle.setBackground(new RippleDrawable(
            ColorStateList.valueOf(primary ? 0x24000000 : AppUi.RIPPLE_NEUTRAL), states, null));
        toggle.setTextColor(new ColorStateList(
            new int[][] {{-android.R.attr.state_enabled}, {}},
            new int[] {AppUi.SUBTLE, primary ? AppUi.ACCENT_ON : AppUi.TEXT}));

        if (primary && enabled) {
            toggle.setElevation(ui.dp(4));
            if (Build.VERSION.SDK_INT >= 28) {
                toggle.setOutlineAmbientShadowColor(AppUi.tone(0x3334D399, 0x22059669));
                toggle.setOutlineSpotShadowColor(AppUi.tone(0x5534D399, 0x3D059669));
            }
        } else {
            toggle.setElevation(0f);
        }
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

    @Override protected void onDetachedFromWindow() {
        if (toneAnimator != null) {
            toneAnimator.cancel();
            toneAnimator = null;
        }
        super.onDetachedFromWindow();
    }

    private static final class StatusBeacon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private int color = AppUi.MUTED;
        private boolean pulsing;
        private boolean running;
        private float phase;
        private ValueAnimator animator;

        StatusBeacon(Context context, AppUi ui) {
            super(context);
            density = ui.dpf(1f);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setStatus(int color, boolean pulsing, boolean running) {
            this.color = color;
            this.pulsing = pulsing;
            this.running = running;
            updateAnimation();
            invalidate();
        }

        private void updateAnimation() {
            if (isAttachedToWindow() && getWindowVisibility() == VISIBLE && isShown() && pulsing) {
                if (animator == null) {
                    animator = ValueAnimator.ofFloat(0f, 1f);
                    animator.setDuration(1900);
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
            int rgb = color & 0x00FFFFFF;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(rgb | (0x24 << 24));
            canvas.drawCircle(cx, cy, 9.5f * density, paint);

            if (pulsing) {
                int alpha = Math.round(115f * (1f - phase));
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.5f * density);
                paint.setColor(rgb | (alpha << 24));
                float radius = (4.2f + 5.8f * phase) * density;
                canvas.drawCircle(cx, cy, radius, paint);
            }

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            canvas.drawCircle(cx, cy, 4.2f * density, paint);

            if (running) {
                paint.setColor(0x55FFFFFF);
                canvas.drawCircle(cx - 0.9f * density, cy - 0.9f * density, 1.4f * density, paint);
            }
        }
    }
}
