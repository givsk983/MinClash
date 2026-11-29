package io.minclash.app;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.function.Consumer;

final class TunSettingsDialog {
    interface Save { void run(TunSettings settings, boolean nextStart, Consumer<Exception> complete); }

    static AlertDialog show(Context context, TunSettings configured, TunSettings active, boolean running,
                            Save save) {
        AppUi ui = new AppUi(context);
        LinearLayout form = ui.column();
        form.setPadding(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(12));
        String current = active != null ? "当前生效 · " + active.summary()
            : running ? "暂时无法读取生效值" : "TUN 已停止";
        ui.add(form, ui.label(current + "\n已保存 · " + configured.summary(), 13, AppUi.MUTED, false), 0);

        Spinner stack = new Spinner(context);
        int stackId = View.generateViewId();
        stack.setId(stackId);
        TextView stackLabel = ui.label("协议栈", 15, AppUi.TEXT, true);
        stackLabel.setLabelFor(stackId);
        ui.add(form, stackLabel, 12);
        ArrayAdapter<String> stacks = new ArrayAdapter<>(context, android.R.layout.simple_spinner_item,
            new String[] {"mips（默认）", "mixed（试用）", "system（试用）", "gvisor（试用）"});
        stacks.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        stack.setAdapter(stacks);
        stack.setMinimumHeight(ui.dp(44));
        stack.setSelection(TunSettings.STACKS.indexOf(configured.stack()));
        ui.add(form, stack, 0);
        ui.add(form, ui.label("TUN 运行时可试用其他协议栈。重连后会检查路由和内核报告的配置，启动失败时尝试恢复原配置。",
            12, AppUi.MUTED, false), 4);

        EditText mtu = new EditText(context);
        mtu.setId(View.generateViewId());
        mtu.setSingleLine();
        mtu.setInputType(InputType.TYPE_CLASS_NUMBER);
        mtu.setFilters(new InputFilter[] {new InputFilter.LengthFilter(4)});
        mtu.setText(Integer.toString(configured.mtu()));
        TextView mtuLabel = ui.label("MTU", 15, AppUi.TEXT, true);
        mtuLabel.setLabelFor(mtu.getId());
        ui.add(form, mtuLabel, 14);
        ui.add(form, mtu, 0);
        LinearLayout presets = new LinearLayout(context);
        for (int value : new int[] {1500, 1400, 1280}) {
            Button preset = ui.button(Integer.toString(value));
            preset.setContentDescription("MTU " + value);
            preset.setOnClickListener(view -> { mtu.setText(Integer.toString(value)); mtu.setError(null); });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            params.setMargins(ui.dp(3), 0, ui.dp(3), 0);
            presets.addView(preset, params);
        }
        ui.add(form, presets, 4);
        CheckBox nextStart = new CheckBox(context);
        nextStart.setText("下次启动 TUN 时应用");
        nextStart.setTextColor(AppUi.TEXT);
        nextStart.setVisibility(running ? View.VISIBLE : View.GONE);
        ui.add(form, nextStart, 8);
        TextView feedback = ui.label("", 13, AppUi.MUTED, false);
        feedback.setVisibility(View.GONE);
        ui.add(form, feedback, 8);
        TextView timing = ui.label(running ? "立即应用会重连 TUN，当前连接可能中断。" : "保存后在下次启动 TUN 时生效。",
            12, AppUi.MUTED, false);
        ui.add(form, timing, 8);

        ScrollView scroll = new ScrollView(context);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(context).setTitle("TUN 高级设置").setView(scroll)
            .setNeutralButton("恢复默认", null).setNegativeButton("取消", null)
            .setPositiveButton(running ? "保存并重连" : "保存", null).create();
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        Button apply = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button reset = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        nextStart.setOnCheckedChangeListener((view, checked) -> {
            apply.setText(checked ? "保存" : "保存并重连");
            timing.setText(checked ? "当前会话继续使用生效值。首次试用其他协议栈需要立即重连。"
                : "立即应用会重连 TUN，当前连接可能中断。");
        });
        reset.setOnClickListener(view -> {
            stack.setSelection(0);
            mtu.setText(Integer.toString(TunSettings.DEFAULT.mtu()));
            mtu.setError(null);
            feedback.setVisibility(View.GONE);
        });
        apply.setOnClickListener(view -> {
            TunSettings selected;
            try {
                int value = Integer.parseInt(mtu.getText().toString());
                selected = new TunSettings(TunSettings.STACKS.get(stack.getSelectedItemPosition()), value);
            } catch (IllegalArgumentException error) {
                mtu.setError("请输入 " + TunSettings.MIN_MTU + " 到 " + TunSettings.MAX_MTU + " 之间的整数。");
                return;
            }
            boolean deferred = !running || nextStart.isChecked();
            if (selected.equals(configured) && (deferred || active == null || active.equals(selected))) {
                dialog.dismiss();
                return;
            }
            apply.setEnabled(false);
            reset.setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            dialog.setCancelable(false);
            stack.setEnabled(false);
            mtu.setEnabled(false);
            nextStart.setEnabled(false);
            presets.setVisibility(View.GONE);
            feedback.setText(deferred ? "正在校验并保存…" : "正在重连并检查 TUN…");
            feedback.setVisibility(View.VISIBLE);
            save.run(selected, deferred, error -> {
                if (!dialog.isShowing()) return;
                if (error == null || error instanceof RoutingStore.SelectionRestoreFailure) { dialog.dismiss(); return; }
                apply.setEnabled(true);
                reset.setEnabled(true);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                dialog.setCancelable(true);
                stack.setEnabled(true);
                mtu.setEnabled(true);
                nextStart.setEnabled(true);
                presets.setVisibility(View.VISIBLE);
                feedback.setText(error.getMessage() == null ? "无法应用 TUN 设置。" : error.getMessage());
            });
        });
        return dialog;
    }

    private TunSettingsDialog() {}
}
