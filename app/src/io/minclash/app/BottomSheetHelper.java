package io.minclash.app;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Insets;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Styles AlertDialogs into bottom-anchored sheets or crisp centered confirmation dialogs. */
final class BottomSheetHelper {
    private static final String GRABBER_TAG = "minclash_sheet_grabber";

    private BottomSheetHelper() {}

    static void enableSearchKeyboard(AlertDialog dialog) {
        if (dialog == null || dialog.getWindow() == null) return;
        // AlertDialog's text-editor detection does not inspect its custom title.
        dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
    }

    // Confined to the UI thread. Dialog.cancel() itself ignores setCancelable(false).
    private static final java.util.Set<AlertDialog> saving =
        java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    static void setCancelable(AlertDialog dialog, boolean enabled) {
        if (enabled) saving.remove(dialog);
        else saving.add(dialog);
        dialog.setCancelable(enabled);
    }

    static void asBottomSheet(AlertDialog dialog) {
        asBottomSheet(dialog, false, true);
    }

    static void asBottomSheet(AlertDialog dialog, boolean searchKeyboard) {
        asBottomSheet(dialog, searchKeyboard, true);
    }

    static void asBottomSheet(AlertDialog dialog, boolean searchKeyboard, boolean swipeToDismiss) {
        if (dialog == null) return;
        styleButtons(dialog);
        Window window = dialog.getWindow();
        if (window == null) return;
        Context context = dialog.getContext();
        AppUi.configure(context);
        window.setGravity(Gravity.BOTTOM);
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        window.setBackgroundDrawableResource(AppUi.isLightMode()
            ? R.drawable.sheet_background_light
            : R.drawable.sheet_background);
        window.setWindowAnimations(R.style.AppSheetAnimation);
        WindowManager.LayoutParams lp = window.getAttributes();
        lp.dimAmount = 0.45f;
        lp.flags |= WindowManager.LayoutParams.FLAG_DIM_BEHIND;
        window.setAttributes(lp);
        if (searchKeyboard) {
            enableSearchKeyboard(dialog);
        } else {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        View decor = window.getDecorView();
        AppUi ui = new AppUi(context);
        int baseBottom = ui.dp(8);
        decor.setPadding(0, 0, 0, baseBottom);
        decor.setOnApplyWindowInsetsListener((view, insets) -> {
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets nav = insets.getInsets(WindowInsets.Type.navigationBars() | WindowInsets.Type.ime());
                bottom = nav.bottom;
            } else {
                bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(0, 0, 0, baseBottom + bottom);
            return insets;
        });
        decor.requestApplyInsets();

        if (swipeToDismiss) {
            attachSwipeDismiss(dialog, decor, context);
        }
    }

    static void styleAlert(AlertDialog dialog) {
        if (dialog == null) return;
        styleButtons(dialog);
        Window window = dialog.getWindow();
        if (window != null) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.45f;
            lp.flags |= WindowManager.LayoutParams.FLAG_DIM_BEHIND;
            window.setAttributes(lp);
        }
    }

    static void styleButtons(AlertDialog dialog) {
        Context owner = dialog.getContext();
        while (owner instanceof android.content.ContextWrapper wrapper) {
            if (owner instanceof ThemedActivity activity) {
                activity.trackDialog(dialog);
                break;
            }
            owner = wrapper.getBaseContext();
        }
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive != null) {
            positive.setAllCaps(false);
            positive.setTextColor(AppUi.MINT);
        }
        Button negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (negative != null) {
            negative.setAllCaps(false);
            negative.setTextColor(AppUi.MUTED);
        }
        Button neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (neutral != null) {
            neutral.setAllCaps(false);
            neutral.setTextColor(AppUi.MUTED);
        }
    }

    static View grabber(Context context) {
        AppUi ui = new AppUi(context);
        LinearLayout wrapper = ui.column();
        wrapper.setTag(GRABBER_TAG);
        wrapper.setGravity(Gravity.CENTER_HORIZONTAL);
        wrapper.setPadding(0, ui.dp(12), 0, ui.dp(8));
        View pill = new View(context);
        pill.setBackground(ui.surface(AppUi.BORDER, 100));
        wrapper.addView(pill, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(4)));
        return wrapper;
    }

    static LinearLayout sheetHeader(Context context, String titleText, String subtitleText) {
        AppUi ui = new AppUi(context);
        SheetHeaderLayout header = new SheetHeaderLayout(context);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(10));
        header.addView(grabber(context), new LinearLayout.LayoutParams(-1, -2));
        TextView title = ui.title(titleText, 20);
        title.setAccessibilityHeading(true);
        ui.add(header, title, 4);
        if (subtitleText != null && !subtitleText.isEmpty()) {
            ui.add(header, ui.label(subtitleText, 12, AppUi.MUTED, false), 5);
        }
        return header;
    }

    private static void attachSwipeDismiss(AlertDialog dialog, View decor, Context context) {
        SheetHeaderLayout header = findViewByType(decor, SheetHeaderLayout.class);
        if (header != null) {
            header.attach(new SwipeDismissController(dialog, decor, context));
            return;
        }
        View grabber = decor.findViewWithTag(GRABBER_TAG);
        if (grabber != null) {
            SwipeDismissController controller = new SwipeDismissController(dialog, decor, context);
            grabber.setOnTouchListener((v, event) -> controller.handleTouch(event));
        }
    }

    private static <T extends View> T findViewByType(View root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T found = findViewByType(group.getChildAt(i), type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean isInsideEditText(ViewGroup root, float x, float y) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            if (x >= child.getLeft() && x <= child.getRight() && y >= child.getTop() && y <= child.getBottom()) {
                if (child instanceof EditText) return true;
                if (child instanceof ViewGroup nested
                        && isInsideEditText(nested, x - child.getLeft(), y - child.getTop())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class SheetHeaderLayout extends LinearLayout {
        private SwipeDismissController controller;

        SheetHeaderLayout(Context context) {
            super(context);
        }

        void attach(SwipeDismissController controller) {
            this.controller = controller;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (controller == null) return false;
            return controller.shouldIntercept(this, ev);
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (controller == null) return super.onTouchEvent(ev);
            return controller.handleTouch(ev);
        }
    }

    private static final class SwipeDismissController {
        private final AlertDialog dialog;
        private final View decor;
        private final int touchSlop;
        private final float dismissDistanceFallback;
        private final float flingVelocity;
        private final int minExitDistance;
        private VelocityTracker velocity;
        private float startX;
        private float startY;
        private boolean dragging;
        private boolean blockedByEditor;
        private boolean dismissing;

        SwipeDismissController(AlertDialog dialog, View decor, Context context) {
            this.dialog = dialog;
            this.decor = decor;
            AppUi ui = new AppUi(context);
            ViewConfiguration config = ViewConfiguration.get(context);
            touchSlop = config.getScaledTouchSlop();
            dismissDistanceFallback = ui.dp(96);
            flingVelocity = Math.max(ui.dp(700), config.getScaledMinimumFlingVelocity() * 4f);
            minExitDistance = ui.dp(240);
        }

        boolean shouldIntercept(ViewGroup header, MotionEvent ev) {
            if (dismissing) return false;
            if (saving.contains(dialog)) {
                recycleVelocity();
                if (dragging) { dragging = false; snapBack(); }
                return false;
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    decor.animate().cancel();
                    startX = ev.getRawX();
                    startY = ev.getRawY();
                    dragging = false;
                    blockedByEditor = isInsideEditText(header, ev.getX(), ev.getY());
                    resetVelocity();
                    trackRaw(ev);
                    return false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (blockedByEditor) return false;
                    trackRaw(ev);
                    float dx = ev.getRawX() - startX;
                    float dy = ev.getRawY() - startY;
                    if (dy > touchSlop && dy > Math.abs(dx) * 1.2f) {
                        dragging = true;
                        if (header.getParent() != null) header.getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false;
                    blockedByEditor = false;
                    recycleVelocity();
                    return false;
                }
                default -> {
                    return false;
                }
            }
        }

        boolean handleTouch(MotionEvent ev) {
            if (dismissing) return false;
            if (saving.contains(dialog)) {
                recycleVelocity();
                if (dragging) { dragging = false; snapBack(); }
                return false;
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    decor.animate().cancel();
                    startX = ev.getRawX();
                    startY = ev.getRawY();
                    dragging = false;
                    resetVelocity();
                    trackRaw(ev);
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    trackRaw(ev);
                    float dy = ev.getRawY() - startY;
                    if (!dragging && dy > touchSlop && dy > Math.abs(ev.getRawX() - startX) * 1.2f) {
                        dragging = true;
                    }
                    if (dragging) {
                        decor.setTranslationY(Math.max(0f, dy));
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP -> {
                    trackRaw(ev);
                    float dy = Math.max(0f, ev.getRawY() - startY);
                    float vy = 0f;
                    if (velocity != null) {
                        velocity.computeCurrentVelocity(1000);
                        vy = velocity.getYVelocity();
                    }
                    recycleVelocity();
                    boolean wasDragging = dragging;
                    dragging = false;
                    if (!wasDragging) return true;
                    int height = decor.getHeight();
                    float threshold = height > 0
                        ? Math.min(dismissDistanceFallback, Math.max(touchSlop * 6f, height * 0.25f))
                        : dismissDistanceFallback;
                    if (dy >= threshold || (dy > touchSlop && vy >= flingVelocity)) {
                        dismissing = true;
                        decor.animate()
                            .translationY(Math.max(height, minExitDistance))
                            .setDuration(180)
                            .setInterpolator(new AccelerateInterpolator())
                            .withEndAction(() -> {
                                dismissing = false;
                                if (dialog.isShowing() && decor.isAttachedToWindow()
                                    && !saving.contains(dialog)) dialog.cancel();
                                decor.setTranslationY(0f);
                            })
                            .start();
                    } else {
                        snapBack();
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL -> {
                    recycleVelocity();
                    if (dragging) {
                        dragging = false;
                        snapBack();
                    }
                    return true;
                }
                default -> {
                    return true;
                }
            }
        }

        private void snapBack() {
            decor.animate()
                .translationY(0f)
                .setDuration(200)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        }

        private void resetVelocity() {
            recycleVelocity();
            velocity = VelocityTracker.obtain();
        }

        private void trackRaw(MotionEvent ev) {
            if (velocity == null) return;
            MotionEvent copy = MotionEvent.obtain(ev);
            copy.offsetLocation(ev.getRawX() - ev.getX(), ev.getRawY() - ev.getY());
            velocity.addMovement(copy);
            copy.recycle();
        }

        private void recycleVelocity() {
            if (velocity != null) {
                velocity.recycle();
                velocity = null;
            }
        }
    }
}
