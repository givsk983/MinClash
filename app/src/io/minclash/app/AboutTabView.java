package io.minclash.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Builds and exposes the controls for the About ("关于") tab. */
final class AboutTabView {
    final ImageView aboutLogo;
    final TextView coreSpecPill;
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

    AboutTabView(Context context, LinearLayout page, String appVersion, int launcherDrawable, String coreLabel, Callbacks callbacks) {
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
        specScroll.setHorizontalFadingEdgeEnabled(true);
        specScroll.setFadingEdgeLength(ui.dp(14));
        specScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout specs = ui.row();
        coreSpecPill = ui.pill(coreLabel, AppUi.TEXT, AppUi.SURFACE_ALT);
        specs.addView(coreSpecPill);
        LinearLayout.LayoutParams midSpec = new LinearLayout.LayoutParams(-2, -2);
        midSpec.setMarginStart(ui.dp(6));
        specs.addView(ui.pill("ARM64 · API 28+", AppUi.MUTED, AppUi.SURFACE_ALT), midSpec);

        View sep = new View(context);
        sep.setBackgroundColor(AppUi.BORDER);
        LinearLayout.LayoutParams sepParams = new LinearLayout.LayoutParams(Math.max(1, ui.dp(1)), ui.dp(12));
        sepParams.setMarginStart(ui.dp(8));
        sepParams.setMarginEnd(ui.dp(2));
        specs.addView(sep, sepParams);

        addCreditPill(specs, context, ui, R.drawable.ic_credit_meow, AppUi.MINT,
            "meow-rs", "https://github.com/meow-rs/meow-rs", callbacks);
        addCreditPill(specs, context, ui, R.drawable.ic_module, AppUi.INFO,
            "Mihomo", "https://github.com/MetaCubeX/mihomo", callbacks);
        addCreditPill(specs, context, ui, R.drawable.ic_credit_snake, AppUi.AMBER,
            "SnakeYAML", "https://bitbucket.org/snakeyaml/snakeyaml", callbacks);
        addCreditPill(specs, context, ui, R.drawable.ic_credit_codex, AppUi.MUTED,
            "Codex", null, callbacks);
        addCreditPill(specs, context, ui, R.drawable.ic_credit_antigravity, AppUi.INFO,
            "Antigravity", null, callbacks);

        specScroll.addView(specs);
        ui.add(identity, specScroll, 14);
        ui.add(identity, ui.label("KernelSU、APatch、Magisk 与 SKRoot 独立模式", 12, AppUi.MUTED, false), 8);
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
            new int[] {AppUi.SUBTLE, AppUi.INFO_ON}));
        checkAppUpdateButton.setOnClickListener(view -> {
            AppHaptics.confirm(view);
            callbacks.onCheckAppUpdate();
        });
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
        addTrailingIcon(context, ui, channel, "打开 Telegram 频道", R.drawable.ic_external, AppUi.ACCENT_ON);
        channel.setOnClickListener(view -> {
            AppHaptics.tick(view);
            callbacks.onOpenLink("https://t.me/mbazhuan");
        });
        ui.add(channelCard, channel, 14);
        ui.add(page, channelCard, 14);

        // Open Source Card
        LinearLayout links = ui.card(20);
        ui.add(links, ui.label("开源项目", 16, AppUi.TEXT, true), 0);
        ui.add(links, ui.label("givsk983 / MinClash · 源码与问题反馈", 12, AppUi.MUTED, false), 6);
        Button repository = ui.button("GitHub 仓库");
        addTrailingIcon(context, ui, repository, "GitHub 仓库", R.drawable.ic_external, AppUi.TEXT);
        repository.setOnClickListener(view -> {
            AppHaptics.tick(view);
            callbacks.onOpenLink("https://github.com/givsk983/MinClash");
        });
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
        refreshButton.setOnClickListener(view -> {
            AppHaptics.tick(view);
            callbacks.onRefreshEnvironment();
        });
        logsButton = ui.button("内核日志");
        logsButton.setOnClickListener(view -> {
            AppHaptics.tick(view);
            callbacks.onOpenLogs();
        });
        ui.add(diagnostics, pair(ui, refreshButton, logsButton), 14);

        diagnosticsButton = ui.button("生成诊断报告");
        diagnosticsButton.setOnClickListener(view -> {
            AppHaptics.tick(view);
            callbacks.onRunDiagnostics();
        });
        repairDnsButton = ui.button("修复本机 DNS");
        repairDnsButton.setOnClickListener(view -> {
            AppHaptics.tick(view);
            callbacks.onRepairDns();
        });
        ui.add(diagnostics, pair(ui, diagnosticsButton, repairDnsButton), 10);
        ui.add(page, diagnostics, 14);
    }

    private static void addCreditPill(LinearLayout parent, Context context, AppUi ui, int iconRes, int iconTint,
                                      String label, String url, Callbacks callbacks) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMarginStart(ui.dp(6));
        parent.addView(creditPill(context, ui, iconRes, iconTint, label, url, callbacks), params);
    }

    private static LinearLayout creditPill(Context context, AppUi ui, int iconRes, int iconTint,
                                           String label, String url, Callbacks callbacks) {
        LinearLayout pill = ui.row();
        pill.setGravity(Gravity.CENTER_VERTICAL);
        if (url != null) {
            pill.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE),
                ui.surface(AppUi.SURFACE_ALT, 100), null));
            pill.setClickable(true);
            pill.setFocusable(true);
            pill.setContentDescription("致敬 " + label + "，打开项目主页");
            pill.setOnClickListener(view -> {
                AppHaptics.tick(view);
                callbacks.onOpenLink(url);
            });
        } else {
            pill.setBackground(ui.surface(AppUi.SURFACE_ALT, 100));
            pill.setContentDescription("致敬 " + label);
        }
        pill.setPadding(ui.dp(7), ui.dp(4), ui.dp(9), ui.dp(4));

        ImageView icon = ui.icon(iconRes, 13, iconTint);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(ui.dp(13), ui.dp(13));
        iconParams.setMarginEnd(ui.dp(4));
        pill.addView(icon, iconParams);

        TextView text = ui.line(11, AppUi.TEXT, true);
        text.setText(label);
        pill.addView(text);
        return pill;
    }

    private static LinearLayout pair(AppUi ui, Button first, Button second) {
        LinearLayout row = new LinearLayout(first.getContext());
        row.addView(first, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams secondParams = new LinearLayout.LayoutParams(0, -2, 1);
        secondParams.setMarginStart(ui.dp(10));
        row.addView(second, secondParams);
        return row;
    }

    private static void addTrailingIcon(Context context, AppUi ui, Button button, String label, int resId, int tint) {
        Drawable icon = context.getDrawable(resId);
        if (icon == null) return;
        icon = icon.mutate();
        int size = ui.dp(16);
        icon.setBounds(0, 0, size, size);
        icon.setTint(tint);
        SpannableString text = new SpannableString(label + "\u00A0\u00A0\uFFFC");
        text.setSpan(new CenteredImageSpan(icon), text.length() - 1, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setText(text);
        button.setContentDescription(label);
    }

    private static final class CenteredImageSpan extends ImageSpan {
        CenteredImageSpan(Drawable drawable) { super(drawable); }

        @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
                                   float x, int top, int y, int bottom, Paint paint) {
            Drawable drawable = getDrawable();
            Paint.FontMetricsInt fm = paint.getFontMetricsInt();
            int transY = y + (fm.ascent + fm.descent - drawable.getBounds().height()) / 2;
            canvas.save();
            canvas.translate(x, transY);
            drawable.draw(canvas);
            canvas.restore();
        }
    }
}
