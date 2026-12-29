package io.minclash.app;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.IOException;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class DnsSettingsDialog {
    private final Context context;
    private final AppUi ui;
    private final LinearLayout form;

    DnsSettingsDialog(Context context) {
        this.context = context;
        ui = new AppUi(context);
        form = ui.column();
        form.setPadding(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(12));
    }

    AlertDialog show(RoutingStore.State state, boolean strictDns, boolean running, boolean rust,
                     BiConsumer<DnsSettings, Consumer<Exception>> save) {
        DnsSettings configured = state.dnsSettings();
        note("设置随当前配置保存。留空或选择「跟随当前配置」可恢复 YAML 中的值。", 0);
        if (strictDns) note("域名查询保护已开启。普通 DNS 覆盖会在关闭保护后生效。", 6);
        if (!rust && !state.bypassedApps().isEmpty()) note("已有应用绕过 TUN，当前 DNS 返回真实 IP。", 6);
        if (!state.proxyDnsTarget().isEmpty()) note("使用自定义 DNS 上游或按域名解析前，请先将「DNS 查询出口」改为跟随原配置。", 6);

        Spinner mode = choice("DNS 模式", configured.mode().ordinal(), DnsSettings.Mode.FOLLOW.label,
            DnsSettings.Mode.FAKE_IP.label, DnsSettings.Mode.REDIR_HOST.label);
        Spinner ipv6 = choice("IPv6 域名解析（AAAA）", configured.ipv6().ordinal(), DnsSettings.Choice.FOLLOW.label,
            DnsSettings.Choice.ON.label, DnsSettings.Choice.OFF.label);
        Spinner sniffing = choice("域名嗅探", configured.sniffing().ordinal(), DnsSettings.Choice.FOLLOW.label,
            DnsSettings.Choice.ON.label, DnsSettings.Choice.OFF.label);
        note("从支持的流量中识别域名，用于匹配域名分流规则。", 4);
        EditText upstreams = input("常规 DNS 上游", "https://223.5.5.5/dns-query", configured.upstreams());
        EditText nodeUpstreams = input("节点域名 DNS 上游", "tls://1.1.1.1", configured.nodeUpstreams());
        note(rust ? "每行一个地址，支持 IP、DoH、DoT、DoQ。常规、节点和按域名解析均不支持 system。"
            : "每行一个地址，支持 IP、DoH、DoT、DoQ 或 system。", 4);
        EditText policies = input("按域名选择 DNS", "+.example.com = 192.168.1.1", DnsSettings.entryText(configured.policies()));
        EditText exceptions = input("Fake-IP 例外", "+.example.com", configured.exceptions());
        note("每行一个域名，+. 匹配域名及子域名。填写后使用这份过滤列表。", 4);
        EditText hosts = input("Hosts", "nas.example.com = 192.168.1.2", DnsSettings.entryText(configured.hosts()));
        note(running ? "应用设置会短暂重连 TUN。" : "保存后在下次启动 TUN 时生效。", 12);

        ScrollView scroll = new ScrollView(context);
        scroll.addView(form);
        LinearLayout container = ui.column();
        container.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView feedback = ui.label("", 13, AppUi.AMBER, false);
        feedback.setPadding(ui.dp(20), ui.dp(6), ui.dp(20), ui.dp(6));
        feedback.setVisibility(View.GONE);
        container.addView(feedback);
        AlertDialog dialog = new AlertDialog.Builder(context)
            .setCustomTitle(BottomSheetHelper.sheetHeader(context, "DNS 高级设置", "覆盖当前配置的解析行为"))
            .setView(container)
            .setNegativeButton("取消", null).setNeutralButton("恢复默认", null).setPositiveButton("保存并应用", null).create();
        dialog.show();
        BottomSheetHelper.asBottomSheet(dialog);
        Button apply = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button reset = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        View[] inputs = {mode, ipv6, sniffing, upstreams, nodeUpstreams, policies, exceptions, hosts,
            reset, dialog.getButton(AlertDialog.BUTTON_NEGATIVE), apply};
        reset.setOnClickListener(view -> {
            for (Spinner select : List.of(mode, ipv6, sniffing)) select.setSelection(0);
            for (EditText text : List.of(upstreams, nodeUpstreams, policies, exceptions, hosts)) text.setText("");
            feedback.setVisibility(View.GONE);
            scroll.smoothScrollTo(0, 0);
        });
        apply.setOnClickListener(view -> {
            DnsSettings selected;
            try {
                selected = DnsSettings.parse(DnsSettings.Mode.values()[mode.getSelectedItemPosition()],
                    DnsSettings.Choice.values()[ipv6.getSelectedItemPosition()], DnsSettings.Choice.values()[sniffing.getSelectedItemPosition()],
                    text(upstreams), text(nodeUpstreams), text(exceptions), text(policies), text(hosts));
                if (rust) selected.checkRustResolvers();
            } catch (IOException invalid) {
                feedback.setText(invalid.getMessage());
                feedback.setVisibility(View.VISIBLE);
                return;
            }
            if (selected.equals(configured)) { dialog.dismiss(); return; }
            for (View item : inputs) item.setEnabled(false);
            BottomSheetHelper.setCancelable(dialog, false);
            feedback.setText("正在校验配置…");
            feedback.setVisibility(View.VISIBLE);
            save.accept(selected, error -> {
                if (!dialog.isShowing()) return;
                if (error == null || error instanceof RoutingStore.SelectionRestoreFailure) { dialog.dismiss(); return; }
                for (View item : inputs) item.setEnabled(true);
                BottomSheetHelper.setCancelable(dialog, true);
                feedback.setText(error.getMessage() == null ? "无法应用 DNS 设置。" : error.getMessage());
            });
        });
        return dialog;
    }

    private void note(String text, int margin) { ui.add(form, ui.label(text, 12, AppUi.MUTED, false), margin); }

    private Spinner choice(String label, int selected, String... values) {
        Spinner view = new Spinner(context);
        heading(label, view);
        view.setAdapter(ui.spinner(values));
        ui.styleSpinner(view);
        view.setSelection(selected);
        ui.add(form, view, 6);
        return view;
    }

    private EditText input(String label, String hint, List<String> values) { return input(label, hint, String.join("\n", values)); }

    private EditText input(String label, String hint, String value) {
        EditText view = new EditText(context);
        heading(label, view);
        view.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        view.setGravity(Gravity.TOP | Gravity.START);
        view.setTextSize(14);
        view.setTextColor(AppUi.TEXT);
        view.setHintTextColor(AppUi.SUBTLE);
        view.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        view.setBackground(ui.inputSurface());
        view.setMinLines(2);
        view.setMaxLines(5);
        view.setFilters(new InputFilter[] {new InputFilter.LengthFilter(16_384)});
        view.setText(value);
        view.setHint(hint);
        ui.add(form, view, 6);
        return view;
    }

    private void heading(String text, View input) {
        input.setId(View.generateViewId());
        TextView label = ui.label(text, 14, AppUi.TEXT, true);
        label.setLabelFor(input.getId());
        ui.add(form, label, 14);
    }

    private static String text(EditText view) { return view.getText().toString(); }
}
