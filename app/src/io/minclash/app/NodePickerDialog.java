package io.minclash.app;

import static io.minclash.app.AppUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Owns node filtering, subscription-scoped favorites and the lifetime of latency probes. */
final class NodePickerDialog {
    private final Activity activity;
    private final AppUi ui;
    private final SharedPreferences prefs;
    private final Handler main;
    private final BooleanSupplier busy;
    private final Supplier<String> activeAddress;
    private final Consumer<String> message;
    private AlertDialog policyDialog;
    private PolicyAdapter activeAdapter;
    private final Supplier<NetworkChanges.Route> network;
    private final Supplier<NodeSampling.Core> core;

    void networkChanged() {
        if (activeAdapter != null && activeAdapter.nodePicker) activeAdapter.tests.networkChanged();
    }

    NodePickerDialog(Activity activity, AppUi ui, SharedPreferences prefs, Handler main, BooleanSupplier busy,
                     Supplier<String> activeAddress, Consumer<String> message,
                     Supplier<NetworkChanges.Route> network, Supplier<NodeSampling.Core> core) {
        this.network = network;
        this.core = core;
        this.activity = activity;
        this.ui = ui;
        this.prefs = prefs;
        this.main = main;
        this.busy = busy;
        this.activeAddress = activeAddress;
        this.message = message;
    }

    void dismiss() {
        if (policyDialog != null) policyDialog.dismiss();
    }

    void showGroups(List<Controller.Group> groups, Consumer<Controller.Group> open) {
        if (groups.size() == 1) {
            open.accept(groups.get(0));
            return;
        }
        Map<String, Controller.Group> byName = Controller.groupIndex(groups);
        List<Controller.Group> ordered = new ArrayList<>(groups);
        ordered.sort(Comparator.comparing((Controller.Group group) -> ProxyGroupSection.of(group.name()))
            .thenComparing(group -> !ProxyGroupSection.isProxies(group.name())));
        List<PolicyItem> items = new ArrayList<>();
        for (int i = 0; i < ordered.size(); i++) {
            Controller.Group group = ordered.get(i);
            items.add(new PolicyItem(SubscriptionMix.original(group.name()), "当前出口 · " + groupRoute(group, byName),
                group.current().equals("DIRECT") ? "直连" : group.automatic() ? "自动" : "手动", false, true, i,
                ProxyGroupSection.of(group.name()).label));
        }
        show("代理组与节点", groups.size() + " 个代理组 · 点击查看可选节点", "搜索代理组或当前出口", items,
            (dialog, index) -> { dialog.dismiss(); open.accept(ordered.get(index)); }, null, null,
            index -> ordered.get(index).name(), false, "");
    }

    private String groupRoute(Controller.Group group, Map<String, Controller.Group> groups) {
        List<String> route = Controller.route(group, groups);
        if (route.isEmpty()) return "尚未选择";
        return TextUtils.join(" → ", route.stream().map(Controller::outletLabel).toArray());
    }

    void showNodes(Controller.Group group, List<Controller.Group> groups, Runnable browseGroups,
                   String provider, BiConsumer<String, String> select) {
        Map<String, Controller.Group> byName = Controller.groupIndex(groups);
        List<PolicyItem> items = new ArrayList<>();
        for (int i = 0; i < group.options().size(); i++) {
            String option = group.options().get(i);
            String detail = option.equals("DIRECT") ? "直接连接，不经过代理"
                : option.equals("REJECT") || option.equals("REJECT-DROP") ? "拒绝连接" : "代理节点";
            Controller.Group candidate = byName.get(option);
            if (candidate != null) detail = "代理组 · " + groupRoute(candidate, byName);
            boolean selected = option.equals(group.current());
            items.add(new PolicyItem(Controller.outletLabel(option), detail,
                selected ? "当前" : "", selected, false, i, ""));
        }
        show(SubscriptionMix.label(group.name()) + " · 选择出口", group.options().size() + " 个选项 · 点击切换", "搜索节点或代理组", items,
            (dialog, index) -> {
                dialog.dismiss();
                String option = group.options().get(index);
                if (!option.equals(group.current())) select.accept(group.name(), option);
            }, group.automatic() ? () -> select.accept(group.name(), null) : null, browseGroups, group.options()::get, true, provider);
    }

    private record PolicyItem(String title, String detail, String badge, boolean selected, boolean navigates,
                              int index, String section) {}

    private void show(String title, String subtitle, String hint, List<PolicyItem> items,
                                BiConsumer<AlertDialog, Integer> onPick, Runnable reset, Runnable browseGroups,
                                java.util.function.IntFunction<String> testName, boolean nodePicker, String provider) {
        if (policyDialog != null) policyDialog.dismiss();
        LinearLayout header = BottomSheetHelper.sheetHeader(activity, title, subtitle);
        PolicyAdapter adapter = new PolicyAdapter(items, testName, nodePicker, provider);
        if (nodePicker) adapter.addControls(header);
        AppUi.SearchBar searchBar = ui.searchBar(hint);
        EditText search = searchBar.input();
        ui.add(header, searchBar.container(), 12);
        adapter.filter("");
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                String query = text.toString().trim().toLowerCase(Locale.ROOT);
                adapter.filter(query);
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setCustomTitle(header)
            .setAdapter(adapter, null).setNegativeButton("关闭", null);
        if (reset != null) builder.setNeutralButton("恢复自动", (dialog, which) -> reset.run());
        if (browseGroups != null) builder.setPositiveButton("所有代理组", (dialog, which) -> browseGroups.run());
        AlertDialog dialog = builder.show();
        policyDialog = dialog;
        activeAdapter = adapter;
        adapter.list = dialog.getListView();
        dialog.setOnDismissListener(dismissed -> {
            adapter.close();
            if (activeAdapter == adapter) activeAdapter = null;
            if (policyDialog == dialog) policyDialog = null;
        });
        dialog.getListView().setDivider(null);
        dialog.getListView().setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(8));
        dialog.getListView().setClipToPadding(false);
        dialog.getListView().setOnItemClickListener((parent, view, index, id) -> {
            if (adapter.configGeneration != RoutingStore.generation(activity)) { adapter.refreshItems(); return; }
            PolicyItem item = adapter.getItem(index);
            if (item != null && item.index() >= 0 && !busy.getAsBoolean()) {
                AppHaptics.confirm(view);
                onPick.accept(dialog, item.index());
            }
        });
        BottomSheetHelper.asBottomSheet(dialog, true);
        adapter.scrollToSelectedOnce();
    }

    private record PolicyRow(LinearLayout card, TextView title, TextView detail, ImageView favorite,
                             FrameLayout badgeHit, TextView badge, ImageView arrow) {}

    private final class PolicyAdapter extends BaseAdapter {
        private final List<PolicyItem> entries = new ArrayList<>();
        private final List<PolicyItem> source;
        private final List<String> names = new ArrayList<>();
        private final List<String> searchKeys = new ArrayList<>();
        private android.widget.ListView list;
        private List<Integer> order;
        private final java.util.function.IntFunction<String> testName;
        private final boolean nodePicker;
        private final String favoritesKey;
        private final Set<String> favorites;
        private final NodeLatencyBatch tests;
        private NodeLatencyBatch.Snapshot measurement;
        private String query = "";
        private boolean sortByDelay;
        private boolean hideFailed;
        private boolean closed;
        private boolean scrolledToSelected;
        private final int configGeneration = RoutingStore.generation(activity);
        private Button batchButton;
        private TextView progress;
        private FrameLayout progressTrack;
        private View progressFill;
        private final Runnable update = () -> refreshItems(true);

        PolicyAdapter(List<PolicyItem> items, java.util.function.IntFunction<String> testName, boolean nodePicker, String provider) {
            this.source = items;
            this.testName = testName;
            this.nodePicker = nodePicker;
            for (PolicyItem item : items) {
                names.add(testName.apply(item.index()));
                searchKeys.add((item.title() + " " + item.detail()).toLowerCase(Locale.ROOT));
            }
            favoritesKey = NodeList.favoritesKey(activeAddress.get());
            favorites = new LinkedHashSet<>();
            Map<String,Set<String>> saved = new java.util.HashMap<>();
            for (String name : names) {
                String scope = SubscriptionMix.scope(name);
                Set<String> entries = saved.computeIfAbsent(scope, key ->
                    prefs.getStringSet(SubscriptionMix.favoritesKey(key,favoritesKey),java.util.Collections.emptySet()));
                if (entries.contains(SubscriptionMix.original(name))) favorites.add(name);
            }
            sortByDelay = prefs.getBoolean("node_sort_delay", false);
            hideFailed = prefs.getBoolean("node_hide_failed", false);
            // Stage A retains only the latest result per digest for the lifetime of this picker.
            Map<String, NodeSampling.Sample> latest = new java.util.HashMap<>();
            NodeSampling sampling = nodePicker && provider.isEmpty()
                ? NodeSampling.picker(activity.getApplicationContext(), configGeneration, network, core,
                    sample -> latest.put(sample.digest(), sample)) : null;
            tests = new NodeLatencyBatch(name -> {
                NodeSampling.Core current = core.get();
                return Controller.measureDelay(name, provider, NetworkCheck.GOOGLE, current != null && current.verified());
            }, this::measurementsChanged, individual -> sampling == null ? null : sampling.begin(individual));
            measurement = tests.snapshot();
        }

        void addControls(LinearLayout header) {
            LinearLayout controls = new LinearLayout(activity);
            batchButton = pickerControl("测本组", false);
            batchButton.setOnClickListener(view -> {
                AppHaptics.tick(view);
                if (measurement.running()) tests.cancel();
                else if (!busy.getAsBoolean()) tests.start(names);
            });
            Button order = pickerControl("延迟排序", sortByDelay);
            order.setOnClickListener(view -> {
                AppHaptics.tick(view);
                scrolledToSelected = true;
                sortByDelay = !sortByDelay;
                prefs.edit().putBoolean("node_sort_delay", sortByDelay).apply();
                stylePickerChip(order, sortByDelay);
                refreshItems();
            });
            Button hide = pickerControl("隐藏失败", hideFailed);
            hide.setOnClickListener(view -> {
                AppHaptics.tick(view);
                scrolledToSelected = true;
                hideFailed = !hideFailed;
                prefs.edit().putBoolean("node_hide_failed", hideFailed).apply();
                stylePickerChip(hide, hideFailed);
                refreshItems();
            });
            for (Button control : new Button[] {batchButton, order, hide}) {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ui.dp(40), 1);
                if (controls.getChildCount() > 0) params.setMarginStart(ui.dp(8));
                controls.addView(control, params);
            }
            ui.add(header, controls, 12);
            progress = ui.label("Google 204 延迟 · 点击星标收藏并置顶", 11, MUTED, false);
            ui.add(header, progress, 8);
            progressTrack = new FrameLayout(activity);
            progressTrack.setBackground(ui.surface(BORDER, 100));
            progressTrack.setClipToOutline(true);
            progressFill = new View(activity);
            progressFill.setBackground(ui.surface(MINT, 100));
            progressTrack.addView(progressFill, new FrameLayout.LayoutParams(0, -1));
            progressTrack.setVisibility(View.GONE);
            LinearLayout.LayoutParams trackParams = new LinearLayout.LayoutParams(-1, ui.dp(3));
            trackParams.topMargin = ui.dp(6);
            header.addView(progressTrack, trackParams);
        }

        private void updateProgressBar() {
            if (progressTrack == null || progressFill == null) return;
            boolean show = measurement.running() && measurement.total() > 0;
            if (!show) {
                progressTrack.setVisibility(View.GONE);
                return;
            }
            progressTrack.setVisibility(View.VISIBLE);
            float fraction = Math.max(0f, Math.min(1f, (float) measurement.completed() / measurement.total()));
            Runnable applyWidth = () -> {
                if (closed || progressTrack == null || progressFill == null) return;
                int trackWidth = progressTrack.getWidth();
                if (trackWidth <= 0) return;
                ViewGroup.LayoutParams lp = progressFill.getLayoutParams();
                int targetWidth = Math.max(ui.dp(6), Math.round(trackWidth * fraction));
                if (lp.width != targetWidth) {
                    lp.width = targetWidth;
                    progressFill.setLayoutParams(lp);
                }
            };
            if (progressTrack.getWidth() > 0) applyWidth.run();
            else progressTrack.post(applyWidth);
        }

        void scrollToSelectedOnce() {
            if (!nodePicker || scrolledToSelected || !query.isEmpty() || list == null) return;
            list.post(() -> {
                if (closed || scrolledToSelected || !query.isEmpty() || list == null || activity.isDestroyed()) return;
                int target = -1;
                for (int i = 0; i < entries.size(); i++) {
                    if (entries.get(i).selected()) {
                        target = i;
                        break;
                    }
                }
                scrolledToSelected = true;
                if (target < 0) return;
                int height = list.getHeight();
                int offset = height > 0 ? Math.max(0, (height - ui.dp(72)) / 3) : ui.dp(120);
                list.setSelectionFromTop(target, offset);
            });
        }

        private Button pickerControl(String title, boolean active) {
            Button control = ui.button(title);
            control.setTextSize(12);
            control.setMinHeight(ui.dp(40));
            control.setMinimumHeight(ui.dp(40));
            control.setPadding(ui.dp(6), 0, ui.dp(6), 0);
            control.setSingleLine(true);
            stylePickerChip(control, active);
            return control;
        }

        private void stylePickerChip(Button control, boolean active) {
            control.setSelected(active);
            control.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                active ? ui.outlined(ACCENT_SOFT, 12, MINT, ui.dp(1)) : ui.surface(SURFACE_ALT, 12), null));
            control.setTextColor(active ? MINT : TEXT);
        }

        private void measure(int index) {
            if (!closed && !busy.getAsBoolean()) tests.startOne(testName.apply(index));
        }

        void close() {
            closed = true;
            tests.close();
            main.removeCallbacks(update);
        }

        void filter(String query) {
            if (!query.isEmpty()) scrolledToSelected = true;
            this.query = query;
            refreshItems(false);
        }

        private void measurementsChanged() {
            if (tests.running() && android.os.Looper.myLooper() != main.getLooper()) main.postDelayed(update, 80);
            else {
                main.removeCallbacks(update);
                main.post(update);
            }
        }

        private void refreshItems() {
            order = null;
            refreshItems(false);
        }

        private void refreshItems(boolean progressOnly) {
            if (closed || activity.isDestroyed()) return;
            if (configGeneration != RoutingStore.generation(activity)) {
                if (policyDialog != null) policyDialog.dismiss();
                message.accept("配置已变化，请重新打开代理组。");
                return;
            }
            NodeLatencyBatch.Snapshot previous = measurement;
            measurement = tests.snapshot();
            if ((sortByDelay || hideFailed) && !previous.delays().equals(measurement.delays())) order = null;
            if (batchButton != null) {
                batchButton.setText(measurement.running() ? "停止测速" : "测本组");
                batchButton.setEnabled(names.stream().anyMatch(NodeList::testable));
                String count = measurement.total() == 0 ? "" : (measurement.running() ? "测速中 " : "已测 ")
                    + measurement.completed() + "/" + measurement.total() + " · ";
                progress.setText(count + "Google 204 延迟 · 收藏置顶");
                updateProgressBar();
            }
            if (progressOnly && list != null && (!nodePicker || order != null)) {
                for (int i = 0; i < list.getChildCount(); i++) {
                    View row = list.getChildAt(i);
                    if (row.getTag() instanceof PolicyRow holder && holder.badgeHit().getTag() instanceof PolicyItem item) {
                        bindMeasurement(holder, item, testName.apply(item.index()));
                    }
                }
                return;
            }
            entries.clear();
            String section = "";
            if (nodePicker && order == null) order = NodeList.order(names, favorites, measurement.delays(), sortByDelay, hideFailed);
            int count = nodePicker ? order.size() : source.size();
            for (int i = 0; i < count; i++) {
                int index = nodePicker ? order.get(i) : i;
                if (!query.isEmpty() && !searchKeys.get(index).contains(query)) continue;
                PolicyItem item = source.get(index);
                if (!item.section().isEmpty() && !section.equals(item.section())) {
                    section = item.section();
                    entries.add(new PolicyItem(section, "", "", false, false, -1, ""));
                }
                entries.add(item);
            }
            notifyDataSetChanged();
        }

        @Override public int getCount() { return Math.max(1, entries.size()); }
        @Override public PolicyItem getItem(int index) { return index < entries.size() ? entries.get(index) : null; }
        @Override public long getItemId(int index) { return index; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int index) {
            PolicyItem item = getItem(index);
            return item != null && item.index() >= 0;
        }
        @Override public View getView(int index, View reusable, ViewGroup parent) {
            PolicyItem item = getItem(index);
            if (item == null) {
                TextView empty = ui.label(nodePicker && hideFailed ? "没有可显示的项目\n可关闭“隐藏失败”或修改搜索" : "没有匹配的项目", 14, MUTED, false);
                empty.setPadding(ui.dp(20), ui.dp(32), ui.dp(20), ui.dp(32));
                empty.setGravity(Gravity.CENTER);
                return empty;
            }
            if (item.index() < 0) {
                TextView heading = ui.sectionTitle(item.title());
                heading.setPadding(ui.dp(8), ui.dp(12), ui.dp(8), ui.dp(4));
                heading.setAccessibilityHeading(true);
                return heading;
            }
            LinearLayout row;
            PolicyRow holder;
            if (reusable instanceof LinearLayout layout && reusable.getTag() instanceof PolicyRow existing) {
                row = layout;
                holder = existing;
            } else {
                row = ui.column();
                row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                row.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
                LinearLayout card = new LinearLayout(activity);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(ui.dp(14), ui.dp(11), ui.dp(12), ui.dp(11));
                card.setDuplicateParentStateEnabled(true);
                LinearLayout details = ui.column();
                card.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
                TextView name = ui.label("", 15, TEXT, true);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                ui.add(details, name, 0);
                TextView detail = ui.label("", 11, MUTED, false);
                detail.setMaxLines(2);
                detail.setEllipsize(TextUtils.TruncateAt.END);
                ui.add(details, detail, 5);
                ImageView favorite = new ImageView(activity);
                favorite.setScaleType(ImageView.ScaleType.FIT_CENTER);
                favorite.setFocusable(false);
                favorite.setPadding(ui.dp(10), ui.dp(12), ui.dp(10), ui.dp(12));
                favorite.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE_NEUTRAL), null, ui.surface(Color.WHITE, 20)));
                card.addView(favorite, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(44)));
                FrameLayout badgeHit = new FrameLayout(activity);
                badgeHit.setFocusable(false);
                badgeHit.setMinimumWidth(ui.dp(54));
                badgeHit.setMinimumHeight(ui.dp(46));
                badgeHit.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE_NEUTRAL), null, ui.surface(Color.WHITE, 14)));
                TextView badge = ui.label("", 11, MINT, true);
                ui.tnum(badge);
                badge.setSingleLine(true);
                badge.setGravity(Gravity.CENTER);
                badge.setMinHeight(ui.dp(26));
                badge.setPadding(ui.dp(9), ui.dp(4), ui.dp(9), ui.dp(4));
                badge.setClickable(false);
                badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                badgeHit.addView(badge, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
                LinearLayout.LayoutParams hitParams = new LinearLayout.LayoutParams(-2, ui.dp(46));
                hitParams.setMarginStart(ui.dp(2));
                card.addView(badgeHit, hitParams);
                ImageView arrow = new ImageView(activity);
                arrow.setScaleType(ImageView.ScaleType.FIT_CENTER);
                arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16));
                arrowParams.setMarginStart(ui.dp(6));
                card.addView(arrow, arrowParams);
                ui.add(row, card, 0);
                holder = new PolicyRow(card, name, detail, favorite, badgeHit, badge, arrow);
                row.setTag(holder);
            }
            holder.title().setText(item.title());
            holder.detail().setText(item.detail());
            String name = testName.apply(item.index());
            boolean testable = NodeList.testable(name);
            boolean favorite = favorites.contains(name);
            holder.favorite().setVisibility(nodePicker && testable ? View.VISIBLE : View.GONE);
            Drawable star = activity.getDrawable(favorite ? R.drawable.ic_star_filled : R.drawable.ic_star_outline);
            if (star != null) {
                star = star.mutate();
                star.setTint(favorite ? AMBER : SUBTLE);
                holder.favorite().setImageDrawable(star);
            }
            holder.favorite().setContentDescription((favorite ? "取消收藏 " : "收藏 ") + item.title());
            holder.favorite().setOnClickListener(view -> {
                if (configGeneration != RoutingStore.generation(activity)) return;
                scrolledToSelected = true;
                AppHaptics.toggle(view, !favorite);
                String key = SubscriptionMix.favoritesKey(SubscriptionMix.scope(name),favoritesKey);
                String original = SubscriptionMix.original(name);
                Set<String> stored = new LinkedHashSet<>(prefs.getStringSet(key,java.util.Collections.emptySet()));
                if (favorites.add(name)) stored.add(original);
                else { favorites.remove(name); stored.remove(original); }
                prefs.edit().putStringSet(key,stored).apply();
                refreshItems();
            });
            holder.favorite().setFocusable(false);
            holder.badgeHit().setTag(item);
            bindMeasurement(holder, item, name);
            holder.card().setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                ui.outlined(item.selected() ? ACCENT_SOFT : SURFACE_ALT, 16,
                    item.selected() ? MINT : BORDER, ui.dp(1)), null));
            if (item.navigates() || item.selected()) {
                Drawable icon = activity.getDrawable(item.navigates() ? R.drawable.ic_chevron_right : R.drawable.ic_check);
                if (icon != null) {
                    icon = icon.mutate();
                    icon.setTint(item.selected() ? MINT : SUBTLE);
                    holder.arrow().setImageDrawable(icon);
                }
                holder.arrow().setVisibility(View.VISIBLE);
            } else {
                holder.arrow().setVisibility(View.INVISIBLE);
            }
            return row;
        }

        private void bindMeasurement(PolicyRow holder, PolicyItem item, String name) {
            boolean measurable = NodeList.testable(name) || name.equals("DIRECT");
            Integer delay = measurement.delays().get(name);
            if (!measurable) {
                holder.badge().setText(item.badge());
                holder.badgeHit().setVisibility(item.badge().isEmpty() ? View.GONE : View.VISIBLE);
                holder.badgeHit().setContentDescription(item.badge());
                holder.badgeHit().setOnClickListener(null);
                holder.badgeHit().setEnabled(false);
                holder.badgeHit().setClickable(false);
                holder.badgeHit().setFocusable(false);
            } else {
                String label = measurement.pending().contains(name) ? "…"
                    : delay == null ? "测速" : delay > 0 ? delay + " ms" : "失败";
                holder.badge().setText(label);
                holder.badgeHit().setVisibility(View.VISIBLE);
                holder.badgeHit().setContentDescription(item.title() + " · Google 204 延迟测速 · " + label);
                holder.badgeHit().setEnabled(!measurement.running());
                holder.badgeHit().setOnClickListener(view -> {
                    AppHaptics.tick(view);
                    measure(item.index());
                });
                holder.badgeHit().setClickable(true);
                holder.badgeHit().setFocusable(false);
            }
            int badgeTextColor;
            int badgeBgColor;
            if (!measurable || measurement.pending().contains(name) || delay == null) {
                boolean accent = item.selected() || item.badge().equals("直连") || item.badge().equals("自动");
                badgeTextColor = accent ? MINT : MUTED;
                badgeBgColor = accent ? ACCENT_SOFT : SURFACE_ELEVATED;
            } else if (delay <= 0) {
                badgeTextColor = RED;
                badgeBgColor = RED_SOFT;
            } else if (delay < 200) {
                badgeTextColor = MINT;
                badgeBgColor = ACCENT_SOFT;
            } else if (delay < 500) {
                badgeTextColor = AMBER;
                badgeBgColor = AMBER_SOFT;
            } else {
                badgeTextColor = RED;
                badgeBgColor = RED_SOFT;
            }
            holder.badge().setTextColor(badgeTextColor);
            holder.badge().setBackground(ui.surface(badgeBgColor, 100));
            holder.badge().setPadding(ui.dp(9), ui.dp(4), ui.dp(9), ui.dp(4));
        }
    }
}
