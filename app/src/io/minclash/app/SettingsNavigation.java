package io.minclash.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Compact settings index with one detail page visible at a time. */
final class SettingsNavigation {
    private record Page(String title, LinearLayout body, TextView summary, View row, View divider,
                        String description, TextView hint, LinearLayout group) {}
    private final AppUi ui;
    private final ScrollView scroll;
    private final LinearLayout root;
    private final LinearLayout index;
    final LinearLayout connectionNotice;
    private final EditText search;
    private final TextView empty;
    private final Map<LinearLayout, TextView> headings = new LinkedHashMap<>();
    private final Set<String> hidden = new HashSet<>();
    private String experimentalKeywords = "";
    private SettingsSearch filter = new SettingsSearch("");
    private final LinearLayout headerRow;
    private final FrameLayout back;
    private final TextView title;
    private final TextView subtitle;
    private final Runnable changed;
    private final Map<String, Page> pages = new LinkedHashMap<>();
    private final Map<String, Runnable> pageBuilders = new LinkedHashMap<>();
    private final Map<String, Integer> positions = new LinkedHashMap<>();
    private String selected = "";

    SettingsNavigation(Context context, LinearLayout parent, ScrollView scroll, Runnable changed) {
        ui = new AppUi(context);
        this.scroll = scroll;
        this.changed = changed;
        root = parent;

        headerRow = ui.row();
        back = ui.iconButton(R.drawable.ic_back, "返回设置", AppUi.TEXT);
        back.setVisibility(View.GONE);
        back.setOnClickListener(view -> back());
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44));
        backParams.setMarginEnd(ui.dp(12));
        headerRow.addView(back, backParams);

        LinearLayout titles = ui.column();
        title = ui.title("设置", 28);
        title.setAccessibilityHeading(true);
        ui.add(titles, title, 0);
        subtitle = ui.label("常用功能与连接偏好", 13, AppUi.MUTED, false);
        ui.add(titles, subtitle, 5);
        headerRow.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        ui.add(root, headerRow, 0);
        connectionNotice = ui.column();
        ui.add(root, connectionNotice, 0);

        index = ui.column();
        index.setFocusableInTouchMode(true);
        ui.add(root, index, 6);
        AppUi.SearchBar bar = ui.searchBar("搜索设置，例如悬浮窗、DNS");
        search = bar.input();
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        ui.add(index, bar.container(), 10);
        empty = ui.label("没有找到相关设置，试试其他关键词", 14, AppUi.MUTED, false);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(View.GONE);
        empty.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(index, empty, 32);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable text) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                filter = new SettingsSearch(text.toString());
                filterRows();
                scroll.scrollTo(0, 0);
                changed.run();
            }
        });
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            finishTyping();
            return true;
        });
    }

    LinearLayout group(String name) {
        TextView heading = ui.sectionTitle(name);
        ui.add(index, heading, 16);
        LinearLayout group = ui.column();
        headings.put(group, heading);
        group.setBackground(ui.overviewCardSurface());
        group.setClipToOutline(true);
        ui.styleCardElevation(group);
        ui.add(index, group, 8);
        return group;
    }

    LinearLayout page(LinearLayout group, String id, String name, String summary) {
        return entry(group, id, name, summary, 0, 0, 0, null);
    }

    LinearLayout page(LinearLayout group, String id, String name, String summary, int iconRes, int tint, int bg) {
        return entry(group, id, name, summary, iconRes, tint, bg, null);
    }

    void page(LinearLayout group, String id, String name, String summary, Consumer<LinearLayout> build) {
        page(group, id, name, summary, 0, 0, 0, build);
    }

    void page(LinearLayout group, String id, String name, String summary, int iconRes, int tint, int bg,
              Consumer<LinearLayout> build) {
        LinearLayout body = page(group, id, name, summary, iconRes, tint, bg);
        pageBuilders.put(id, () -> build.accept(body));
    }

    void action(LinearLayout group, String id, String name, String summary, Runnable action) {
        entry(group, id, name, summary, 0, 0, 0, action);
    }

    void action(LinearLayout group, String id, String name, String summary, int iconRes, int tint, int bg,
                Runnable action) {
        entry(group, id, name, summary, iconRes, tint, bg, action);
    }

    private LinearLayout entry(LinearLayout group, String id, String name, String summary,
                               int iconRes, int tint, int bg, Runnable action) {
        View divider = null;
        if (group.getChildCount() > 0) {
            divider = ui.divider(iconRes != 0 ? 62 : 16, 16);
            group.addView(divider);
        }
        LinearLayout row = new LinearLayout(root.getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(16), ui.dp(12), ui.dp(14), ui.dp(12));
        row.setMinimumHeight(ui.dp(60));
        row.setBackground(new RippleDrawable(
            ColorStateList.valueOf(AppUi.RIPPLE), null, ui.surface(0xFFFFFFFF, 0)));
        row.setFocusable(true);
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.setClassName(Button.class.getName());
            }
        });
        if (iconRes != 0) {
            FrameLayout badge = ui.iconBadge(iconRes, tint, bg, 34, 17);
            LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34));
            badgeParams.setMarginEnd(ui.dp(12));
            row.addView(badge, badgeParams);
        }
        LinearLayout text = ui.column();
        ui.add(text, ui.label(name, 15, AppUi.TEXT, true), 0);
        TextView detail = ui.label(summary, 12, AppUi.MUTED, false);
        ui.add(text, detail, 4);
        TextView hint = ui.label("", 12, AppUi.MINT, false);
        hint.setVisibility(View.GONE);
        ui.add(text, hint, 4);
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView arrow = ui.icon(R.drawable.ic_chevron_right, 16, AppUi.SUBTLE);
        LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16));
        arrowParams.setMarginStart(ui.dp(10));
        row.addView(arrow, arrowParams);
        row.setOnClickListener(view -> {
            if (action == null) show(id);
            else {
                finishTyping();
                action.run();
            }
        });
        group.addView(row, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout body = null;
        if (action == null) {
            body = ui.column();
            body.setVisibility(View.GONE);
            ui.add(root, body, 16);
        }
        pages.put(id, new Page(name, body, detail, row, divider, summary, hint, group));
        return body;
    }

    void experimentalFeatures(boolean bypass, boolean protection) {
        String next = SettingsSearch.experimentalKeywords(bypass, protection);
        if (next.equals(experimentalKeywords)) return;
        experimentalKeywords = next;
        filterRows();
    }

    void visible(String id, boolean visible) {
        if (!visible && selected.equals(id)) show("");
        if (visible ? hidden.remove(id) : hidden.add(id)) filterRows();
    }

    private void filterRows() {
        Set<LinearLayout> shownGroups = new HashSet<>();
        for (var entry : pages.entrySet()) {
            String id = entry.getKey();
            Page page = entry.getValue();
            LinearLayout group = page.group();
            String hint = hidden.contains(id) ? null : filter.match(id, headings.get(group).getText().toString(),
                page.title(), page.summary().getText().toString(), page.description() + (id.equals("experimental") ? experimentalKeywords : ""));
            boolean shown = hint != null;
            page.row().setVisibility(shown ? View.VISIBLE : View.GONE);
            page.hint().setVisibility(shown && !hint.isEmpty() ? View.VISIBLE : View.GONE);
            if (shown) page.hint().setText(hint);
            boolean previousVisible = shownGroups.contains(group);
            if (page.divider() != null) page.divider().setVisibility(shown && previousVisible ? View.VISIBLE : View.GONE);
            if (shown) shownGroups.add(group);
        }
        headings.forEach((group, heading) -> {
            int visibility = shownGroups.contains(group) ? View.VISIBLE : View.GONE;
            group.setVisibility(visibility);
            heading.setVisibility(visibility);
        });
        empty.setVisibility(shownGroups.isEmpty() ? View.VISIBLE : View.GONE);
    }

    void finishTyping() {
        if (!search.hasFocus()) return;
        search.getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    void summary(String id, String value) {
        Page page = pages.get(id);
        if (page == null) return;
        TextView text = page.summary();
        if (!value.contentEquals(text.getText())) {
            text.setText(value);
            if (filter.active()) filterRows();
        }
    }

    void enabled(String id, boolean enabled) {
        Page page = pages.get(id);
        if (page == null) return;
        View row = page.row();
        row.setEnabled(enabled);
        row.setAlpha(enabled ? 1f : 0.48f);
    }

    void show(String id) {
        finishTyping();
        if (!id.isEmpty() && (hidden.contains(id) || !pages.containsKey(id) || pages.get(id).body() == null)) id = "";
        positions.put(selected, scroll.getScrollY());
        selected = id;
        Runnable build = pageBuilders.remove(selected);
        if (build != null) build.run();
        boolean home = selected.isEmpty();
        connectionNotice.setVisibility(home || selected.equals("keepalive") || selected.equals("webrtc")
            ? View.VISIBLE : View.GONE);
        index.setVisibility(home ? View.VISIBLE : View.GONE);
        back.setVisibility(home ? View.GONE : View.VISIBLE);
        title.setText(home ? "设置" : pages.get(selected).title());
        title.setTextSize(home ? 28 : 21);
        subtitle.setVisibility(home ? View.VISIBLE : View.GONE);
        for (Map.Entry<String, Page> entry : pages.entrySet()) {
            LinearLayout body = entry.getValue().body();
            if (body != null) {
                boolean active = entry.getKey().equals(selected);
                body.setVisibility(active ? View.VISIBLE : View.GONE);
                if (active) {
                    body.setAlpha(0f);
                    body.animate().alpha(1f).setDuration(150).start();
                }
            }
        }
        if (home) {
            index.setAlpha(0f);
            index.animate().alpha(1f).setDuration(150).start();
        }
        int offset = positions.getOrDefault(selected, 0);
        scroll.post(() -> scroll.scrollTo(0, offset));
        changed.run();
    }

    boolean handlesBack() { return !selected.isEmpty() || search.length() > 0; }

    boolean back() {
        if (!selected.isEmpty()) show("");
        else if (search.length() > 0) {
            finishTyping();
            search.setText("");
        } else return false;
        return true;
    }

    void save(Bundle state) {
        positions.put(selected, scroll.getScrollY());
        state.putString("settings_section", selected);
        state.putString("settings_search", search.getText().toString());
        for (Map.Entry<String, Integer> entry : positions.entrySet()) state.putInt("settings_scroll_" + entry.getKey(), entry.getValue());
    }

    void restore(Bundle state) {
        String target = state.getString("settings_section", "");
        search.setText(state.getString("settings_search", ""));
        search.setSelection(search.length());
        show(target);
        positions.put("", state.getInt("settings_scroll_", 0));
        for (String id : pages.keySet()) positions.put(id, state.getInt("settings_scroll_" + id, 0));
        int offset = positions.getOrDefault(selected, 0);
        scroll.post(() -> scroll.scrollTo(0, offset));
    }
}
