package io.minclash.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

final class AppUi {
    enum ColorMode {
        DARK("dark", "深色模式"),
        LIGHT("light", "浅色模式"),
        SYSTEM("system", "跟随系统");

        static final String PREFERENCE = "color_mode";
        final String value;
        final String label;

        ColorMode(String value, String label) {
            this.value = value;
            this.label = label;
        }

        static ColorMode current(Context context) {
            File file = file(context);
            try {
                if (file.isFile()) {
                    String value = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
                    for (ColorMode mode : values()) {
                        if (mode.value.equals(value)) return mode;
                    }
                }
            } catch (IOException ignored) { }
            SharedPreferences prefs = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE);
            String saved = prefs.getString(PREFERENCE, "");
            for (ColorMode mode : values()) {
                if (mode.value.equals(saved)) return mode;
            }
            return prefs.getBoolean("light_theme", false) ? LIGHT : DARK;
        }

        static synchronized void save(Context context, ColorMode mode) {
            context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                .edit().putString(PREFERENCE, mode.value).apply();
            File target = file(context);
            File pending = new File(target.getPath() + ".tmp");
            try {
                try (FileOutputStream output = new FileOutputStream(pending)) {
                    output.write(mode.value.getBytes(StandardCharsets.UTF_8));
                    output.getFD().sync();
                }
                Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
            } finally {
                try { Files.deleteIfExists(pending.toPath()); } catch (IOException ignored) { }
            }
        }

        private static File file(Context context) {
            return new File(context.getFilesDir(), "color-mode");
        }
    }

    record Summary(String title, String detail, String badge, int sourceIndex) {}
    record SearchBar(LinearLayout container, EditText input, View clear) {}
    private record SummaryRow(TextView title, TextView detail, TextView badge) {}

    static int BG = 0xFF0B0D10;
    static int CARD = 0xFF14181E;
    static int SURFACE_ALT = 0xFF1B2028;
    static int SURFACE_ELEVATED = 0xFF181D24;
    static int BORDER = 0xFF232A35;
    static int DIVIDER = 0xFF1E242E;
    static int TEXT = 0xFFF3F6FA;
    static int MUTED = 0xFF8B97A8;
    static int SUBTLE = 0xFF636F80;
    static int MINT = 0xFF34D399;
    static int ACCENT_SOFT = 0xFF14332A;
    static int ACCENT_ON = 0xFF06241B;
    static int AMBER = 0xFFFBBF24;
    static int AMBER_SOFT = 0xFF2E2412;
    static int RED = 0xFFFB7185;
    static int RED_SOFT = 0xFF31171D;
    static int INFO = 0xFF60A5FA;
    static int INFO_ON = 0xFF071D3B;
    static int INFO_SOFT = 0xFF152438;
    static int VIOLET = 0xFFA78BFA;
    static int VIOLET_SOFT = 0xFF231D36;
    static int RIPPLE = 0x2434D399;
    static int RIPPLE_NEUTRAL = 0x16FFFFFF;

    private static boolean light;

    static boolean isLight(Context context) {
        return switch (ColorMode.current(context)) {
            case DARK -> false;
            case LIGHT -> true;
            case SYSTEM -> (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                != Configuration.UI_MODE_NIGHT_YES;
        };
    }

    // UI surfaces and service overlays share the persisted app preference.
    static void configure(Context context) {
        light = isLight(context);
        BG = tone(0xFF0B0D10, 0xFFF3F5F7);
        CARD = tone(0xFF14181E, 0xFFFFFFFF);
        SURFACE_ALT = tone(0xFF1B2028, 0xFFEDF1F5);
        SURFACE_ELEVATED = tone(0xFF181D24, 0xFFFFFFFF);
        BORDER = tone(0xFF232A35, 0xFFE4E9EF);
        DIVIDER = tone(0xFF1E242E, 0xFFEAEFF4);
        TEXT = tone(0xFFF3F6FA, 0xFF111827);
        MUTED = tone(0xFF8B97A8, 0xFF5F6B7A);
        SUBTLE = tone(0xFF636F80, 0xFF8A96A6);
        MINT = tone(0xFF34D399, 0xFF059669);
        ACCENT_SOFT = tone(0xFF14332A, 0xFFE6F7F0);
        ACCENT_ON = tone(0xFF06241B, 0xFFFFFFFF);
        AMBER = tone(0xFFFBBF24, 0xFFD97706);
        AMBER_SOFT = tone(0xFF2E2412, 0xFFFEF3C7);
        RED = tone(0xFFFB7185, 0xFFE11D48);
        RED_SOFT = tone(0xFF31171D, 0xFFFFE4E6);
        INFO = tone(0xFF60A5FA, 0xFF2563EB);
        INFO_ON = tone(0xFF071D3B, 0xFFFFFFFF);
        INFO_SOFT = tone(0xFF152438, 0xFFEFF6FF);
        VIOLET = tone(0xFFA78BFA, 0xFF7C3AED);
        VIOLET_SOFT = tone(0xFF231D36, 0xFFF3EEFF);
        RIPPLE = tone(0x2434D399, 0x1A059669);
        RIPPLE_NEUTRAL = tone(0x16FFFFFF, 0x10000000);
    }

    static int tone(int dark, int white) { return light ? white : dark; }
    static boolean isLightMode() { return light; }

    static int quickTheme(Context context) {
        configure(context);
        return light ? R.style.ProxyQuickControlsLight : R.style.ProxyQuickControls;
    }

    private final Context context;

    AppUi(Context context) { this.context = context; }

    int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    float dpf(float value) { return value * context.getResources().getDisplayMetrics().density; }

    GradientDrawable surface(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    GradientDrawable outlined(int color, int radiusDp, int strokeColor, int strokePx) {
        GradientDrawable drawable = surface(color, radiusDp);
        drawable.setStroke(strokePx, strokeColor);
        return drawable;
    }

    GradientDrawable shape(int color, int radiusDp) {
        return surface(color, radiusDp);
    }

    int hairlinePx() {
        return Math.max(1, Math.round(dpf(0.65f)));
    }

    int cardStrokeColor() {
        return tone(0x16FFFFFF, 0x100F172A);
    }

    int tileStrokeColor() {
        return tone(0x10FFFFFF, 0x0C0F172A);
    }

    GradientDrawable tileSurface(int radiusDp) {
        return outlined(SURFACE_ALT, radiusDp, tileStrokeColor(), hairlinePx());
    }

    static int lerpColor(int from, int to, float t) {
        float clamped = t <= 0f ? 0f : t >= 1f ? 1f : t;
        int a = Math.round(((from >>> 24) & 0xFF) + (((to >>> 24) & 0xFF) - ((from >>> 24) & 0xFF)) * clamped);
        int r = Math.round(((from >>> 16) & 0xFF) + (((to >>> 16) & 0xFF) - ((from >>> 16) & 0xFF)) * clamped);
        int g = Math.round(((from >>> 8) & 0xFF) + (((to >>> 8) & 0xFF) - ((from >>> 8) & 0xFF)) * clamped);
        int b = Math.round((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * clamped);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    GradientDrawable overviewCardSurface() {
        return outlined(CARD, 22, cardStrokeColor(), hairlinePx());
    }

    void styleCardElevation(View view) {
        if (light) {
            view.setElevation(dp(1));
            if (Build.VERSION.SDK_INT >= 28) {
                view.setOutlineAmbientShadowColor(0x140F172A);
                view.setOutlineSpotShadowColor(0x140F172A);
            }
        } else {
            view.setElevation(0);
        }
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    LinearLayout card() { return card(20); }

    LinearLayout card(int radiusDp) {
        LinearLayout view = column();
        view.setPadding(dp(16), dp(16), dp(16), dp(16));
        view.setBackground(outlined(CARD, radiusDp, cardStrokeColor(), hairlinePx()));
        styleCardElevation(view);
        return view;
    }

    TextView label(String value, int size, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        view.setLineSpacing(dp(3), 1.08f);
        return view;
    }

    TextView title(String value, int size) {
        TextView view = label(value, size, TEXT, true);
        view.setLetterSpacing(-0.02f);
        return view;
    }

    TextView sectionTitle(String value) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(12);
        view.setTextColor(MUTED);
        view.setIncludeFontPadding(false);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setLetterSpacing(0.03f);
        return view;
    }

    TextView line(int size, int color, boolean bold) {
        TextView view = label("", size, color, bold);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    TextView monoLabel(String value, int size, int color) {
        TextView view = label(value, size, color, false);
        view.setTypeface(Typeface.MONOSPACE);
        return view;
    }

    void tnum(TextView view) {
        view.setFontFeatureSettings("tnum");
    }

    ImageView icon(int resId, int sizeDp, int tint) {
        ImageView view = new ImageView(context);
        Drawable drawable = context.getDrawable(resId);
        if (drawable != null) {
            drawable = drawable.mutate();
            drawable.setTint(tint);
            view.setImageDrawable(drawable);
        }
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int size = dp(sizeDp);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return view;
    }

    FrameLayout iconBadge(int resId, int tint, int bgColor, int boxDp, int iconDp) {
        FrameLayout box = new FrameLayout(context);
        int strokeColor = (tint & 0x00FFFFFF) | (light ? 0x1A000000 : 0x24000000);
        box.setBackground(outlined(bgColor, Math.max(9, Math.round(boxDp * 0.34f)), strokeColor, hairlinePx()));
        ImageView image = icon(resId, iconDp, tint);
        int iconSize = dp(iconDp);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER);
        box.addView(image, params);
        box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        int boxSize = dp(boxDp);
        box.setLayoutParams(new LinearLayout.LayoutParams(boxSize, boxSize));
        return box;
    }

    TextView pill(String text, int textColor, int bgColor) {
        TextView view = line(11, textColor, true);
        view.setText(text);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(9), dp(4), dp(9), dp(4));
        view.setBackground(surface(bgColor, 100));
        return view;
    }

    Button button(String title) {
        return createButton(title, false, false);
    }

    Button primaryButton(String title) {
        return createButton(title, true, false);
    }

    Button dangerButton(String title) {
        return createButton(title, false, true);
    }

    Button ghostButton(String title) {
        Button view = new Button(context);
        view.setText(title);
        view.setTextSize(13);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setAllCaps(false);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(dp(44));
        view.setMinimumHeight(dp(44));
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        view.setGravity(Gravity.CENTER);
        view.setStateListAnimator(null);
        view.setElevation(0);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE_NEUTRAL), null, surface(Color.WHITE, 12)));
        view.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}}, new int[] {SUBTLE, MUTED}));
        return view;
    }

    private Button createButton(String title, boolean primary, boolean danger) {
        Button view = new Button(context);
        view.setText(title);
        view.setTextSize(14);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setAllCaps(false);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(14), dp(10), dp(14), dp(10));
        view.setGravity(Gravity.CENTER);
        view.setStateListAnimator(null);
        view.setElevation(0);
        styleButton(view, primary, danger);
        return view;
    }

    void styleButton(Button view, boolean primary) {
        styleButton(view, primary, false);
    }

    void styleButton(Button view, boolean primary, boolean danger) {
        view.setActivated(primary);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {-android.R.attr.state_enabled}, surface(SURFACE_ALT, 14));
        int fill = primary ? MINT : danger ? RED_SOFT : SURFACE_ALT;
        states.addState(new int[] {}, surface(fill, 14));
        int rippleColor = primary ? 0x24000000 : danger ? 0x24FB7185 : RIPPLE_NEUTRAL;
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), states, null));
        int enabledText = primary ? ACCENT_ON : danger ? RED : TEXT;
        view.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
            new int[] {SUBTLE, enabledText}));
    }

    FrameLayout iconButton(int resId, String description, int tint) {
        FrameLayout target = new FrameLayout(context);
        int size = dp(44);
        target.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        target.setFocusable(true);
        target.setClickable(true);
        target.setContentDescription(description);
        target.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        target.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE_NEUTRAL), surface(SURFACE_ALT, 22), null));
        ImageView image = icon(resId, 20, tint);
        target.addView(image, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        return target;
    }

    LinearLayout topBar(String headingText, String subtitleText, Runnable onBack) {
        LinearLayout bar = row();
        FrameLayout back = iconButton(R.drawable.ic_back, "返回", TEXT);
        back.setOnClickListener(view -> onBack.run());
        bar.addView(back);

        LinearLayout titles = column();
        TextView heading = title(headingText, 21);
        heading.setAccessibilityHeading(true);
        add(titles, heading, 0);
        if (subtitleText != null && !subtitleText.isEmpty()) {
            add(titles, label(subtitleText, 12, MUTED, false), 3);
        }
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.setMarginStart(dp(12));
        bar.addView(titles, titleParams);
        return bar;
    }

    EditText search(String hint) {
        EditText view = new EditText(context);
        view.setTextSize(14);
        view.setSingleLine(true);
        view.setHint(hint);
        view.setHintTextColor(SUBTLE);
        view.setTextColor(TEXT);
        view.setPadding(dp(14), dp(10), dp(14), dp(10));
        view.setMinHeight(dp(48));
        view.setBackground(inputSurface());
        view.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        return view;
    }

    SearchBar searchBar(String hint) {
        LinearLayout container = row();
        container.setMinimumHeight(dp(46));
        container.setPaddingRelative(dp(12), 0, dp(6), 0);
        GradientDrawable unfocused = outlined(SURFACE_ALT, 14, BORDER, light ? 0 : dp(1));
        GradientDrawable focused = outlined(SURFACE_ALT, 14, MINT, dp(1));
        container.setBackground(unfocused);

        ImageView leading = icon(R.drawable.ic_search, 18, MUTED);
        container.addView(leading);

        EditText input = new EditText(context);
        input.setTextSize(14);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setHintTextColor(SUBTLE);
        input.setTextColor(TEXT);
        input.setBackground(null);
        input.setMinHeight(dp(44));
        input.setPaddingRelative(dp(8), dp(8), dp(4), dp(8));
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setOnFocusChangeListener((view, hasFocus) -> {
            container.setBackground(hasFocus ? focused : unfocused);
            Drawable iconDrawable = leading.getDrawable();
            if (iconDrawable != null) iconDrawable.setTint(hasFocus ? MINT : MUTED);
        });
        container.addView(input, new LinearLayout.LayoutParams(0, -2, 1));

        FrameLayout clear = new FrameLayout(context);
        clear.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(38)));
        clear.setContentDescription("清空搜索");
        clear.setFocusable(true);
        clear.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE_NEUTRAL), null, surface(Color.WHITE, 19)));
        clear.addView(icon(R.drawable.ic_close, 16, MUTED), new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(view -> input.getText().clear());
        container.addView(clear);

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                clear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        return new SearchBar(container, input, clear);
    }

    EditText input(String hint) {
        EditText view = new EditText(context);
        view.setTextSize(14);
        view.setSingleLine(true);
        view.setHint(hint);
        view.setHintTextColor(SUBTLE);
        view.setTextColor(TEXT);
        view.setPadding(dp(14), dp(12), dp(14), dp(12));
        view.setMinHeight(dp(48));
        view.setBackground(inputSurface());
        view.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        return view;
    }

    StateListDrawable inputSurface() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_focused}, outlined(SURFACE_ALT, 14, MINT, dp(1)));
        states.addState(new int[] {}, outlined(SURFACE_ALT, 14, BORDER, dp(1)));
        return states;
    }

    void styleSwitch(Switch toggle) {
        toggle.setThumbDrawable(context.getDrawable(R.drawable.switch_thumb));
        toggle.setTrackDrawable(context.getDrawable(light ? R.drawable.switch_track_light : R.drawable.switch_track_dark));
        toggle.setThumbTintList(null);
        toggle.setTrackTintList(null);
        toggle.setShowText(false);
        toggle.setSwitchMinWidth(dp(46));
        toggle.setSwitchPadding(dp(12));
        toggle.setMinHeight(dp(48));
        toggle.setTextSize(15);
        toggle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        toggle.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
            new int[] {SUBTLE, TEXT}));
        toggle.setOnClickListener(view -> AppHaptics.toggle(view, toggle.isChecked()));
    }

    void styleSpinner(Spinner spinner) {
        spinner.setBackground(outlined(SURFACE_ALT, 12, BORDER, light ? 0 : dp(1)));
        spinner.setPaddingRelative(dp(12), dp(4), dp(12), dp(4));
        spinner.setMinimumHeight(dp(44));
    }

    View divider(int insetStartDp, int insetEndDp) {
        View line = new View(context);
        line.setBackgroundColor(tone(0x14FFFFFF, 0x100F172A));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, hairlinePx());
        params.setMarginStart(dp(insetStartDp));
        params.setMarginEnd(dp(insetEndDp));
        line.setLayoutParams(params);
        return line;
    }

    void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    ArrayAdapter<String> spinner(String[] values) {
        return new ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, values) {
            private TextView row(int position, View old, boolean dropdown) {
                TextView view = old instanceof TextView text ? text : line(14, TEXT, false);
                view.setText(getItem(position));
                view.setGravity(Gravity.CENTER_VERTICAL);
                view.setPadding(dp(dropdown ? 14 : 6), dp(8), dp(dropdown ? 14 : 6), dp(8));
                view.setMinHeight(dp(44));
                view.setBackgroundColor(dropdown ? SURFACE_ELEVATED : Color.TRANSPARENT);
                return view;
            }
            @Override public View getView(int position, View old, ViewGroup parent) { return row(position, old, false); }
            @Override public View getDropDownView(int position, View old, ViewGroup parent) { return row(position, old, true); }
        };
    }

    void styleList(android.app.AlertDialog dialog) {
        ListView list = dialog.getListView();
        list.setDivider(new ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(dp(8));
        list.setPadding(dp(16), dp(6), dp(16), dp(10));
        list.setClipToPadding(false);
    }

    final class Summaries extends android.widget.BaseAdapter {
        private final java.util.List<Summary> entries = new java.util.ArrayList<>();
        private String empty = "没有匹配的项目";

        void empty(String message) { empty = message; }
        void set(java.util.List<Summary> values) { entries.clear(); entries.addAll(values); notifyDataSetChanged(); }

        @Override public int getCount() { return Math.max(1, entries.size()); }
        @Override public Summary getItem(int position) { return position >= 0 && position < entries.size() ? entries.get(position) : null; }
        @Override public long getItemId(int position) { Summary value = getItem(position); return value == null ? -1 : value.sourceIndex(); }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) { return getItem(position) != null; }

        @Override public View getView(int position, View old, ViewGroup parent) {
            Summary value = getItem(position);
            if (value == null) {
                TextView view = label(empty, 14, MUTED, false);
                view.setGravity(Gravity.CENTER);
                view.setPadding(dp(16), dp(32), dp(16), dp(32));
                return view;
            }
            LinearLayout row;
            SummaryRow holder;
            if (old instanceof LinearLayout existing && existing.getTag() instanceof SummaryRow tag) {
                row = existing;
                holder = tag;
            } else {
                row = column();
                row.setPadding(dp(14), dp(13), dp(14), dp(13));
                row.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                    outlined(SURFACE_ALT, 16, BORDER, light ? 0 : dp(1)), null));
                LinearLayout top = row();
                TextView title = line(15, TEXT, true);
                top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
                TextView badge = pill("", MINT, ACCENT_SOFT);
                LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(-2, -2);
                badgeParams.setMarginStart(dp(8));
                top.addView(badge, badgeParams);
                row.addView(top);
                TextView detail = label("", 12, MUTED, false);
                detail.setMaxLines(3);
                detail.setEllipsize(TextUtils.TruncateAt.END);
                add(row, detail, 6);
                holder = new SummaryRow(title, detail, badge);
                row.setTag(holder);
            }
            holder.title().setText(value.title());
            holder.detail().setText(value.detail());
            holder.detail().setVisibility(value.detail().isEmpty() ? View.GONE : View.VISIBLE);
            holder.badge().setText(value.badge());
            holder.badge().setVisibility(value.badge().isEmpty() ? View.GONE : View.VISIBLE);
            return row;
        }
    }
}
