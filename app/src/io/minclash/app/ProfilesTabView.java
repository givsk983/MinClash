package io.minclash.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** Builds and exposes the controls for the Profiles ("配置") tab. */
final class ProfilesTabView {
    final TextView subscriptionSummary;
    final TextView subscriptionBadge;
    final Button subscriptionButton;
    final Button updateButton;
    final Button cancelSubscriptionButton;
    final Button routingButton;
    final View experimentalRouting;
    final Button protectionButton;
    final Switch autoUpdateSwitch;
    final TextView autoUpdateSummary;
    final Button importButton;
    final Button localProfilesButton;
    final View configGuide;

    interface Callbacks {
        void onManageSubscriptions();
        void onUpdateCurrentSubscription();
        void onCancelSubscriptionRequest();
        void onOpenAppRouting();
        void onOpenProtection();
        void onToggleAutoUpdate(boolean enabled);
        void onImportLocalProfile();
        void onManageLocalProfiles();
    }

    ProfilesTabView(Context context, LinearLayout page, String appVersion, SharedPreferences prefs, Callbacks callbacks) {
        AppUi ui = new AppUi(context);

        // Header
        LinearLayout header = ui.row();
        TextView title = ui.title("配置", 28);
        title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(ui.pill("v" + appVersion, AppUi.MINT, AppUi.ACCENT_SOFT));
        ui.add(page, header, 0);
        ui.add(page, ui.label("订阅、分流与本地配置", 13, AppUi.MUTED, false), 5);

        // Active subscription / config card
        LinearLayout settings = ui.card(22);
        LinearLayout subHead = ui.row();
        subHead.addView(ui.iconBadge(R.drawable.ic_link, AppUi.MINT, AppUi.ACCENT_SOFT, 32, 16));
        TextView subTitle = ui.label("当前配置", 16, AppUi.TEXT, true);
        LinearLayout.LayoutParams subTitleParams = new LinearLayout.LayoutParams(0, -2, 1);
        subTitleParams.setMarginStart(ui.dp(10));
        subHead.addView(subTitle, subTitleParams);
        subscriptionBadge = ui.pill("未配置", AppUi.MUTED, AppUi.SURFACE_ALT);
        subHead.addView(subscriptionBadge);
        ui.add(settings, subHead, 0);

        subscriptionSummary = ui.label("正在读取订阅…", 13, AppUi.MUTED, false);
        ui.add(settings, subscriptionSummary, 10);

        subscriptionButton = ui.primaryButton("管理订阅");
        subscriptionButton.setOnClickListener(view -> callbacks.onManageSubscriptions());
        updateButton = ui.button("更新当前订阅");
        updateButton.setOnClickListener(view -> callbacks.onUpdateCurrentSubscription());
        LinearLayout actionRow = new LinearLayout(context);
        actionRow.addView(subscriptionButton, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams updateParams = new LinearLayout.LayoutParams(0, -2, 1);
        updateParams.setMarginStart(ui.dp(10));
        actionRow.addView(updateButton, updateParams);
        ui.add(settings, actionRow, 14);

        cancelSubscriptionButton = ui.dangerButton("取消订阅请求");
        cancelSubscriptionButton.setOnClickListener(view -> callbacks.onCancelSubscriptionRequest());
        ui.add(settings, cancelSubscriptionButton, 10);

        ui.add(settings, ui.label("订阅请求总时限 60 秒；下载期间可在此取消。切换或更新订阅时会先预览变化；运行中应用会短暂重连。",
            12, AppUi.MUTED, false), 10);
        ui.add(page, settings, 18);

        // Routing rules card
        LinearLayout routing = ui.card(22);
        LinearLayout routingHead = ui.row();
        routingHead.addView(ui.iconBadge(R.drawable.ic_routing, AppUi.MINT, AppUi.ACCENT_SOFT, 32, 16));
        TextView routingTitle = ui.label("分流规则", 16, AppUi.TEXT, true);
        LinearLayout.LayoutParams routingTitleParams = new LinearLayout.LayoutParams(0, -2, 1);
        routingTitleParams.setMarginStart(ui.dp(10));
        routingHead.addView(routingTitle, routingTitleParams);
        ui.add(routing, routingHead, 0);

        // Priority chain visual chips
        HorizontalScrollView chainScroll = new HorizontalScrollView(context);
        chainScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chain = ui.row();
        chain.addView(ui.pill("应用分流", AppUi.MINT, AppUi.ACCENT_SOFT));
        chain.addView(arrowSep(ui));
        chain.addView(ui.pill("自定义规则", AppUi.TEXT, AppUi.SURFACE_ALT));
        chain.addView(arrowSep(ui));
        chain.addView(ui.pill("订阅规则", AppUi.MUTED, AppUi.SURFACE_ALT));
        chainScroll.addView(chain);
        ui.add(routing, chainScroll, 12);

        routingButton = ui.button("管理分流规则");
        routingButton.setOnClickListener(view -> callbacks.onOpenAppRouting());
        ui.add(routing, routingButton, 14);
        ui.add(routing, ui.label("按应用、域名或 IP 自定义出口。普通分流在规则模式下生效。", 12, AppUi.MUTED, false), 8);

        LinearLayout experimental = ui.column();
        experimentalRouting = experimental;
        protectionButton = ui.button("应用防泄漏保护 · 开发中");
        protectionButton.setOnClickListener(view -> callbacks.onOpenProtection());
        ui.add(experimental, protectionButton, 12);
        ui.add(experimental, ui.label("选定应用强制代理，断线时保持阻断，优先于普通分流。", 12, AppUi.MUTED, false), 6);
        ui.add(experimental, ui.label("绕过 TUN 独立于模式，改变绕过设置会短暂重连；不能与该应用的防泄漏保护或域名查询保护同时使用。",
            12, AppUi.MUTED, false), 8);
        ui.add(routing, experimental, 0);
        ui.add(page, routing, 14);

        // Auto-update card
        LinearLayout autoUpdates = ui.card(20);
        autoUpdateSwitch = new Switch(context);
        autoUpdateSwitch.setText("每日自动更新订阅");
        ui.styleSwitch(autoUpdateSwitch);
        autoUpdateSwitch.setChecked(prefs.getBoolean(SubscriptionUpdateJob.ENABLED, false));
        autoUpdateSwitch.setOnCheckedChangeListener((button, enabled) -> callbacks.onToggleAutoUpdate(enabled));
        ui.add(autoUpdates, autoUpdateSwitch, 0);
        autoUpdateSummary = ui.label(SubscriptionUpdateJob.summary(context, prefs), 12, AppUi.MUTED, false);
        ui.add(autoUpdates, autoUpdateSummary, 6);
        ui.add(page, autoUpdates, 14);

        // Local profile card
        LinearLayout localProfile = ui.card(20);
        LinearLayout localHead = ui.row();
        localHead.addView(ui.iconBadge(R.drawable.ic_folder, AppUi.INFO, AppUi.INFO_SOFT, 32, 16));
        TextView localTitle = ui.label("本地配置", 16, AppUi.TEXT, true);
        LinearLayout.LayoutParams localTitleParams = new LinearLayout.LayoutParams(0, -2, 1);
        localTitleParams.setMarginStart(ui.dp(10));
        localHead.addView(localTitle, localTitleParams);
        ui.add(localProfile, localHead, 0);

        importButton = ui.button("导入 YAML 文件");
        importButton.setOnClickListener(view -> callbacks.onImportLocalProfile());
        ui.add(localProfile, importButton, 12);
        localProfilesButton = ui.button("管理本地配置");
        localProfilesButton.setOnClickListener(view -> callbacks.onManageLocalProfiles());
        ui.add(localProfile, localProfilesButton, 8);
        ui.add(localProfile, ui.label("导入前可预览。每份配置单独保存应用分流和自定义规则。", 12, AppUi.MUTED, false), 8);
        ui.add(page, localProfile, 14);

        // Onboarding guide card
        LinearLayout instructions = ui.card(20);
        configGuide = instructions;
        ui.add(instructions, ui.label("开始使用", 16, AppUi.TEXT, true), 0);
        addStep(ui, instructions, "01", "在设置页安装内置模块，按提示操作", 12);
        addStep(ui, instructions, "02", "导入订阅链接或本地 YAML 配置", 10);
        addStep(ui, instructions, "03", "回到概览，启动 TUN 连接", 10);
        ui.add(page, instructions, 14);
    }

    private static View arrowSep(AppUi ui) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ui.dp(12), ui.dp(12));
        params.setMargins(ui.dp(4), 0, ui.dp(4), 0);
        View arrow = ui.icon(R.drawable.ic_chevron_right, 12, AppUi.SUBTLE);
        arrow.setLayoutParams(params);
        return arrow;
    }

    private static void addStep(AppUi ui, LinearLayout parent, String number, String text, int topMargin) {
        LinearLayout row = ui.row();
        TextView badge = ui.label(number, 11, AppUi.MINT, true);
        ui.tnum(badge);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(ui.surface(AppUi.ACCENT_SOFT, 14));
        row.addView(badge, new LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)));
        TextView label = ui.label(text, 13, AppUi.MUTED, false);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0, -2, 1);
        labelParams.setMarginStart(ui.dp(10));
        row.addView(label, labelParams);
        ui.add(parent, row, topMargin);
    }
}
