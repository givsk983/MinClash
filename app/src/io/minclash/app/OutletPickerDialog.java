package io.minclash.app;

import static io.minclash.app.AppUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Card-styled bottom sheet for picking an outlet across common rules and subscription scopes. */
final class OutletPickerDialog {
    private static final int TYPE_SECTION = 0;
    private static final int TYPE_OPTION = 1;
    private static final int TYPE_EMPTY = 2;

    private record Entry(int type, String sectionKey, String title, String detail, int targetIndex,
                         int count, boolean expanded, boolean selected) {}
    private record SectionHolder(LinearLayout container, TextView title, TextView count, ImageView chevron) {}
    private record OptionHolder(LinearLayout card, TextView title, TextView detail, ImageView check) {}

    private OutletPickerDialog() {}

    static AlertDialog show(Activity activity, AppUi ui, String title, List<String> targets,
                            String[] labels, int current, int bypassIndex, Runnable connections,
                            IntConsumer choose, Consumer<AlertDialog> track) {
        Map<String, List<Integer>> sections = new LinkedHashMap<>();
        for (int i = 0; i < targets.size(); i++) {
            String t = targets.get(i);
            String key = t.isEmpty() || t.equals("DIRECT") || t.equals("REJECT") ? "*" : SubscriptionMix.scope(t);
            sections.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
        }
        Set<String> expanded = new LinkedHashSet<>();
        expanded.add(current < 0 || current >= targets.size() ? "" : SubscriptionMix.scope(targets.get(current)));
        List<Entry> entries = new ArrayList<>();

        LinearLayout header = BottomSheetHelper.sheetHeader(activity, title,
            targets.size() + " 个可选出口 · 点击分组展开或选择");
        AppUi.SearchBar searchBar = ui.searchBar("搜索订阅或代理组");
        EditText search = searchBar.input();
        ui.add(header, searchBar.container(), 10);

        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return entries.size(); }
            @Override public Entry getItem(int position) { return entries.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public int getViewTypeCount() { return 3; }
            @Override public int getItemViewType(int position) { return entries.get(position).type(); }
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int position) { return entries.get(position).type() != TYPE_EMPTY; }

            @Override public View getView(int position, View reusable, ViewGroup parent) {
                Entry entry = getItem(position);
                if (entry.type() == TYPE_EMPTY) {
                    TextView empty = reusable instanceof TextView existing ? existing
                        : ui.label("没有匹配的出口", 14, MUTED, false);
                    empty.setGravity(Gravity.CENTER);
                    empty.setPadding(ui.dp(20), ui.dp(28), ui.dp(20), ui.dp(28));
                    return empty;
                }
                if (entry.type() == TYPE_SECTION) {
                    LinearLayout row;
                    SectionHolder holder;
                    if (reusable instanceof LinearLayout existing && existing.getTag() instanceof SectionHolder tag) {
                        row = existing;
                        holder = tag;
                    } else {
                        row = ui.row();
                        row.setMinimumHeight(ui.dp(46));
                        row.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
                        row.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE_NEUTRAL),
                            ui.surface(CARD, 12), null));
                        ImageView chevron = ui.icon(R.drawable.ic_chevron_right, 16, MUTED);
                        row.addView(chevron);
                        TextView name = ui.line(13, TEXT, true);
                        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, -2, 1);
                        nameParams.setMarginStart(ui.dp(8));
                        row.addView(name, nameParams);
                        TextView count = ui.pill("", MUTED, SURFACE_ALT);
                        ui.tnum(count);
                        LinearLayout.LayoutParams countParams = new LinearLayout.LayoutParams(-2, -2);
                        countParams.setMarginStart(ui.dp(8));
                        row.addView(count, countParams);
                        holder = new SectionHolder(row, name, count, chevron);
                        row.setTag(holder);
                    }
                    holder.title().setText(entry.title());
                    holder.count().setText(entry.count() + " 项");
                    holder.chevron().setRotation(entry.expanded() ? 90f : 0f);
                    Drawable chevronDrawable = holder.chevron().getDrawable();
                    if (chevronDrawable != null) chevronDrawable.setTint(entry.expanded() ? MINT : MUTED);
                    holder.container().setContentDescription(entry.title() + "，共 " + entry.count() + " 项，"
                        + (entry.expanded() ? "已展开" : "已折叠"));
                    return row;
                }
                LinearLayout card;
                OptionHolder holder;
                if (reusable instanceof LinearLayout existing && existing.getTag() instanceof OptionHolder tag) {
                    card = existing;
                    holder = tag;
                } else {
                    card = ui.row();
                    card.setMinimumHeight(ui.dp(50));
                    card.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
                    LinearLayout texts = ui.column();
                    TextView name = ui.label("", 14, TEXT, true);
                    name.setMaxLines(2);
                    name.setEllipsize(TextUtils.TruncateAt.END);
                    ui.add(texts, name, 0);
                    TextView detail = ui.line(11, MUTED, false);
                    ui.add(texts, detail, 3);
                    card.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
                    ImageView check = ui.icon(R.drawable.ic_check, 18, MINT);
                    LinearLayout.LayoutParams checkParams = new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18));
                    checkParams.setMarginStart(ui.dp(10));
                    card.addView(check, checkParams);
                    holder = new OptionHolder(card, name, detail, check);
                    card.setTag(holder);
                }
                holder.title().setText(entry.title());
                holder.title().setTextColor(entry.selected() ? MINT : TEXT);
                holder.detail().setText(entry.detail());
                holder.detail().setVisibility(entry.detail().isEmpty() ? View.GONE : View.VISIBLE);
                holder.check().setVisibility(entry.selected() ? View.VISIBLE : View.INVISIBLE);
                card.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                    entry.selected() ? ui.outlined(ACCENT_SOFT, 14, MINT, ui.dp(1))
                        : ui.outlined(SURFACE_ALT, 14, BORDER, AppUi.isLightMode() ? 0 : ui.dp(1)), null));
                return card;
            }
        };

        Runnable refresh = () -> {
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            entries.clear();
            for (var section : sections.entrySet()) {
                String key = section.getKey();
                boolean common = key.equals("*");
                boolean open = common || expanded.contains(key) || !query.isEmpty();
                String sectionName = common ? "" : SubscriptionMix.title(key);
                List<Integer> matches = new ArrayList<>();
                for (int idx : section.getValue()) {
                    String searchable = (sectionName + " " + labels[idx]).toLowerCase(Locale.ROOT);
                    if (query.isEmpty() || searchable.contains(query)) matches.add(idx);
                }
                if (matches.isEmpty()) continue;
                if (!common) {
                    entries.add(new Entry(TYPE_SECTION, key, sectionName, "", -1, matches.size(), open, false));
                }
                if (open) {
                    for (int idx : matches) {
                        String raw = targets.get(idx);
                        String optionTitle = common ? labels[idx] : SubscriptionMix.original(raw);
                        String optionDetail = idx == bypassIndex ? "不经过 TUN，由系统直接联网"
                            : raw.isEmpty() ? "跟随规则默认出口"
                            : raw.equals("DIRECT") ? "直接连接，不经过代理"
                            : raw.equals("REJECT") ? "拒绝连接"
                            : !query.isEmpty() && !sectionName.isEmpty() ? sectionName : "";
                        entries.add(new Entry(TYPE_OPTION, key, optionTitle, optionDetail, idx, 0, true, current == idx));
                    }
                }
            }
            if (entries.isEmpty()) {
                entries.add(new Entry(TYPE_EMPTY, "", "", "", -1, 0, false, false));
            }
            adapter.notifyDataSetChanged();
        };

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refresh.run(); }
        });
        refresh.run();

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
            .setCustomTitle(header)
            .setAdapter(adapter, null)
            .setNegativeButton("取消", null);
        if (connections != null) {
            builder.setNeutralButton("当前连接", (d, which) -> connections.run());
        }
        AlertDialog dialog = builder.show();
        track.accept(dialog);
        ListView list = dialog.getListView();
        list.setDivider(new ColorDrawable(android.graphics.Color.TRANSPARENT));
        list.setDividerHeight(ui.dp(6));
        list.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(10));
        list.setClipToPadding(false);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Entry entry = (Entry) adapter.getItem(position);
            if (entry.type() == TYPE_SECTION) {
                AppHaptics.tick(view);
                if (!expanded.add(entry.sectionKey())) expanded.remove(entry.sectionKey());
                refresh.run();
            } else if (entry.type() == TYPE_OPTION && entry.targetIndex() >= 0) {
                AppHaptics.confirm(view);
                dialog.dismiss();
                choose.accept(entry.targetIndex());
            }
        });
        BottomSheetHelper.asBottomSheet(dialog, true);
        return dialog;
    }
}
