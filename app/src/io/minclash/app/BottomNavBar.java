package io.minclash.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.IntConsumer;

/** Floating-crisp 4-tab bottom navigation bar with active pill indicator. */
final class BottomNavBar extends LinearLayout {
    private static final class Tab {
        final LinearLayout container;
        final FrameLayout pill;
        final ImageView icon;
        final TextView label;
        final Drawable drawable;
        float progress;
        ValueAnimator animator;

        Tab(LinearLayout container, FrameLayout pill, ImageView icon, TextView label, Drawable drawable) {
            this.container = container;
            this.pill = pill;
            this.icon = icon;
            this.label = label;
            this.drawable = drawable;
        }
    }

    private final Tab[] tabs;
    private int current = -1;

    BottomNavBar(Context context, String[] titles, int[] icons, IntConsumer onSelect) {
        super(context);
        AppUi ui = new AppUi(context);
        setOrientation(VERTICAL);
        setBackgroundColor(AppUi.SURFACE_ELEVATED);

        View topHairline = new View(context);
        topHairline.setBackgroundColor(AppUi.DIVIDER);
        addView(topHairline, new LayoutParams(-1, Math.max(1, ui.dp(1))));

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(HORIZONTAL);
        row.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6));
        addView(row, new LayoutParams(-1, -2));

        tabs = new Tab[titles.length];
        for (int i = 0; i < titles.length; i++) {
            int index = i;
            LinearLayout item = ui.column();
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(ui.dp(56));
            item.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(4));
            item.setFocusable(true);
            item.setClickable(true);
            item.setContentDescription(titles[i]);
            item.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE), null, ui.surface(0xFFFFFFFF, 16)));
            item.setAccessibilityDelegate(new AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                }
            });

            FrameLayout pill = new FrameLayout(context);
            pill.setBackground(ui.surface(AppUi.ACCENT_SOFT, 15));
            pill.setAlpha(0f);
            pill.setScaleX(0.84f);
            pill.setScaleY(0.84f);

            FrameLayout iconSlot = new FrameLayout(context);
            iconSlot.addView(pill, new FrameLayout.LayoutParams(ui.dp(56), ui.dp(30), Gravity.CENTER));

            Drawable raw = context.getDrawable(icons[i]);
            Drawable tinted = raw != null ? raw.mutate() : null;
            ImageView icon = new ImageView(context);
            if (tinted != null) {
                tinted.setTint(AppUi.MUTED);
                icon.setImageDrawable(tinted);
            }
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            iconSlot.addView(icon, new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
            item.addView(iconSlot, new LayoutParams(ui.dp(56), ui.dp(30)));

            TextView label = ui.line(11, AppUi.MUTED, false);
            label.setText(titles[i]);
            label.setGravity(Gravity.CENTER);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            ui.add(item, label, 4);

            item.setOnClickListener(view -> onSelect.accept(index));
            tabs[i] = new Tab(item, pill, icon, label, tinted);
            row.addView(item, new LayoutParams(0, -2, 1));
        }

        row.setOnApplyWindowInsetsListener((view, insets) -> {
            int left = 0;
            int right = 0;
            int bottom = 0;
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
            view.setPadding(ui.dp(8) + left, ui.dp(6), ui.dp(8) + right, ui.dp(6) + bottom);
            return insets;
        });
    }

    void select(int index) {
        if (index < 0 || index >= tabs.length) return;
        boolean animate = current >= 0 && current != index;
        current = index;
        for (int i = 0; i < tabs.length; i++) {
            Tab tab = tabs[i];
            boolean selected = i == index;
            tab.container.setSelected(selected);
            tab.label.setTextColor(selected ? AppUi.MINT : AppUi.MUTED);
            if (tab.drawable != null) tab.drawable.setTint(selected ? AppUi.MINT : AppUi.MUTED);
            float target = selected ? 1f : 0f;
            if (tab.animator != null) tab.animator.cancel();
            if (!animate) {
                applyProgress(tab, target);
            } else {
                float start = tab.progress;
                ValueAnimator animator = ValueAnimator.ofFloat(start, target);
                animator.setDuration(180);
                animator.setInterpolator(new DecelerateInterpolator());
                animator.addUpdateListener(a -> applyProgress(tab, (float) a.getAnimatedValue()));
                tab.animator = animator;
                animator.start();
            }
        }
    }

    private static void applyProgress(Tab tab, float value) {
        tab.progress = value;
        tab.pill.setAlpha(value);
        float scale = 0.84f + 0.16f * value;
        tab.pill.setScaleX(scale);
        tab.pill.setScaleY(scale);
    }

    @Override protected void onDetachedFromWindow() {
        for (Tab tab : tabs) {
            if (tab.animator != null) {
                tab.animator.cancel();
                tab.animator = null;
            }
        }
        super.onDetachedFromWindow();
    }
}
