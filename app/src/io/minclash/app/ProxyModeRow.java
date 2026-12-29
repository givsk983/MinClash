package io.minclash.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.Consumer;

/** The selected segment follows the core's actual mode. A drag previews one choice until release. */
final class ProxyModeRow extends LinearLayout {
    private static final Typeface OPTION_NORMAL = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface OPTION_BOLD = Typeface.create("sans-serif-medium", Typeface.BOLD);

    private final Segments segments;

    ProxyModeRow(Context context, Consumer<Controller.Mode> changeMode) {
        super(context);
        AppUi ui = new AppUi(context);
        var configuration = getResources().getConfiguration();
        boolean stacked = configuration.screenWidthDp < 360 || configuration.fontScale >= 1.3f;
        setOrientation(stacked ? VERTICAL : HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        int rowPadding = stacked ? ui.dp(10) : ui.dp(6);
        setPaddingRelative(ui.dp(16), rowPadding, ui.dp(16), rowPadding);

        LinearLayout titleRow = ui.row();
        titleRow.addView(ui.iconBadge(R.drawable.ic_tune, AppUi.INFO, AppUi.INFO_SOFT, 32, 16));
        TextView title = ui.label("代理模式", 14, AppUi.TEXT, true);
        LayoutParams titleParams = new LayoutParams(-2, -2);
        titleParams.setMarginStart(ui.dp(10));
        titleRow.addView(title, titleParams);

        if (stacked) ui.add(this, titleRow, 0);
        else addView(titleRow, new LayoutParams(0, -2, 1));

        segments = new Segments(context, ui, stacked, changeMode);
        if (stacked) ui.add(this, segments, 8);
        else {
            LayoutParams params = new LayoutParams(-2, -2);
            params.setMarginStart(ui.dp(8));
            addView(segments, params);
        }
    }

    void render(Controller.Mode mode, boolean enabled) {
        segments.render(mode, enabled);
    }

    private static int modeColor(Controller.Mode mode) {
        return switch (mode) {
            case DIRECT -> AppUi.INFO;
            case RULE -> AppUi.MINT;
            case GLOBAL -> AppUi.AMBER;
        };
    }

    private static final class Segments extends LinearLayout {
        private final Controller.Mode[] order = {Controller.Mode.DIRECT, Controller.Mode.RULE, Controller.Mode.GLOBAL};
        private final Consumer<Controller.Mode> changeMode;
        private final Paint highlight = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint highlightStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF thumbRect = new RectF();
        private final int radius;
        private final float halfStroke;
        private final int touchSlop;
        private final int inset;
        private final int verticalInset;
        private Controller.Mode current;
        private int preview = -1;
        private int pointer = -1;
        private float downX;
        private float downY;
        private boolean dragging;
        private boolean rendered;
        private float animatedIndex = -1f;
        private ValueAnimator slideAnimator;

        Segments(Context context, AppUi ui, boolean stacked, Consumer<Controller.Mode> changeMode) {
            super(context);
            this.changeMode = changeMode;
            inset = ui.dp(3);
            verticalInset = ui.dp(stacked ? 2 : 5);
            radius = ui.dp(11);
            int strokePx = ui.hairlinePx();
            halfStroke = strokePx / 2f;
            highlightStroke.setStyle(Paint.Style.STROKE);
            highlightStroke.setStrokeWidth(strokePx);
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            GradientDrawable track = ui.outlined(AppUi.SURFACE_ALT, 14, ui.tileStrokeColor(), strokePx);
            setBackground(new InsetDrawable(track, 0, verticalInset, 0, verticalInset));
            setPadding(inset, 0, inset, 0);

            for (Controller.Mode mode : order) {
                Button option = new Button(context);
                option.setText(mode.label);
                option.setContentDescription(mode.label + "模式");
                option.setTextSize(13);
                option.setTypeface(OPTION_NORMAL);
                option.setAllCaps(false);
                option.setMinWidth(0);
                option.setMinimumWidth(0);
                option.setMinHeight(ui.dp(44));
                option.setMinimumHeight(0);
                option.setStateListAnimator(null);
                option.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE_NEUTRAL), null,
                    new InsetDrawable(ui.surface(Color.WHITE, 11), 0, verticalInset + inset, 0, verticalInset + inset)));
                option.setPadding(0, 0, 0, 0);
                option.setOnClickListener(view -> {
                    if (isEnabled() && mode != current) AppHaptics.tick(view);
                    select(mode);
                });
                addView(option, stacked ? new LayoutParams(0, -2, 1) : new LayoutParams(ui.dp(56), -2));
            }
        }

        void render(Controller.Mode mode, boolean enabled) {
            if (rendered && current == mode && isEnabled() == enabled) return;
            boolean hadMode = rendered && current != null;
            rendered = true;
            if (mode != current || !enabled) resetDrag();
            current = mode;
            setEnabled(enabled);
            for (int i = 0; i < order.length; i++) {
                View option = getChildAt(i);
                option.setEnabled(enabled);
                option.setSelected(order[i] == current);
            }
            int target = highlightedIndex();
            animatePillTo(target, hadMode && target >= 0);
            updateHighlight();
        }

        private void select(Controller.Mode mode) {
            if (isEnabled() && mode != current) changeMode.accept(mode);
        }

        private int highlightedIndex() {
            if (preview >= 0) return preview;
            for (int i = 0; i < order.length; i++) if (order[i] == current) return i;
            return -1;
        }

        private void animatePillTo(int target, boolean animate) {
            if (slideAnimator != null) slideAnimator.cancel();
            if (target < 0) {
                animatedIndex = -1f;
                invalidate();
                return;
            }
            if (!animate || animatedIndex < 0f) {
                animatedIndex = target;
                invalidate();
                return;
            }
            slideAnimator = ValueAnimator.ofFloat(animatedIndex, target);
            slideAnimator.setDuration(180);
            slideAnimator.setInterpolator(new DecelerateInterpolator());
            slideAnimator.addUpdateListener(a -> {
                animatedIndex = (float) a.getAnimatedValue();
                invalidate();
            });
            slideAnimator.start();
        }

        private void updateHighlight() {
            int active = highlightedIndex();
            int accent = active >= 0 ? modeColor(order[active]) : AppUi.MINT;
            for (int i = 0; i < order.length; i++) {
                Button option = (Button) getChildAt(i);
                boolean isSelected = i == active;
                int color = isSelected && isEnabled() ? accent
                    : isSelected ? AppUi.TEXT : AppUi.MUTED;
                option.setTextColor(color);
                option.setTypeface(isSelected ? OPTION_BOLD : OPTION_NORMAL);
            }
            highlight.setColor(AppUi.tone(0xFF252D38, 0xFFFFFFFF));
            highlightStroke.setColor(AppUi.isLightMode()
                ? 0x180F172A
                : (isEnabled() ? ((accent & 0x00FFFFFF) | 0x44000000) : AppUi.BORDER));
            invalidate();
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            float pos = preview >= 0 ? preview : animatedIndex;
            if (pos >= 0f && getChildCount() == order.length) {
                int lo = Math.max(0, Math.min(order.length - 1, (int) Math.floor(pos)));
                int hi = Math.max(0, Math.min(order.length - 1, (int) Math.ceil(pos)));
                float frac = pos - lo;
                View leftView = getChildAt(lo);
                View rightView = getChildAt(hi);
                float left = leftView.getLeft() + (rightView.getLeft() - leftView.getLeft()) * frac;
                float right = leftView.getRight() + (rightView.getRight() - leftView.getRight()) * frac;
                int top = verticalInset + inset;
                thumbRect.set(left, top, right, getHeight() - top);
                canvas.drawRoundRect(thumbRect, radius, radius, highlight);
                thumbRect.inset(halfStroke, halfStroke);
                canvas.drawRoundRect(thumbRect, radius - halfStroke, radius - halfStroke, highlightStroke);
            }
            super.dispatchDraw(canvas);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (!isEnabled()) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    resetDrag();
                    pointer = event.getPointerId(0);
                    downX = event.getX();
                    downY = event.getY();
                }
                case MotionEvent.ACTION_MOVE -> {
                    int index = event.findPointerIndex(pointer);
                    if (index < 0) return false;
                    float x = event.getX(index);
                    float horizontal = Math.abs(x - downX);
                    float vertical = Math.abs(event.getY(index) - downY);
                    if (vertical > touchSlop && vertical >= horizontal) resetDrag();
                    else if (horizontal > touchSlop && horizontal > vertical * 1.25f) {
                        dragging = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                        preview(x);
                        return true;
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> resetDrag();
                default -> { }
            }
            return false;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!dragging) return super.onTouchEvent(event);
            int index = event.findPointerIndex(pointer);
            if (index < 0) {
                resetDrag();
                return true;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE -> preview(event.getX(index));
                case MotionEvent.ACTION_UP -> {
                    Controller.Mode next = order[indexAt(event.getX(index))];
                    preview = -1;
                    pointer = -1;
                    if (dragging) getParent().requestDisallowInterceptTouchEvent(false);
                    dragging = false;
                    if (next != current) AppHaptics.confirm(this);
                    select(next);
                    updateHighlight();
                    animatePillTo(highlightedIndex(), true);
                }
                case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> resetDrag();
                default -> { }
            }
            return true;
        }

        private int indexAt(float x) {
            int closest = 0;
            float distance = Float.MAX_VALUE;
            for (int i = 0; i < order.length; i++) {
                View option = getChildAt(i);
                float center = (option.getLeft() + option.getRight()) / 2f;
                float offset = Math.abs(x - center);
                if (offset < distance) {
                    closest = i;
                    distance = offset;
                }
            }
            return closest;
        }

        private void preview(float x) {
            int next = indexAt(x);
            if (next == preview) return;
            if (preview >= 0) AppHaptics.tick(this);
            if (slideAnimator != null) slideAnimator.cancel();
            preview = next;
            animatedIndex = next;
            updateHighlight();
        }

        private void resetDrag() {
            pointer = -1;
            if (dragging) getParent().requestDisallowInterceptTouchEvent(false);
            dragging = false;
            if (preview < 0) return;
            preview = -1;
            animatePillTo(highlightedIndex(), true);
            updateHighlight();
        }

        @Override protected void onDetachedFromWindow() {
            if (slideAnimator != null) {
                slideAnimator.cancel();
                slideAnimator = null;
            }
            super.onDetachedFromWindow();
        }
    }
}
