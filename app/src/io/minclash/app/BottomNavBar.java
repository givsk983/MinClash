package io.minclash.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.IntConsumer;

/** Floating capsule 4-tab bottom navigation dock with shared sliding pill and duotone icons. */
final class BottomNavBar extends FrameLayout {
    private static final PathInterpolator INDICATOR_EASE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private static final Typeface LABEL_NORMAL = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface LABEL_BOLD = Typeface.create("sans-serif-medium", Typeface.BOLD);

    private static final class Tab {
        final LinearLayout container;
        final ImageView icon;
        final View badgeDot;
        final TextView label;
        final Drawable unselectedDrawable;
        final Drawable selectedDrawable;
        float progress;
        boolean popping;
        boolean showingSelectedIcon;
        ValueAnimator animator;
        boolean badgeVisible;
        int badgeColor;
        int badgeStrokeColor;

        Tab(LinearLayout container, ImageView icon, View badgeDot, TextView label,
            Drawable unselectedDrawable, Drawable selectedDrawable) {
            this.container = container;
            this.icon = icon;
            this.badgeDot = badgeDot;
            this.label = label;
            this.unselectedDrawable = unselectedDrawable;
            this.selectedDrawable = selectedDrawable;
        }
    }

    private final class DockRow extends LinearLayout {
        private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF pillRect = new RectF();
        private final float pillRadius;
        private final float stretchPx;
        private final float halfStroke;

        DockRow(Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            setClickable(true);
            setPadding(ui.dp(6), ui.dp(5), ui.dp(6), ui.dp(5));
            pillRadius = ui.dp(25);
            stretchPx = ui.dp(3);
            int strokePx = ui.hairlinePx();
            halfStroke = strokePx / 2f;
            pillPaint.setColor(pillFillColor);
            pillStrokePaint.setStyle(Paint.Style.STROKE);
            pillStrokePaint.setStrokeWidth(strokePx);
            pillStrokePaint.setColor(AppUi.tone(0x2C34D399, 0x24059669));
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            if (pillPosition >= 0f && getChildCount() > 0) {
                int count = getChildCount();
                int lo = Math.max(0, Math.min(count - 1, (int) Math.floor(pillPosition)));
                int hi = Math.max(0, Math.min(count - 1, (int) Math.ceil(pillPosition)));
                float frac = pillPosition - lo;
                View leftView = getChildAt(lo);
                View rightView = getChildAt(hi);
                float left = leftView.getLeft() + (rightView.getLeft() - leftView.getLeft()) * frac;
                float right = leftView.getRight() + (rightView.getRight() - leftView.getRight()) * frac;
                float stretch = (float) Math.sin(Math.PI * frac) * stretchPx;
                float minLeft = getPaddingLeft();
                float maxRight = getWidth() - getPaddingRight();
                left = Math.max(minLeft, left - stretch);
                right = Math.min(maxRight, right + stretch);
                float top = getPaddingTop();
                float bottom = getHeight() - getPaddingBottom();
                pillRect.set(left, top, right, bottom);
                canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillPaint);
                pillRect.inset(halfStroke, halfStroke);
                canvas.drawRoundRect(pillRect, pillRadius - halfStroke, pillRadius - halfStroke, pillStrokePaint);
            }
            super.dispatchDraw(canvas);
        }
    }

    private final AppUi ui;
    private final DockRow dock;
    private final Tab[] tabs;
    private final Paint scrimPaint = new Paint();
    private final int capsuleFillColor;
    private final int pillFillColor;
    private final int badgeDiameter;
    private final int badgeStrokePx;
    private float pillPosition = -1f;
    private ValueAnimator pillAnimator;
    private int current = -1;

    BottomNavBar(Context context, String[] titles, int[] icons, int[] selectedIcons, IntConsumer onSelect) {
        super(context);
        ui = new AppUi(context);
        setClipChildren(false);
        setClipToPadding(false);
        setWillNotDraw(false);
        setClickable(false);

        capsuleFillColor = AppUi.tone(0xEB171C23, 0xF2FFFFFF);
        pillFillColor = AppUi.tone(0xFF17352B, AppUi.ACCENT_SOFT);
        badgeDiameter = Math.max(1, Math.round(ui.dpf(7.5f)));
        badgeStrokePx = Math.max(2, Math.round(ui.dpf(1.5f)));

        dock = new DockRow(context);
        GradientDrawable capsuleBg = ui.outlined(capsuleFillColor, 30,
            AppUi.tone(0x24FFFFFF, 0x160F172A), ui.hairlinePx());
        dock.setBackground(capsuleBg);
        dock.setElevation(ui.dp(10));
        if (Build.VERSION.SDK_INT >= 28) {
            int shadow = AppUi.tone(0x55000000, 0x200F172A);
            dock.setOutlineAmbientShadowColor(shadow);
            dock.setOutlineSpotShadowColor(shadow);
        }

        LayoutParams dockParams = new LayoutParams(-1, -2, Gravity.BOTTOM);
        dockParams.setMargins(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(10));
        addView(dock, dockParams);

        tabs = new Tab[titles.length];
        for (int i = 0; i < titles.length; i++) {
            int index = i;
            LinearLayout item = ui.column();
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(ui.dp(50));
            item.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(4));
            item.setFocusable(true);
            item.setClickable(true);
            item.setContentDescription(titles[i]);
            item.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE), null,
                ui.surface(Color.WHITE, 25)));
            item.setAccessibilityDelegate(new AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                }
            });

            FrameLayout iconSlot = new FrameLayout(context);
            iconSlot.setClipChildren(false);

            Drawable unselectedRaw = context.getDrawable(icons[i]);
            Drawable unselected = unselectedRaw != null ? unselectedRaw.mutate() : null;
            if (unselected != null) unselected.setTint(AppUi.MUTED);

            int selectedRes = selectedIcons != null && i < selectedIcons.length ? selectedIcons[i] : icons[i];
            Drawable selectedRaw = context.getDrawable(selectedRes);
            Drawable selected = selectedRaw != null ? selectedRaw.mutate() : null;
            if (selected != null) selected.setTint(AppUi.MINT);

            ImageView icon = new ImageView(context);
            if (unselected != null) icon.setImageDrawable(unselected);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            iconSlot.addView(icon, new FrameLayout.LayoutParams(ui.dp(21), ui.dp(21), Gravity.CENTER));

            View badgeDot = new View(context);
            badgeDot.setVisibility(View.GONE);
            badgeDot.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams dotParams = new FrameLayout.LayoutParams(badgeDiameter, badgeDiameter,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            dotParams.topMargin = ui.dp(1);
            badgeDot.setTranslationX(ui.dp(9));
            iconSlot.addView(badgeDot, dotParams);
            item.addView(iconSlot, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(24)));

            TextView label = ui.line(11, AppUi.MUTED, false);
            label.setText(titles[i]);
            label.setGravity(Gravity.CENTER);
            label.setTypeface(LABEL_NORMAL);
            ui.add(item, label, 2);

            item.setOnClickListener(view -> {
                if (index != current) AppHaptics.tick(view);
                onSelect.accept(index);
            });
            tabs[i] = new Tab(item, icon, badgeDot, label, unselected, selected);
            dock.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        }

        setOnApplyWindowInsetsListener((view, insets) -> {
            int left;
            int right;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = safe.left;
                right = safe.right;
                bottom = safe.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
            }
            LayoutParams params = (LayoutParams) dock.getLayoutParams();
            int nextLeft = ui.dp(18) + left;
            int nextTop = ui.dp(16);
            int nextRight = ui.dp(18) + right;
            int nextBottom = ui.dp(10) + bottom;
            if (params.leftMargin != nextLeft || params.topMargin != nextTop
                || params.rightMargin != nextRight || params.bottomMargin != nextBottom) {
                params.setMargins(nextLeft, nextTop, nextRight, nextBottom);
                dock.setLayoutParams(params);
            }
            return insets;
        });
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (h > 0) {
            int rgb = AppUi.BG & 0x00FFFFFF;
            scrimPaint.setShader(new LinearGradient(0f, 0f, 0f, h,
                new int[] {rgb, rgb | 0xCC000000, rgb | 0xF2000000},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (scrimPaint.getShader() != null) {
            canvas.drawRect(0f, 0f, getWidth(), getHeight(), scrimPaint);
        }
        super.onDraw(canvas);
    }

    void select(int index) {
        if (index < 0 || index >= tabs.length) return;
        boolean animate = current >= 0 && current != index;
        current = index;

        if (pillAnimator != null) pillAnimator.cancel();
        if (!animate || pillPosition < 0f) {
            pillPosition = index;
            dock.invalidate();
        } else {
            pillAnimator = ValueAnimator.ofFloat(pillPosition, index);
            pillAnimator.setDuration(220);
            pillAnimator.setInterpolator(INDICATOR_EASE);
            pillAnimator.addUpdateListener(a -> {
                pillPosition = (float) a.getAnimatedValue();
                dock.invalidate();
            });
            pillAnimator.start();
        }

        for (int i = 0; i < tabs.length; i++) {
            Tab tab = tabs[i];
            boolean selected = i == index;
            tab.container.setSelected(selected);
            tab.label.setTypeface(selected ? LABEL_BOLD : LABEL_NORMAL);
            updateBadgeDrawable(tab, selected);

            float target = selected ? 1f : 0f;
            if (tab.animator != null) tab.animator.cancel();
            if (!animate) {
                tab.popping = false;
                applyProgress(tab, target, selected);
            } else {
                tab.popping = selected;
                float start = tab.progress;
                ValueAnimator animator = ValueAnimator.ofFloat(start, target);
                animator.setDuration(220);
                animator.setInterpolator(INDICATOR_EASE);
                animator.addUpdateListener(a -> {
                    float value = (float) a.getAnimatedValue();
                    applyProgress(tab, value, value >= 0.5f);
                });
                tab.animator = animator;
                animator.start();
            }
        }
    }

    void setBadge(int index, boolean visible, int color) {
        if (index < 0 || index >= tabs.length) return;
        Tab tab = tabs[index];
        int strokeColor = index == current ? pillFillColor : capsuleFillColor;
        if (tab.badgeVisible == visible && (!visible || (tab.badgeColor == color && tab.badgeStrokeColor == strokeColor))) {
            return;
        }
        tab.badgeVisible = visible;
        tab.badgeColor = color;
        if (visible) {
            tab.badgeStrokeColor = strokeColor;
            tab.badgeDot.setBackground(ui.outlined(color, 100, strokeColor, badgeStrokePx));
            tab.badgeDot.setVisibility(View.VISIBLE);
        } else {
            tab.badgeDot.setVisibility(View.GONE);
        }
    }

    private void updateBadgeDrawable(Tab tab, boolean selected) {
        if (!tab.badgeVisible) return;
        int strokeColor = selected ? pillFillColor : capsuleFillColor;
        if (tab.badgeStrokeColor == strokeColor) return;
        tab.badgeStrokeColor = strokeColor;
        tab.badgeDot.setBackground(ui.outlined(tab.badgeColor, 100, strokeColor, badgeStrokePx));
    }

    private static void applyProgress(Tab tab, float value, boolean useSelectedIcon) {
        tab.progress = value;
        int color = AppUi.lerpColor(AppUi.MUTED, AppUi.MINT, value);
        tab.label.setTextColor(color);
        if (tab.showingSelectedIcon != useSelectedIcon || tab.icon.getDrawable() == null) {
            tab.showingSelectedIcon = useSelectedIcon;
            Drawable next = useSelectedIcon ? tab.selectedDrawable : tab.unselectedDrawable;
            if (next != null) tab.icon.setImageDrawable(next);
        }
        Drawable activeDrawable = tab.icon.getDrawable();
        if (activeDrawable != null) activeDrawable.setTint(color);
        float scale = tab.popping ? 1f + 0.08f * (float) Math.sin(Math.PI * value) : 1f;
        tab.icon.setScaleX(scale);
        tab.icon.setScaleY(scale);
    }

    @Override protected void onDetachedFromWindow() {
        if (pillAnimator != null) {
            pillAnimator.cancel();
            pillAnimator = null;
        }
        for (Tab tab : tabs) {
            if (tab.animator != null) {
                tab.animator.cancel();
                tab.animator = null;
            }
        }
        super.onDetachedFromWindow();
    }
}
