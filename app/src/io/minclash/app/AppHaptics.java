package io.minclash.app;

import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.View;

/** Lightweight, permission-free haptic helpers that follow the system vibration setting. */
final class AppHaptics {
    private AppHaptics() {}

    static void tick(View view) {
        if (view == null) return;
        int constant = Build.VERSION.SDK_INT >= 34
            ? HapticFeedbackConstants.SEGMENT_TICK
            : HapticFeedbackConstants.CLOCK_TICK;
        view.performHapticFeedback(constant);
    }

    static void toggle(View view, boolean checked) {
        if (view == null) return;
        int constant;
        if (Build.VERSION.SDK_INT >= 34) {
            constant = checked ? HapticFeedbackConstants.TOGGLE_ON : HapticFeedbackConstants.TOGGLE_OFF;
        } else {
            constant = checked ? HapticFeedbackConstants.CONTEXT_CLICK : HapticFeedbackConstants.CLOCK_TICK;
        }
        view.performHapticFeedback(constant);
    }

    static void confirm(View view) {
        if (view == null) return;
        int constant = Build.VERSION.SDK_INT >= 30
            ? HapticFeedbackConstants.CONFIRM
            : HapticFeedbackConstants.CONTEXT_CLICK;
        view.performHapticFeedback(constant);
    }

    static void reject(View view) {
        if (view == null) return;
        int constant = Build.VERSION.SDK_INT >= 30
            ? HapticFeedbackConstants.REJECT
            : HapticFeedbackConstants.CONTEXT_CLICK;
        view.performHapticFeedback(constant);
    }
}
