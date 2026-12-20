package io.minclash.app;

import static io.minclash.app.AppUi.*;

import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Displays the staged per-app rules. Only the visible rows request icons. */
final class RoutingAdapter extends BaseAdapter {
    private record RoutingRow(ImageView icon, TextView missingIcon, TextView name, TextView packageName, TextView policy) {}

    private final AppUi ui;
    private final AppIconLoader routingIcons;
    private final boolean allowRoot;
    private final List<AppRouting.Entry> entries = new ArrayList<>();
    private boolean assigned, staged, emptyQuery;

    RoutingAdapter(AppUi ui, AppIconLoader icons, boolean allowRoot) {
        this.ui = ui;
        this.routingIcons = icons;
        this.allowRoot = allowRoot;
    }

    int filter(List<AppRouting.Entry> apps, Map<String, AppRouting.Choice> pending,
               AppCategories.Category category, String query) {
        staged = category.id().equals(AppCategories.PENDING);
        assigned = category.id().equals(AppCategories.ASSIGNED);
        emptyQuery = query.isEmpty();
        entries.clear();
        for (AppRouting.Entry original : apps) {
            AppRouting.Choice edit = pending.get(original.packageName());
            AppRouting.Entry app = edit == null ? original : new AppRouting.Entry(original.label(), original.packageName(),
                edit.target(), original.installed(), original.system(), original.launchable(), edit.bypassed());
            if (staged ? edit == null : !category.includes(app)) continue;
            if (!emptyQuery && !(app.label() + " " + app.packageName()).toLowerCase(Locale.ROOT).contains(query)) continue;
            entries.add(app);
        }
        notifyDataSetChanged();
        return entries.size();
    }

    @Override public int getCount() { return Math.max(1, entries.size()); }
    @Override public AppRouting.Entry getItem(int index) { return index < entries.size() ? entries.get(index) : null; }
    @Override public long getItemId(int index) { return index; }
    @Override public boolean isEnabled(int index) { return !entries.isEmpty(); }

    @Override public View getView(int index, View reusable, ViewGroup parent) {
        AppRouting.Entry app = getItem(index);
        if (app == null) {
            LinearLayout empty = ui.column();
            empty.setPadding(ui.dp(20), ui.dp(32), ui.dp(20), ui.dp(32));
            TextView title = ui.label(staged && emptyQuery ? "没有待应用的修改" : assigned && emptyQuery
                ? "还没有指定应用" : "没有匹配的应用", 15, TEXT, true);
            title.setGravity(Gravity.CENTER);
            ui.add(empty, title, 0);
            TextView hint = ui.label(assigned ? "在“应用”中选择一个 App，为它指定出口。"
                : "试试其他名称，或切换到“全部”查找系统组件。", 12, MUTED, false);
            hint.setGravity(Gravity.CENTER);
            ui.add(empty, hint, 10);
            return empty;
        }
        LinearLayout row;
        RoutingRow holder;
        if (reusable instanceof LinearLayout layout && reusable.getTag() instanceof RoutingRow existing) {
            row = layout;
            holder = existing;
        } else {
            row = ui.column();
            row.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
            LinearLayout card = new LinearLayout(parent.getContext());
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
            card.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                ui.outlined(SURFACE_ALT, 16, BORDER, ui.dp(1)), null));
            card.setDuplicateParentStateEnabled(true);
            FrameLayout iconBox = new FrameLayout(parent.getContext());
            iconBox.setBackground(ui.surface(SURFACE_ELEVATED, 12));
            iconBox.setClipToOutline(true);
            ImageView icon = new ImageView(parent.getContext());
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iconBox.addView(icon, new FrameLayout.LayoutParams(-1, -1));
            TextView missingIcon = ui.label("!", 18, AMBER, true);
            missingIcon.setGravity(Gravity.CENTER);
            iconBox.addView(missingIcon, new FrameLayout.LayoutParams(-1, -1));
            card.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
            LinearLayout details = ui.column();
            LinearLayout.LayoutParams detailsParams = new LinearLayout.LayoutParams(0, -2, 1);
            detailsParams.setMarginStart(ui.dp(12));
            card.addView(details, detailsParams);
            TextView name = ui.label("", 15, TEXT, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            ui.add(details, name, 0);
            TextView packageName = ui.label("", 11, MUTED, false);
            packageName.setSingleLine(true);
            packageName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            ui.add(details, packageName, 4);
            TextView policy = ui.label("", 11, MUTED, true);
            policy.setSingleLine(true);
            policy.setEllipsize(TextUtils.TruncateAt.END);
            policy.setMaxWidth(ui.dp(104));
            policy.setPadding(ui.dp(10), ui.dp(5), ui.dp(10), ui.dp(5));
            LinearLayout.LayoutParams policyParams = new LinearLayout.LayoutParams(-2, -2);
            policyParams.setMarginStart(ui.dp(8));
            card.addView(policy, policyParams);
            ImageView arrow = ui.icon(R.drawable.ic_chevron_right, 16, SUBTLE);
            LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16));
            arrowParams.setMarginStart(ui.dp(8));
            card.addView(arrow, arrowParams);
            ui.add(row, card, 0);
            holder = new RoutingRow(icon, missingIcon, name, packageName, policy);
            row.setTag(holder);
        }
        String name = app.label().isEmpty() ? app.packageName() : app.label();
        AppIconLoader.Result icon = routingIcons.get(app.packageName());
        boolean loaded = icon != null && icon.bitmap() != null;
        if (icon == null && app.installed()) routingIcons.request(app.packageName(), allowRoot);
        holder.icon().setImageBitmap(loaded ? icon.bitmap() : null);
        holder.icon().setContentDescription(name + "图标");
        holder.icon().setVisibility(loaded ? View.VISIBLE : View.GONE);
        holder.missingIcon().setVisibility(loaded ? View.GONE : View.VISIBLE);
        holder.missingIcon().setText(icon == null && app.installed() ? "…" : "!");
        holder.missingIcon().setTextColor(icon == null && app.installed() ? MUTED : AMBER);
        boolean denied = icon != null && icon.issue().equals("permission");
        holder.missingIcon().setContentDescription(loaded ? "" : icon == null && app.installed()
            ? "图标正在加载" : denied ? "图标读取无权限" : "图标未能读取");
        holder.name().setText(name);
        holder.packageName().setText(!app.installed() ? "未在应用列表中找到 · " + app.packageName()
            : denied ? "图标读取无权限 · " + app.packageName() : app.packageName());
        holder.policy().setText(app.bypassed() ? "绕过 TUN" : app.target().isEmpty() ? "跟随规则" : app.target().equals("DIRECT") ? "直连" : SubscriptionMix.targetLabel(app.target()));
        int policyColor = app.bypassed() ? AMBER : app.assigned() ? MINT : MUTED;
        int policyBg = app.bypassed() ? AMBER_SOFT : app.assigned() ? ACCENT_SOFT : SURFACE_ELEVATED;
        holder.policy().setTextColor(policyColor);
        holder.policy().setBackground(ui.surface(policyBg, 100));
        return row;
    }
}
