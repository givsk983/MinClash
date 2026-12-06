package io.minclash.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Builds and exposes the controls for the About ("关于") tab. */
final class AboutTabView {
    final ImageView aboutLogo;
    final Button checkAppUpdateButton;
    final Button refreshButton;
    final Button logsButton;
    final Button diagnosticsButton;
    final Button repairDnsButton;

    interface Callbacks {
        void onCheckAppUpdate();
        void onOpenLink(String url);
        void onRefreshEnvironment();
        void onOpenLogs();
        void onRunDiagnostics();
        void onRepairDns();
    }

    AboutTabView(Context context, LinearLayout page, String appVersion, int launcherDrawable, Callbacks callbacks) {
        AppUi ui = new AppUi(context);

        LinearLayout header = ui.row();
        TextView title = ui.title("关于", 28);
        title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(ui.pill("v" + appVersion, AppUi.MINT, AppUi.ACCENT_SOFT));
        ui.add(page, header, 0);
        ui.add(page, ui.label("软件信息与项目动态", 13, AppUi.MUTED, false), 5);

        // Brand Identity Hero Card
        LinearLayout identity = ui.card(22);
        LinearLayout identityRow = ui.row();
        aboutLogo = new ImageView(context);
        aboutLogo.setBackground(ui.surface(AppUi.SURFACE_ALT, 16));
        aboutLogo.setClipToOutline(true);
        aboutLogo.setImageResource(launcherDrawable);
        aboutLogo.setContentDescription("MinClash 图标");
        identityRow.addView(aboutLogo, new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));

        LinearLayout identityText = ui.column();
        ui.add(identityText, ui.title("MinClash", 22), 0);
        ui.add(identityText, ui.label("版本 " + appVersion + " · Android Root TUN", 12, AppUi.MUTED, false), 4);
        LinearLayout.LayoutParams identityTextParams = new LinearLayout.LayoutParams(0, -2, 1);
        identityTextParams.setMarginStart(ui.dp(14));
        identityRow.addView(identityText, identityTextParams);
        ui.add(identity, identityRow, 0);

        HorizontalScrollView specScroll = new HorizontalScrollView(context);
        specScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout specs = ui.row();
        specs.addView(ui.pill("Mihomo 内核", AppUi.TEXT, AppUi.SURFACE_ALT));
        LinearLayout.LayoutParams midSpec = new LinearLayout.LayoutParams(-2, -2);
        midSpec.setMarginStart(ui.dp(6));
        specs.addView(ui.pill("ARM64 · API 28+", AppUi.MUTED, AppUi.SURFACE_ALT), midSpec);
        LinearLayout.LayoutParams endSpec = new LinearLayout.LayoutParams(-2, -2);
        endSpec.setMarginStart(ui.dp(6));
        specs.addView(ui.pill("KernelSU / APatch / Magisk", AppUi.MUTED, AppUi.SURFACE_ALT), endSpec);
        specScroll.addView(specs);
        ui.add(identity, specScroll, 14);
        ui.add(page, identity, 18);

        // App Update Card
        LinearLayout appUpdates = ui.column();
        appUpdates.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18));
        appUpdates.setBackground(ui.outlined(AppUi.INFO_SOFT, 22, AppUi.tone(0xFF244369, 0xFFBFDBFE), ui.dp(1)));
        ui.styleCardElevation(appUpdates);
        ui.add(appUpdates, ui.label("应用更新", 17, AppUi.TEXT, true), 0);
        ui.add(appUpdates, ui.label("检查新版本，在 App 内下载并安装。", 12, AppUi.MUTED, false), 6);
        checkAppUpdateButton = ui.primaryButton("检查更新");
        StateListDrawable updateStates = new StateListDrawable();
        updateStates.addState(new int[] {-android.R.attr.state_enabled}, ui.surface(AppUi.SURFACE_ALT, 14));
        updateStates.addState(new int[] {}, ui.surface(AppUi.INFO, 14));
        checkAppUpdateButton.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x24000000), updateStates, null));
        checkAppUpdateButton.setTextColor(new ColorStateList(
            new int[][] {{-android.R.attr.state_enabled}, {}},
            new int[] {AppUi.SUBTLE, 0xFFFFFFFF}));
        checkAppUpdateButton.setOnClickListener(view -> callbacks.onCheckAppUpdate());
        ui.add(appUpdates, checkAppUpdateButton, 14);
        ui.add(page, appUpdates, 14);

        // Telegram Channel Card
        LinearLayout channelCard = ui.column();
        channelCard.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18));
        GradientDrawable channelBackground = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[] {AppUi.tone(0xFF132C24, 0xFFE7F8F0), AppUi.CARD});
        channelBackground.setCornerRadius(ui.dp(22));
        channelBackground.setStroke(ui.dp(1), AppUi.tone(0xFF214A3D, 0xFFBBE8D3));
        channelCard.setBackground(channelBackground);
        ui.styleCardElevation(channelCard);
        LinearLayout channelTop = ui.row();
        channelTop.addView(ui.pill("项目频道", AppUi.MINT, AppUi.ACCENT_SOFT));
        ui.add(channelCard, channelTop, 0);
        ui.add(channelCard, ui.title("Telegram · @mbazhuan", 20), 10);
        ui.add(channelCard, ui.label("关注版本发布与项目动态", 13, AppUi.MUTED, false), 6);
        Button channel = ui.primaryButton("打开 Telegram 频道");
        addTrailingIcon(context, ui, channel, R.drawable.ic_external, AppUi.ACCENT_ON);
        channel.setOnClickListener(view -> callbacks.onOpenLink("https://t.me/mbazhuan"));
        ui.add(channelCard, channel, 14);
        ui.add(page, channelCard, 14);

        // Open Source Card
        LinearLayout links = ui.card(20);
        ui.add(links, ui.label("开源项目", 16, AppUi.TEXT, true), 0);
        ui.add(links, ui.label("givsk983 / MinClash · 源码与问题反馈", 12, AppUi.MUTED, false), 6);
        Button repository = ui.button("GitHub 仓库");
        addTrailingIcon(context, ui, repository, R.drawable.ic_external, AppUi.TEXT);
        repository.setOnClickListener(view -> callbacks.onOpenLink("https://github.com/givsk983/MinClash"));
        ui.add(links, repository, 12);
        ui.add(page, links, 14);

        // Diagnostics Card (2x2 action grid)
        LinearLayout diagnostics = ui.card(22);
        LinearLayout diagHead = ui.row();
        diagHead.addView(ui.iconBadge(R.drawable.ic_speed, AppUi.MINT, AppUi.ACCENT_SOFT, 32, 16));
        TextView diagTitle = ui.label("诊断与维护", 16, AppUi.TEXT, true);
        LinearLayout.LayoutParams diagTitleParams = new LinearLayout.LayoutParams(0, -2, 1);
        diagTitleParams.setMarginStart(ui.dp(10));
        diagHead.addView(diagTitle, diagTitleParams);
        ui.add(diagnostics, diagHead, 0);
        ui.add(diagnostics, ui.label("检查 TUN 路由、代理出口与 HTTPS。分享版仅包含必要版本、探测结果和固定故障码。",
            12, AppUi.MUTED, false), 8);

        refreshButton = ui.button("检测环境");
        refreshButton.setOnClickListener(view -> callbacks.onRefreshEnvironment());
        logsButton = ui.button("内核日志");
        logsButton.setOnClickListener(view -> callbacks.onOpenLogs());
        ui.add(diagnostics, pair(ui, refreshButton, logsButton), 14);

        diagnosticsButton = ui.button("生成诊断报告");
        diagnosticsButton.setOnClickListener(view -> callbacks.onRunDiagnostics());
        repairDnsButton = ui.button("修复本机 DNS");
        repairDnsButton.setOnClickListener(view -> callbacks.onRepairDns());
        ui.add(diagnostics, pair(ui, diagnosticsButton, repairDnsButton), 10);
        ui.add(page, diagnostics, 14);
    }

    private static LinearLayout pair(AppUi ui, Button first, Button second) {
        LinearLayout row = new LinearLayout(first.getContext());
        row.addView(first, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams secondParams = new LinearLayout.LayoutParams(0, -2, 1);
        secondParams.setMarginStart(ui.dp(10));
        row.addView(second, secondParams);
        return row;
    }

    private static void addTrailingIcon(Context context, AppUi ui, Button button, int resId, int tint) {
        Drawable icon = context.getDrawable(resId);
        if (icon == null) return;
        icon = icon.mutate();
        int size = ui.dp(16);
        icon.setBounds(0, 0, size, size);
        icon.setTint(tint);
        button.setCompoundDrawablesRelative(null, null, icon, null);
        button.setCompoundDrawablePadding(ui.dp(8));
    }
}
