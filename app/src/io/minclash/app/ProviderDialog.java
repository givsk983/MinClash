package io.minclash.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

final class ProviderDialog {
    private record Section(MihomoProviders.Kind kind, List<MihomoProviders.Provider> providers, boolean failed) {}
    private record Snapshot(String profileDigest, List<Section> sections) {}

    private final Activity activity;
    private final Executor worker;
    private final AppUi ui;
    private final LinearLayout content;
    private final TextView status;
    private final AlertDialog dialog;
    private final Button refresh;
    private final List<Button> rowButtons = new ArrayList<>();
    private final DateTimeFormatter timeFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault());
    private Snapshot snapshot;

    ProviderDialog(Activity activity, Executor worker) {
        this.activity = activity;
        this.worker = worker;
        ui = new AppUi(activity);
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(12));
        status = ui.label("", 13, AppUi.MUTED, false);
        ui.add(body, status, 0);
        content = ui.column();
        ui.add(body, content, 6);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(body);
        dialog = new AlertDialog.Builder(activity)
            .setCustomTitle(BottomSheetHelper.sheetHeader(activity, "规则集与节点提供者", "查看和更新当前配置的提供者"))
            .setView(scroll)
            .setNegativeButton("关闭", null).setPositiveButton("重新读取", null).create();
        dialog.show();
        BottomSheetHelper.asBottomSheet(dialog);
        refresh = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        refresh.setOnClickListener(view -> load(null));
        load(null);
    }

    AlertDialog dialog() { return dialog; }

    private void load(MihomoProviders.Provider updating) {
        String expected = snapshot == null ? "" : snapshot.profileDigest();
        refresh.setVisibility(View.GONE);
        rowButtons.forEach(button -> button.setEnabled(false));
        status.setVisibility(View.VISIBLE);
        status.setText(updating == null ? "正在读取内核状态…" : "正在更新「" + updating.name() + "」…");
        worker.execute(() -> {
            try {
                if (updating != null) {
                    RoutingMutations.run(activity, () -> {
                        if (!expected.equals(profileDigest())) {
                            throw new IOException("当前配置已切换，请刷新状态后重试。");
                        }
                        Controller.updateProvider(updating);
                        return null;
                    });
                }
                Snapshot loaded = readSnapshot();
                activity.runOnUiThread(() -> finish(loaded, updating == null ? "" : "已更新「" + updating.name() + "」。"));
            } catch (Exception error) {
                String message = error instanceof IOException && error.getMessage() != null ? error.getMessage()
                    : "无法读取提供者状态，请确认 TUN 正在运行后重试。";
                activity.runOnUiThread(() -> finish(null, updating == null ? message : "更新失败。" + message));
            }
        });
    }

    private static String profileDigest() throws Exception { return Module.profileDigest(Module.readProfile()); }

    private static Snapshot readSnapshot() throws Exception {
        String digest = profileDigest();
        List<Section> sections = new ArrayList<>();
        for (MihomoProviders.Kind kind : MihomoProviders.Kind.values()) {
            try { sections.add(new Section(kind, Controller.providers(kind), false)); }
            catch (Exception error) { sections.add(new Section(kind, List.of(), true)); }
        }
        if (!digest.equals(profileDigest())) throw new IOException("读取期间配置已切换，请刷新状态。");
        return new Snapshot(digest, sections);
    }

    private void finish(Snapshot loaded, String message) {
        if (activity.isDestroyed() || !dialog.isShowing()) return;
        refresh.setVisibility(loaded == null || loaded.sections().stream().anyMatch(Section::failed)
            ? View.VISIBLE : View.GONE);
        rowButtons.forEach(button -> button.setEnabled(true));
        if (loaded != null) {
            snapshot = loaded;
            rowButtons.clear();
            content.removeAllViews();
            for (Section section : loaded.sections()) render(section);
        }
        status.setText(message);
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void render(Section section) {
        ui.add(content, ui.sectionTitle(section.kind().label), 14);
        if (section.providers().isEmpty()) {
            String empty = section.failed() ? "读取失败，请确认 TUN 状态后刷新。" : "当前配置没有" + section.kind().label + "。";
            ui.add(content, ui.label(empty, 13, AppUi.MUTED, false), 6);
            return;
        }
        for (MihomoProviders.Provider provider : section.providers()) {
            LinearLayout card = ui.column();
            card.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
            card.setBackground(ui.surface(AppUi.SURFACE_ALT, 14));
            ui.add(card, ui.label(provider.name(), 14, AppUi.TEXT, true), 0);
            String count = provider.count() < 0 ? "数量未知" : provider.count() + " " + provider.kind().unit;
            String time = provider.updatedAt() == null ? "暂无更新时间" : "更新于 " + timeFormat.format(provider.updatedAt());
            TextView meta = ui.label(provider.sourceLabel() + " · " + count + "\n" + time, 12, AppUi.MUTED, false);
            ui.tnum(meta);
            ui.add(card, meta, 4);
            if (provider.canUpdate()) {
                Button update = ui.button("更新此项");
                update.setMinHeight(ui.dp(40));
                update.setMinimumHeight(ui.dp(40));
                update.setTextSize(12);
                update.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(AppUi.RIPPLE),
                    ui.surface(AppUi.CARD, 12), null));
                update.setContentDescription("更新" + provider.kind().label + "「" + provider.name() + "」");
                update.setOnClickListener(view -> load(provider));
                rowButtons.add(update);
                ui.add(card, update, 10);
            }
            ui.add(content, card, 8);
        }
    }
}
