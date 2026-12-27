package io.minclash.app;

import static io.minclash.app.AppUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.Consumer;

/** Grouped bottom sheet for subscription actions with direct access to update/delete operations. */
final class SubscriptionActionsSheet {
    record Callbacks(
        Runnable activateOrUpdate,
        Runnable updateLatestAndSwitch,
        Runnable refreshOnly,
        Runnable openMix,
        Runnable openYamlRules,
        Runnable openPrivateNodes,
        Runnable openAppRouting,
        Runnable showUsage,
        Runnable rename,
        Runnable delete,
        Runnable back
    ) {}

    private SubscriptionActionsSheet() {}

    static AlertDialog show(Activity activity, AppUi ui, SubscriptionCatalog.Entry entry,
                            boolean active, boolean failed, boolean canPreview,
                            Callbacks callbacks, Consumer<AlertDialog> track) {
        String subtitle = active
            ? (failed ? "当前订阅 · 上次更新失败" : "当前订阅 · 正在使用")
            : (failed ? "未启用 · 上次更新失败" : "未启用 · 可切换或单独更新");
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(12));

        AlertDialog[] holder = new AlertDialog[1];
        Runnable dismiss = () -> {
            if (holder[0] != null) holder[0].dismiss();
        };

        if (canPreview) {
            LinearLayout primaryGroup = actionGroup(ui, body, "订阅与更新", false);
            if (active) {
                addRow(ui, primaryGroup, R.drawable.ic_refresh, MINT, ACCENT_SOFT,
                    failed ? "重试更新订阅" : "更新订阅",
                    failed ? "重新下载当前订阅并比较配置变更" : "下载最新配置并应用",
                    false, () -> { dismiss.run(); callbacks.activateOrUpdate().run(); });
                primaryGroup.addView(ui.divider(56, 14));
                addRow(ui, primaryGroup, R.drawable.ic_swap, INFO, INFO_SOFT,
                    "参与混用", "与其他订阅合并节点，保留主订阅规则",
                    false, () -> { dismiss.run(); callbacks.openMix().run(); });
            } else {
                addRow(ui, primaryGroup, R.drawable.ic_check, MINT, ACCENT_SOFT,
                    "切换到此订阅", "优先使用已保存配置进行切换",
                    false, () -> { dismiss.run(); callbacks.activateOrUpdate().run(); });
                primaryGroup.addView(ui.divider(56, 14));
                addRow(ui, primaryGroup, R.drawable.ic_refresh, INFO, INFO_SOFT,
                    failed ? "重试下载并切换" : "下载最新配置并切换",
                    "强制拉取远端最新配置后应用",
                    false, () -> { dismiss.run(); callbacks.updateLatestAndSwitch().run(); });
                primaryGroup.addView(ui.divider(56, 14));
                addRow(ui, primaryGroup, R.drawable.ic_arrow_down, MUTED, SURFACE_ELEVATED,
                    "单独更新，不切换", "仅更新本地缓存与节点列表",
                    false, () -> { dismiss.run(); callbacks.refreshOnly().run(); });
            }
        }

        LinearLayout rulesGroup = actionGroup(ui, body, "规则与分流", canPreview);
        addRow(ui, rulesGroup, R.drawable.ic_routing, MINT, ACCENT_SOFT,
            "管理 YAML 规则", "编辑订阅自定义前置/后置规则",
            false, () -> { dismiss.run(); callbacks.openYamlRules().run(); });
        rulesGroup.addView(ui.divider(56, 14));
        addRow(ui, rulesGroup, R.drawable.ic_server, AMBER, AMBER_SOFT,
            "私人节点", "管理仅属于该订阅的自定义节点",
            false, () -> { dismiss.run(); callbacks.openPrivateNodes().run(); });
        rulesGroup.addView(ui.divider(56, 14));
        addRow(ui, rulesGroup, R.drawable.ic_nodes, INFO, INFO_SOFT,
            "应用分流", "按应用指定代理出口或绕过",
            false, () -> { dismiss.run(); callbacks.openAppRouting().run(); });

        LinearLayout manageGroup = actionGroup(ui, body, "信息与管理", true);
        addRow(ui, manageGroup, R.drawable.ic_traffic, MINT, ACCENT_SOFT,
            "流量与有效期", "查看额度消耗和到期时间",
            false, () -> { dismiss.run(); callbacks.showUsage().run(); });
        manageGroup.addView(ui.divider(56, 14));
        addRow(ui, manageGroup, R.drawable.ic_tune, MUTED, SURFACE_ELEVATED,
            "重命名", "修改本地显示的订阅名称",
            false, () -> { dismiss.run(); callbacks.rename().run(); });

        if (!active) {
            LinearLayout dangerGroup = ui.column();
            dangerGroup.setBackground(ui.outlined(RED_SOFT, 16, AppUi.tone(0xFF4C1D28, 0xFFFECDD3), ui.dp(1)));
            dangerGroup.setClipToOutline(true);
            ui.add(body, dangerGroup, 14);
            addRow(ui, dangerGroup, R.drawable.ic_close, RED, AppUi.tone(0xFF3E1822, 0xFFFFE4E6),
                "删除订阅", "移除该订阅及其私人节点和个人规则",
                true, () -> { dismiss.run(); callbacks.delete().run(); });
        }

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body);

        AlertDialog dialog = new AlertDialog.Builder(activity)
            .setCustomTitle(BottomSheetHelper.sheetHeader(activity, entry.name(), subtitle))
            .setView(scroll)
            .setNegativeButton("返回", (d, which) -> callbacks.back().run())
            .show();
        holder[0] = dialog;
        track.accept(dialog);
        BottomSheetHelper.asBottomSheet(dialog);
        return dialog;
    }

    private static LinearLayout actionGroup(AppUi ui, LinearLayout parent, String title, boolean spacingTop) {
        TextView heading = ui.sectionTitle(title);
        heading.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        ui.add(parent, heading, spacingTop ? 14 : 2);
        LinearLayout group = ui.column();
        group.setBackground(ui.outlined(SURFACE_ALT, 16, BORDER, AppUi.isLightMode() ? 0 : ui.dp(1)));
        group.setClipToOutline(true);
        ui.add(parent, group, 6);
        return group;
    }

    private static void addRow(AppUi ui, LinearLayout group, int iconRes, int tint, int badgeBg,
                               String label, String detail, boolean danger, Runnable onClick) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(54));
        row.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(new RippleDrawable(
            ColorStateList.valueOf(danger ? 0x24FB7185 : RIPPLE), null, null));
        row.addView(ui.iconBadge(iconRes, tint, badgeBg, 32, 16));

        LinearLayout texts = ui.column();
        TextView titleView = ui.line(14, danger ? RED : TEXT, true);
        titleView.setText(label);
        ui.add(texts, titleView, 0);
        if (detail != null && !detail.isEmpty()) {
            TextView detailView = ui.line(11, danger ? AppUi.tone(0xFFFDA4AF, 0xFFBE123C) : MUTED, false);
            detailView.setText(detail);
            ui.add(texts, detailView, 3);
        }
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, -2, 1);
        textParams.setMarginStart(ui.dp(12));
        row.addView(texts, textParams);

        row.addView(ui.icon(R.drawable.ic_chevron_right, 16, danger ? RED : SUBTLE));
        row.setOnClickListener(view -> {
            AppHaptics.tick(view);
            onClick.run();
        });
        group.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }
}
