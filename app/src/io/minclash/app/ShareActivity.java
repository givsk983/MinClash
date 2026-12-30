package io.minclash.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/** Independent sharing. The module serves the clients whether or not this page exists. */
public final class ShareActivity extends ThemedActivity {
    private static final long POLL_MS = 2500, GROUPS_MS = 15000;
    private static final int PICK_FILE = 1;
    private static final ExecutorService WORKER = ShareProfile.WORKER;

    private interface Work { void run(Context context) throws Exception; }
    /** Returns what to tell the user. */
    private interface Task { String run(Context context) throws Exception; }
    /** Everything on the page. An equal one is not drawn again. */
    private record Page(boolean installed, boolean enabled, ShareStatus share, ShareProfile.Copy copy, boolean automatic,
                        List<Controller.Group> groups, boolean groupsFailed) {}

    private static final class Model {
        volatile Page page;
        String busy = "", error = "";
        boolean reading, visible;
        volatile long groupsRead;
        ShareActivity activity;
        final Handler main = new Handler(Looper.getMainLooper());
        final Runnable poll = () -> { if (activity != null) activity.refresh(false); };
        void render() { if (activity != null && !activity.isFinishing()) activity.render(); }
    }

    private Model model;
    private AppUi ui;
    private LinearLayout content;
    private ScrollView scroll;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        model = getLastNonConfigurationInstance() instanceof Model old ? old : new Model();
        model.activity = this;
        ui = new AppUi(this);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setBackgroundColor(AppUi.BG);
        ThemedActivity.applyEdgeToEdge(scroll, 0, 0, 0, 0, true);
        content = ui.column();
        content.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(28));
        scroll.addView(content);
        setContentView(scroll);
        render();
    }

    @Override public Object onRetainNonConfigurationInstance() { return model; }

    @Override public void onResume() {
        super.onResume();
        model.visible = true;
        refresh(true);
    }

    @Override public void onPause() {
        model.visible = false;
        model.main.removeCallbacks(model.poll);
        super.onPause();
    }

    @Override public void onDestroy() {
        if (model.activity == this) model.activity = null;
        super.onDestroy();
    }

    private void refresh(boolean groups) {
        final Model m = model;
        m.main.removeCallbacks(m.poll);
        if (groups) m.groupsRead = 0;
        // A running change reads the state itself when it ends.
        if (m.reading || !m.busy.isEmpty()) return;
        m.reading = true;
        final Context context = getApplicationContext();
        WORKER.execute(() -> {
            Page next = null;
            String failure = "";
            try { next = read(context, m); }
            catch (Exception error) { failure = message(error); }
            final Page page = next;
            final String problem = failure;
            m.main.post(() -> {
                m.reading = false;
                boolean changed = page != null ? !page.equals(m.page) || m.error.startsWith("读取失败") : !problem.isEmpty();
                if (page != null) {
                    m.page = page;
                    if (m.error.startsWith("读取失败")) m.error = "";
                } else m.error = "读取失败：" + problem;
                if (changed) m.render();
                schedule(m);
            });
        });
    }

    private static void schedule(Model m) {
        m.main.removeCallbacks(m.poll);
        if (m.visible && m.activity != null) m.main.postDelayed(m.poll, POLL_MS);
    }

    private static Page read(Context context, Model m) throws Exception {
        Module.Status status = Module.status();
        Page old = m.page;
        ShareStatus share = status.share;
        List<Controller.Group> groups = List.of();
        boolean failed = false;
        if (share.active() && !share.core().isEmpty()) {
            long now = SystemClock.elapsedRealtime();
            boolean known = old != null && !old.groups().isEmpty() && old.share().core().equals(share.core());
            if (known && now - m.groupsRead < GROUPS_MS && m.groupsRead > 0) groups = old.groups();
            else try {
                groups = List.copyOf(ShareProfile.groups());
                m.groupsRead = now;
            } catch (Exception unavailable) {
                // The core may just have been replaced. The next poll tries again.
                groups = known ? old.groups() : List.of();
                failed = !known;
            }
        }
        return new Page(status.installed(), status.enabled, share, ShareProfile.current(context), ShareProfile.automatic(context), groups, failed);
    }

    private void change(String busy, String done, Work work) {
        change(busy, context -> { work.run(context); return done; });
    }

    private void change(String busy, Task task) {
        final Model m = model;
        if (!m.busy.isEmpty()) return;
        m.busy = busy;
        m.error = "";
        render();
        final Context context = getApplicationContext();
        WORKER.execute(() -> {
            String failure = "", success = "";
            Page next = null;
            try { success = task.run(context); }
            catch (Exception error) { failure = message(error); }
            RuntimeStatusCache.invalidate(context);
            m.groupsRead = 0;
            try { next = read(context, m); }
            catch (Exception error) { if (failure.isEmpty()) failure = "读取失败：" + message(error); }
            final Page page = next;
            final String problem = failure, done = success;
            m.main.post(() -> {
                m.busy = "";
                m.error = problem;
                if (page != null) m.page = page;
                // A lasting line would move the page under the finger.
                if (problem.isEmpty()) Toast.makeText(context, done, Toast.LENGTH_SHORT).show();
                m.render();
                schedule(m);
            });
        });
    }

    private static String message(Exception error) {
        return error.getMessage() == null ? "操作未完成，请检查模块状态后重试。" : error.getMessage();
    }

    private void note(LinearLayout parent, String text, int top) {
        ui.add(parent, ui.label(text, 12, AppUi.MUTED, false), top);
    }

    private void warning(String text) {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        box.setBackground(ui.surface(AppUi.AMBER_SOFT, 14));
        ui.add(box, ui.label(text, 13, AppUi.AMBER, false), 0);
        ui.add(content, box, 12);
    }

    private void toggle(LinearLayout parent, String title, boolean value, boolean usable, java.util.function.Consumer<Boolean> changed, int top) {
        Switch view = new Switch(this);
        view.setText(title);
        ui.styleSwitch(view);
        view.setChecked(value);
        view.setEnabled(usable && model.busy.isEmpty());
        view.setOnCheckedChangeListener((button, on) -> changed.accept(on));
        ui.add(parent, view, top);
    }

    private void render() {
        int y = scroll.getScrollY();
        content.removeAllViews();
        ui.add(content, ui.topBar("独立网络共享", "热点设备用自己的配置和节点", this::onBackPressed), 0);
        if (!model.error.isEmpty()) warning(model.error);
        Page page = model.page;
        if (page == null) {
            if (model.error.isEmpty()) ui.add(content, ui.label("正在读取…", 13, AppUi.MUTED, false), 16);
            else {
                Button retry = ui.button("重新读取");
                retry.setOnClickListener(v -> refresh(true));
                ui.add(content, retry, 14);
            }
            return;
        }
        if (!page.installed() || !page.enabled() || !page.share().available()) {
            LinearLayout card = ui.card(20);
            ui.add(card, ui.label("暂时无法使用", 16, AppUi.TEXT, true), 0);
            note(card, !page.installed() ? "请先在「设置 → 内核与模块」安装模块。"
                : !page.enabled() ? "模块已禁用。请先在 Root 管理器中启用 MinClash。"
                : "当前运行组件不支持独立网络共享，请在「设置 → 内核与模块」更新。", 8);
            ui.add(content, card, 16);
            return;
        }
        ShareStatus share = page.share();
        renderSwitch(share);
        renderProfile(page);
        renderGuard(share);
        // Last of the cards. A profile can have dozens of groups.
        if (share.enabled()) renderNodes(page);
        ui.add(content, ui.label("开启期间，系统的热点硬件加速会关闭，热点设备的最高网速可能降低，手机耗电略增。关闭后恢复原设置。\n\n"
            + "不能与「个人热点共享代理」、应用防泄漏或严格 DNS 同时使用。手机的应用分流不影响热点设备。", 12, AppUi.MUTED, false), 16);
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    private void renderSwitch(ShareStatus share) {
        LinearLayout card = ui.card(20);
        toggle(card, "独立网络共享", share.enabled(), share.enabled() || share.profile(), on -> change(
            on ? "正在开启…" : "正在关闭…", on ? "已开启。" : "已关闭，热点设备恢复直接联网。",
            context -> {
                Module.run(on ? Module.Command.SHARE_ON : Module.Command.SHARE_OFF, null);
                if (on) ShareUpdateJob.check(context);
            }), 0);
        int color = switch (share.tone()) {
            case GOOD -> AppUi.MINT;
            case WAITING -> AppUi.INFO;
            case PROBLEM -> AppUi.AMBER;
            case NEUTRAL -> AppUi.MUTED;
        };
        boolean busy = !model.busy.isEmpty();
        ui.add(card, ui.label(busy ? model.busy : share.title(), 15, busy ? AppUi.INFO : color, true), 10);
        note(card, share.detail(), 5);
        ui.add(content, card, 16);
    }

    private void renderProfile(Page page) {
        LinearLayout card = ui.card(20);
        ShareProfile.Copy copy = page.copy();
        boolean present = page.share().profile();
        ui.add(card, ui.label("热点设备使用的配置", 12, AppUi.MUTED, false), 0);
        ui.add(card, ui.label(!present ? "尚未选择" : copy == null ? "已有配置（不是从此处选择的）" : copy.name(), 16, AppUi.TEXT, true), 5);
        note(card, !present ? "从已保存的订阅或本地配置中选一份，或导入一个 YAML 文件。都不会改变手机当前的配置。"
            : copy == null ? "可以更换为已保存的配置，或导入 YAML 文件。" : origin(copy), 6);
        if (present && copy != null && !copy.failure().isEmpty())
            ui.add(card, ui.label("自动更新失败 · " + when(copy.failedAt()) + "\n" + copy.failure() + "。热点设备仍使用原内容。",
                12, AppUi.AMBER, false), 8);
        LinearLayout actions = new LinearLayout(this);
        Button choose = present ? ui.button("更换配置") : ui.primaryButton("选择配置");
        choose.setEnabled(model.busy.isEmpty());
        choose.setOnClickListener(v -> chooseProfile());
        actions.addView(choose, new LinearLayout.LayoutParams(0, -2, 1));
        boolean file = copy != null && copy.kind() == ShareProfile.Kind.FILE;
        if (present && copy != null && !file) {
            Button again = ui.button(copy.subscription() ? "立即更新" : "重新复制");
            again.setEnabled(model.busy.isEmpty());
            again.setOnClickListener(v -> {
                if (copy.subscription()) updateNow();
                else use(new ShareProfile.Choice(copy.kind(), copy.identity(), copy.name(), false));
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            params.setMarginStart(ui.dp(10));
            actions.addView(again, params);
        }
        ui.add(card, actions, 12);
        Button pick = ui.button(present && file ? "重新导入 YAML 文件" : "导入 YAML 文件");
        pick.setEnabled(model.busy.isEmpty());
        pick.setOnClickListener(v -> pickFile());
        ui.add(card, pick, 10);
        if (present && copy != null && copy.subscription()) {
            toggle(card, "自动更新订阅", page.automatic(), true, on -> change("正在保存…",
                on ? "已开启自动更新。" : "已关闭自动更新。", context -> {
                    ShareProfile.setAutomatic(context, on);
                    if (on) ShareUpdateJob.check(context);
                }), 12);
            note(card, "共享开启时约每天检查一次，手机更新同一份订阅后也会同步。有新内容时，热点设备会断网几秒。", 6);
        }
        ui.add(content, card, 14);
    }

    private static String when(long time) { return DateFormat.format("MM-dd HH:mm", time).toString(); }

    private static String origin(ShareProfile.Copy copy) {
        return switch (copy.kind()) {
            case SUBSCRIPTION -> "更新于 " + when(copy.time())
                + (copy.checked() - copy.time() > 60_000 ? "，" + when(copy.checked()) + " 检查时没有新内容" : "") + "。";
            case LOCAL -> "复制于 " + when(copy.time()) + "。原配置修改后，点「重新复制」。";
            case FILE -> "导入于 " + when(copy.time()) + "，只给热点设备使用。文件修改后需要重新导入。";
        };
    }

    private void renderNodes(Page page) {
        LinearLayout card = ui.card(20);
        ui.add(card, ui.label("热点设备使用的节点", 12, AppUi.MUTED, false), 0);
        if (page.groups().isEmpty()) {
            note(card, page.groupsFailed() ? "暂时无法读取节点，正在重试。"
                : page.share().active() ? "这份配置没有可切换的代理组。"
                : "热点开始使用独立配置后，可在这里切换节点。选择会一直保留。", 6);
        }
        for (Controller.Group group : page.groups()) {
            LinearLayout row = ui.row();
            row.setMinimumHeight(ui.dp(50));
            LinearLayout texts = ui.column();
            ui.add(texts, ui.label(SubscriptionMix.label(group.name()), 14, AppUi.TEXT, true), 0);
            ui.add(texts, ui.label(group.current().isEmpty() ? "尚未选择" : Controller.outletLabel(group.current()), 12, AppUi.MUTED, false), 3);
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
            if (group.automatic()) {
                TextView pill = ui.pill("自动", AppUi.MUTED, AppUi.SURFACE_ALT);
                row.addView(pill);
            } else {
                ImageView arrow = ui.icon(R.drawable.ic_chevron_right, 16, AppUi.SUBTLE);
                row.addView(arrow, new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)));
                row.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE), null, ui.surface(0xFFFFFFFF, 12)));
                row.setFocusable(true);
                row.setEnabled(model.busy.isEmpty());
                row.setOnClickListener(v -> chooseNode(group));
            }
            row.setGravity(Gravity.CENTER_VERTICAL);
            ui.add(card, row, 4);
        }
        ui.add(content, card, 14);
    }

    private void renderGuard(ShareStatus share) {
        LinearLayout card = ui.card(20);
        toggle(card, "共享中断时阻止直连", share.blocking(), true, on -> {
            if (on) guard(true);
            else {
                AlertDialog dialog = trackDialog(new AlertDialog.Builder(this).setTitle("关闭阻断？")
                    .setMessage("共享中断或切换配置期间，热点设备可能不经过代理直接联网，暴露真实地址和域名查询。")
                    .setNegativeButton("取消", (d, w) -> render()).setPositiveButton("关闭", (d, w) -> guard(false))
                    .setOnCancelListener(d -> render()).show());
                BottomSheetHelper.styleAlert(dialog);
            }
        }, 0);
        note(card, share.guardSummary(), 6);
        ui.add(content, card, 14);
    }

    private void guard(boolean on) {
        change("正在保存…", on ? "已开启阻断。" : "已关闭阻断。",
            context -> Module.run(on ? Module.Command.SHARE_GUARD_ON : Module.Command.SHARE_GUARD_OFF, null));
    }

    private String interruption() {
        return model.page != null && model.page.share().enabled() && !model.page.share().core().isEmpty()
            ? "校验通过后，热点设备会断网几秒。" : "";
    }

    private void updateNow() {
        change("正在下载并校验订阅…" + interruption(), context -> ShareProfile.updateNow(context)
            ? "热点设备的订阅已更新。" : "订阅没有新内容。");
    }

    private void pickFile() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), PICK_FILE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILE || result != RESULT_OK || data == null || data.getData() == null) return;
        change("正在校验并导入文件…" + interruption(),
            context -> "热点设备将使用「" + ShareProfile.importFile(context, data.getData()) + "」。");
    }

    private void use(ShareProfile.Choice choice) {
        change("正在校验并复制「" + choice.name() + "」…" + interruption(),
            "热点设备将使用「" + choice.name() + "」。", context -> ShareProfile.copy(context, choice));
    }

    private void chooseProfile() {
        final Model m = model;
        final Context context = getApplicationContext();
        WORKER.execute(() -> {
            try {
                List<ShareProfile.Choice> choices = ShareProfile.choices(context);
                m.main.post(() -> { if (m.activity != null && !m.activity.isFinishing()) m.activity.showProfiles(choices); });
            } catch (Exception error) {
                m.main.post(() -> { m.error = "无法读取配置列表：" + message(error); m.render(); });
            }
        });
    }

    private void showProfiles(List<ShareProfile.Choice> choices) {
        if (choices.isEmpty()) {
            AlertDialog empty = trackDialog(new AlertDialog.Builder(this)
                .setMessage("还没有已保存的配置。可以先在配置页添加订阅，或在本页导入 YAML 文件。").setPositiveButton("知道了", null).show());
            BottomSheetHelper.styleAlert(empty);
            return;
        }
        ShareProfile.Copy copy = model.page == null ? null : model.page.copy();
        String[] names = new String[choices.size()];
        int current = -1;
        for (int i = 0; i < names.length; i++) {
            names[i] = choices.get(i).name() + (choices.get(i).phone() ? "（手机正在使用）" : "");
            if (choices.get(i).same(copy)) current = i;
        }
        AlertDialog dialog = trackDialog(new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "选择配置", "复制一份给热点设备使用，不改变手机当前的配置"))
            .setSingleChoiceItems(names, current, (d, which) -> { d.dismiss(); use(choices.get(which)); })
            .setNegativeButton("取消", null).show());
        ui.styleList(dialog);
        BottomSheetHelper.asBottomSheet(dialog);
    }

    private void chooseNode(Controller.Group group) {
        List<String> nodes = new ArrayList<>(group.options());
        String[] labels = nodes.stream().map(Controller::outletLabel).toArray(String[]::new);
        OutletPickerDialog.show(this, ui, SubscriptionMix.label(group.name()), nodes, labels, nodes.indexOf(group.current()), -1, null,
            index -> change("正在切换节点…", "已切换到「" + labels[index] + "」，对新连接生效。",
                context -> ShareProfile.select(group.name(), nodes.get(index))), this::trackDialog);
    }
}
