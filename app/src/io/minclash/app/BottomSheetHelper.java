package io.minclash.app;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Insets;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Styles AlertDialogs into bottom-anchored sheets or crisp centered confirmation dialogs. */
final class BottomSheetHelper {
    private BottomSheetHelper() {}

    static void enableSearchKeyboard(AlertDialog dialog) {
        // AlertDialog's text-editor detection does not inspect its custom title.
        dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
    }

    static void asBottomSheet(AlertDialog dialog) {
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
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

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
        wrapper.setGravity(Gravity.CENTER_HORIZONTAL);
        wrapper.setPadding(0, ui.dp(10), 0, ui.dp(6));
        View pill = new View(context);
        pill.setBackground(ui.surface(AppUi.BORDER, 100));
        wrapper.addView(pill, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(4)));
        return wrapper;
    }

    static LinearLayout sheetHeader(Context context, String titleText, String subtitleText) {
        AppUi ui = new AppUi(context);
        LinearLayout header = ui.column();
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
}
