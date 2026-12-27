package io.minclash.app;

import android.app.AlertDialog;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Live-only view. Snapshots and application labels never leave this Activity. */
public final class ConnectionsActivity extends ThemedActivity {
    private record AppName(String label, String name, String packageName) {}
    private record Row(ConnectionSnapshot.Entry connection, AppName app) {
        String key() { return connection.id().isEmpty() ? connection.host() + connection.process() + connection.started() : connection.id(); }
    }
    private record Card(ImageView icon, ImageView placeholder, TextView app, TextView host, TextView route, TextView flow, TextView protocol) {}
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ConnectionRefresh refresh = new ConnectionRefresh();
    private final Runnable poll = () -> refresh();
    private final Map<String, AppName> appNames = new HashMap<>();
    private final List<Row> all = new ArrayList<>(), shown = new ArrayList<>();
    private boolean visible, automatic = true, stale, notReady;
    private Boolean lastAutomaticBg;
    private long updatedAt;
    private int filterVersion;
    private int selectedField;
    private final TextView[] fieldChips = new TextView[4];
    private AppUi ui;
    private AppIconLoader appIcons;
    private ConnectionSnapshot snapshot;
    private TextView status, count, uploaded, downloaded, matches, empty;
    private Button refreshButton, identifyButton, automaticButton;
    private EditText search;
    private ListView list;
    private BaseAdapter adapter;
    private AlertDialog details;

    private static final String[] FIELD_LABELS = {"全部", "应用", "目标", "出口"};
    private static final String[] FIELD_HINTS = {
        "搜索应用、域名或出口", "应用名称、包名或 UID", "目标域名或 IP", "代理组或节点名称"
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new AppUi(this);
        appIcons = new AppIconLoader(this);
        LinearLayout root = ui.column();
        root.setBackgroundColor(AppUi.BG);
        ThemedActivity.applyEdgeToEdge(root, 18, 12, 18, 10, true);

        ui.add(root, ui.topBar("连接管理", "当前会话 · 不保存历史", this::finish), 0);

        LinearLayout statistics = ui.card(20);
        LinearLayout stats = new LinearLayout(this);
        stats.setBaselineAligned(false);
        count = metric(stats, "活动连接", 22, AppUi.MINT, false);
        uploaded = metric(stats, "会话上传", 16, AppUi.AMBER, true);
        downloaded = metric(stats, "会话下载", 16, AppUi.TEXT, true);
        statistics.addView(stats);
        ui.add(root, statistics, 14);

        LinearLayout controls = new LinearLayout(this);
        refreshButton = ui.button("刷新");
        refreshButton.setOnClickListener(view -> {
            AppHaptics.tick(view);
            refresh();
        });
        automaticButton = ui.button("自动刷新");
        automaticButton.setOnClickListener(view -> {
            AppHaptics.tick(view);
            automatic = !automatic;
            main.removeCallbacks(poll);
            renderControls();
            if (automatic) refresh(); else updateStatus();
        });
        identifyButton = ui.button("识别应用");
        identifyButton.setOnClickListener(view -> {
            AppHaptics.tick(view);
            identify();
        });
        for (Button button : new Button[] {automaticButton, identifyButton, refreshButton}) {
            button.setTextSize(12);
            button.setMinHeight(ui.dp(42));
            button.setMinimumHeight(ui.dp(42));
            button.setPadding(ui.dp(6), 0, ui.dp(6), 0);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (controls.getChildCount() > 0) params.setMarginStart(ui.dp(8));
            controls.addView(button, params);
        }
        ui.add(root, controls, 10);

        LinearLayout chips = ui.row();
        for (int i = 0; i < FIELD_LABELS.length; i++) {
            int idx = i;
            TextView chip = ui.line(12, AppUi.MUTED, false);
            chip.setText(FIELD_LABELS[i]);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(ui.dp(48));
            chip.setPadding(ui.dp(8), 0, ui.dp(8), 0);
            chip.setFocusable(true);
            chip.setOnClickListener(view -> {
                if (idx != selectedField) AppHaptics.tick(view);
                selectField(idx, true);
            });
            fieldChips[i] = chip;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) params.setMarginStart(ui.dp(8));
            chips.addView(chip, params);
        }
        ui.add(root, chips, 4);

        AppUi.SearchBar searchBar = ui.searchBar(FIELD_HINTS[0]);
        search = searchBar.input();
        ui.add(root, searchBar.container(), 4);

        status = ui.label("正在读取连接…", 11, AppUi.MUTED, false);
        status.setPadding(0, ui.dp(8), 0, ui.dp(4));
        status.setOnClickListener(view -> refresh());
        root.addView(status);
        matches = ui.label("", 11, AppUi.SUBTLE, false);
        ui.tnum(matches);
        ui.add(root, matches, 0);

        android.widget.FrameLayout body = new android.widget.FrameLayout(this);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, 0, 1);
        bodyParams.topMargin = ui.dp(8);
        root.addView(body, bodyParams);
        list = new ListView(this);
        list.setDivider(new ColorDrawable(android.graphics.Color.TRANSPARENT));
        list.setDividerHeight(ui.dp(8));
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, ui.dp(8));
        adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public Row getItem(int index) { return shown.get(index); }
            @Override public long getItemId(int index) { return index; }
            @Override public View getView(int index, View reusable, ViewGroup parent) {
                LinearLayout row;
                Card card;
                if (reusable instanceof LinearLayout old && old.getTag() instanceof Card existing) {
                    row = old;
                    card = existing;
                } else {
                    row = ui.card(16);
                    row.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE),
                        ui.overviewCardSurface(), null));
                    row.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
                    LinearLayout name = ui.row();
                    FrameLayout iconBox = new FrameLayout(ConnectionsActivity.this);
                    iconBox.setBackground(ui.surface(AppUi.SURFACE_ALT, 7));
                    iconBox.setClipToOutline(true);
                    ImageView placeholder = ui.icon(R.drawable.ic_connections, 13, AppUi.SUBTLE);
                    iconBox.addView(placeholder, new FrameLayout.LayoutParams(ui.dp(13), ui.dp(13), Gravity.CENTER));
                    ImageView icon = new ImageView(ConnectionsActivity.this);
                    icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    icon.setVisibility(View.GONE);
                    iconBox.addView(icon, new FrameLayout.LayoutParams(-1, -1));
                    LinearLayout.LayoutParams iconBoxParams = new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24));
                    iconBoxParams.setMarginEnd(ui.dp(8));
                    name.addView(iconBox, iconBoxParams);
                    TextView app = ui.line(12, AppUi.MINT, true);
                    name.addView(app, new LinearLayout.LayoutParams(0, -2, 1));
                    TextView protocol = ui.pill("", AppUi.MUTED, AppUi.SURFACE_ALT);
                    LinearLayout.LayoutParams protoParams = new LinearLayout.LayoutParams(-2, -2);
                    protoParams.setMarginStart(ui.dp(8));
                    name.addView(protocol, protoParams);
                    row.addView(name);
                    TextView host = ui.line(15, AppUi.TEXT, true);
                    ui.add(row, host, 8);
                    TextView route = ui.line(12, AppUi.MUTED, false);
                    ui.add(row, route, 5);
                    TextView flow = ui.line(11, AppUi.SUBTLE, false);
                    ui.tnum(flow);
                    ui.add(row, flow, 8);
                    card = new Card(icon, placeholder, app, host, route, flow, protocol);
                    row.setTag(card);
                }
                Row item = getItem(index);
                card.icon().setTag(item.app().packageName());
                applyIcon(row);
                card.app().setText(item.app().label());
                card.host().setText(item.connection().host());
                card.route().setText("出口 · " + item.connection().route());
                card.protocol().setText(item.connection().network());
                card.flow().setText("↑ " + SubscriptionUsage.bytes(item.connection().upload())
                    + "    ↓ " + SubscriptionUsage.bytes(item.connection().download()));
                row.setOnClickListener(view -> showDetails(item));
                return row;
            }
        };
        list.setAdapter(adapter);
        body.addView(list, new android.widget.FrameLayout.LayoutParams(-1, -1));
        empty = ui.label("正在读取连接…", 14, AppUi.MUTED, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(12));
        body.addView(empty, new android.widget.FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);
        root.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
            boolean compact = b - t - view.getPaddingTop() - view.getPaddingBottom() < ui.dp(390);
            if ((statistics.getVisibility() == View.GONE) != compact) statistics.setVisibility(compact ? View.GONE : View.VISIBLE);
        });
        setContentView(root);
        if (saved != null) {
            automatic = saved.getBoolean("automatic", true);
            selectField(Math.max(0, Math.min(3, saved.getInt("field"))), false);
            search.setText(saved.getString("query", ""));
        } else {
            selectField(0, false);
        }
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { filter(false); }
            @Override public void afterTextChanged(Editable value) {}
        });
        renderControls();
    }

    private void selectField(int index, boolean refilter) {
        selectedField = index;
        for (int i = 0; i < fieldChips.length; i++) {
            boolean active = i == selectedField;
            fieldChips[i].setTextColor(active ? AppUi.MINT : AppUi.MUTED);
            fieldChips[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
            fieldChips[i].setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE),
                new InsetDrawable(active
                    ? ui.outlined(AppUi.ACCENT_SOFT, 100, AppUi.MINT, ui.dp(1))
                    : ui.surface(AppUi.SURFACE_ALT, 100), 0, ui.dp(6), 0, ui.dp(6)),
                new InsetDrawable(ui.surface(0xFFFFFFFF, 100), 0, ui.dp(6), 0, ui.dp(6))));
            fieldChips[i].setPadding(ui.dp(8), 0, ui.dp(8), 0);
        }
        search.setHint(FIELD_HINTS[selectedField]);
        if (refilter) filter(false);
    }

    private TextView metric(LinearLayout parent, String title, int size, int color, boolean marginStart) {
        LinearLayout part = ui.column();
        part.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        part.setBackground(ui.surface(AppUi.SURFACE_ALT, 14));
        part.addView(ui.label(title, 11, AppUi.MUTED, false));
        TextView value = ui.line(size, color, true);
        ui.tnum(value);
        value.setText("—");
        ui.add(part, value, 5);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (marginStart) params.setMarginStart(ui.dp(8));
        parent.addView(part, params);
        return value;
    }

    @Override protected void onSaveInstanceState(Bundle saved) {
        saved.putInt("field", selectedField);
        saved.putString("query", search.getText().toString());
        saved.putBoolean("automatic", automatic);
        super.onSaveInstanceState(saved);
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        appIcons.observe(this::refreshVisibleIcons);
        refreshVisibleIcons();
        refresh();
    }
    @Override protected void onPause() {
        visible = false;
        main.removeCallbacks(poll);
        appIcons.stopObserving();
        super.onPause();
    }
    @Override protected void onStop() {
        appIcons.stopObserving();
        super.onStop();
    }
    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        reader.shutdownNow();
        if (details != null) details.dismiss();
        appIcons.close();
        super.onDestroy();
    }

    private void applyIcon(View row) {
        if (row == null || !(row.getTag() instanceof Card card)) return;
        String pkg = card.icon().getTag() instanceof String value ? value : "";
        AppIconLoader.Result result = pkg.isEmpty() ? null : appIcons.get(pkg);
        if (result == null && !pkg.isEmpty()) appIcons.request(pkg, false);
        boolean loaded = result != null && result.bitmap() != null;
        if (loaded) {
            card.icon().setImageBitmap(result.bitmap());
            card.icon().setVisibility(View.VISIBLE);
            card.placeholder().setVisibility(View.GONE);
        } else {
            card.icon().setImageBitmap(null);
            card.icon().setVisibility(View.GONE);
            card.placeholder().setVisibility(View.VISIBLE);
        }
    }

    private void refreshVisibleIcons() {
        if (isDestroyed() || list == null) return;
        for (int i = 0; i < list.getChildCount(); i++) applyIcon(list.getChildAt(i));
    }

    private void refresh() {
        main.removeCallbacks(poll);
        if (!visible || !refresh.beginRead()) return;
        int revision = refresh.revision();
        renderControls();
        reader.execute(() -> {
            try {
                Module.Status state = Module.status();
                if (!state.running() || !state.control) { main.post(() -> complete(revision, null, null, true)); return; }
                ConnectionSnapshot fresh = ConnectionSnapshot.parse(Controller.connections());
                List<ConnectionSnapshot.Entry> ordered = new ArrayList<>(fresh.entries());
                ordered.sort(Comparator.comparing(ConnectionSnapshot.Entry::started).reversed().thenComparing(ConnectionSnapshot.Entry::id).thenComparing(ConnectionSnapshot.Entry::host));
                List<Row> rows = new ArrayList<>();
                for (ConnectionSnapshot.Entry entry : ordered) rows.add(new Row(entry, application(entry)));
                main.post(() -> complete(revision, fresh, rows, false));
            } catch (Exception unavailable) { main.post(() -> complete(revision, null, null, false)); }
        });
    }

    private void complete(int revision, ConnectionSnapshot fresh, List<Row> rows, boolean stopped) {
        if (isDestroyed()) return;
        ConnectionRefresh.Finished result = refresh.finishRead(revision);
        if (result.publish()) {
            notReady = stopped;
            if (fresh != null) { snapshot = fresh; updatedAt = System.currentTimeMillis(); stale = false; all.clear(); all.addAll(rows); }
            else { stale = true; if (stopped) { snapshot = null; all.clear(); updatedAt = 0; } }
            filter(true);
            updateStatus();
        }
        renderControls();
        if (result.followUp() && visible) refresh(); else schedulePoll();
    }

    private void schedulePoll() {
        main.removeCallbacks(poll);
        if (visible && automatic && !refresh.reading() && !refresh.changing() && (details == null || !details.isShowing())) main.postDelayed(poll, 4000);
    }

    private void renderControls() {
        refreshButton.setVisibility(automatic && !stale && !notReady ? View.GONE : View.VISIBLE);
        refreshButton.setEnabled(!refresh.changing());
        refreshButton.setText(refresh.reading() ? "刷新中…" : "刷新");
        identifyButton.setEnabled(!refresh.changing());
        automaticButton.setEnabled(!refresh.changing());
        if (!Boolean.valueOf(automatic).equals(lastAutomaticBg)) {
            lastAutomaticBg = automatic;
            automaticButton.setText(automatic ? "自动刷新" : "已暂停");
            automaticButton.setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE),
                automatic ? ui.outlined(AppUi.ACCENT_SOFT, 14, AppUi.MINT, ui.dp(1)) : ui.surface(AppUi.SURFACE_ALT, 14), null));
            automaticButton.setTextColor(automatic ? AppUi.MINT : AppUi.MUTED);
        }
    }

    private void updateStatus() {
        if (snapshot == null && !stale && !notReady) { status.setText("正在读取连接…"); return; }
        String time = updatedAt == 0 ? "" : java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM).format(new java.util.Date(updatedAt));
        status.setTextColor(stale ? AppUi.AMBER : AppUi.MUTED);
        status.setText(notReady ? "TUN 尚未就绪，连接后点此重试。" : stale
            ? updatedAt == 0 ? "读取失败，请检查 Root 授权和内核状态，点此重试。" : "刷新失败 · 显示 " + time + " 的上次快照，点此重试。"
            : time + " 更新 · " + (automatic ? "每 4 秒刷新" : "已暂停自动刷新"));
    }

    private void filter(boolean preservePosition) {
        int first = list.getFirstVisiblePosition();
        String anchor = preservePosition && first >= 0 && first < shown.size() ? shown.get(first).key() : null;
        int top = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
        String query = search.getText().toString();
        shown.clear();
        int matched = 0;
        for (Row row : all) if (row.connection().matches(query, selectedField, row.app().label() + " " + row.app().name())) { if (++matched <= 300) shown.add(row); }
        adapter.notifyDataSetChanged();
        count.setText(snapshot == null ? "—" : String.valueOf(snapshot.total()));
        uploaded.setText(snapshot == null ? "—" : SubscriptionUsage.bytes(snapshot.upload()));
        downloaded.setText(snapshot == null ? "—" : SubscriptionUsage.bytes(snapshot.download()));
        matches.setText(snapshot == null ? "" : "匹配 " + matched + " 条 · 显示 " + shown.size() + " 条" + (snapshot.total() > 5000 ? " · 仅处理前 5000 条" : ""));
        empty.setText(snapshot == null ? notReady ? "尚未连接\n启动 TUN 后可查看活动连接" : stale ? "暂时无法读取\n点“刷新”重新尝试" : "正在读取连接…"
            : all.isEmpty() ? "暂无活动连接\n让应用产生流量后再查看" : "没有匹配的连接\n试试更换筛选条件或清空搜索");
        int version = ++filterVersion;
        if (anchor != null) for (int i = 0; i < shown.size(); i++) if (shown.get(i).key().equals(anchor)) {
            int position = i;
            list.post(() -> { if (filterVersion == version) list.setSelectionFromTop(position, top); });
            return;
        }
        if (!preservePosition) list.setSelection(0);
    }

    private AppName application(ConnectionSnapshot.Entry entry) {
        String key = entry.uid() + ":" + entry.process();
        if (appNames.containsKey(key)) return appNames.get(key);
        PackageManager packages = getPackageManager();
        String name = entry.process().split(":", 2)[0];
        AppName result;
        try {
            ApplicationInfo info;
            try { info = packages.getApplicationInfo(name, 0); }
            catch (PackageManager.NameNotFoundException missing) {
                String[] owners = entry.uid() > 0 ? packages.getPackagesForUid(entry.uid()) : null;
                if (owners == null || owners.length != 1) throw missing;
                name = owners[0];
                info = packages.getApplicationInfo(name, 0);
            }
            if (entry.uid() >= 0 && info.uid != entry.uid()) result = new AppName("来源未识别 · UID " + entry.uid(), entry.process(), "");
            else result = new AppName(packages.getApplicationLabel(info).toString(), name, name);
        } catch (Exception unavailable) { result = new AppName("来源未识别" + (entry.uid() >= 0 ? " · UID " + entry.uid() : ""), entry.process(), ""); }
        if (appNames.size() >= 6000) appNames.clear();
        appNames.put(key, result);
        return result;
    }

    private void track(AlertDialog dialog) {
        main.removeCallbacks(poll);
        details = dialog;
        dialog.setOnDismissListener(view -> { if (details == dialog) { details = null; schedulePoll(); } });
    }

    private void showDetails(Row row) {
        if (details != null) details.dismiss();
        TextView text = ui.monoLabel(row.connection().detail(row.app().label() + " · " + row.app().name())
            + (stale ? "\n\n这是上次快照，刷新成功后可断开连接。" : ""), 12, AppUi.TEXT);
        text.setTextIsSelectable(true);
        text.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(12));
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(text);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "连接详情", row.app().label()))
            .setView(scroll).setPositiveButton("关闭", null);
        if (!stale && !row.connection().id().isEmpty()) builder.setNegativeButton("断开连接", (dialog, which) -> {
            AlertDialog confirmDialog = new AlertDialog.Builder(this).setTitle("断开此连接？")
                .setMessage(row.connection().host() + "\n" + row.app().label() + "\n应用可能自动重新连接。")
                .setNegativeButton("取消", null).setPositiveButton("断开", (confirm, selected) -> {
                    if (stale) { refresh(); return; }
                    change(() -> Controller.closeConnection(row.connection().id()), "连接已断开或已结束。");
                }).show();
            BottomSheetHelper.styleAlert(confirmDialog);
            track(confirmDialog);
        });
        AlertDialog shown = builder.show();
        BottomSheetHelper.asBottomSheet(shown);
        track(shown);
    }

    private void identify() {
        if (details != null) details.dismiss();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("临时识别应用来源")
            .setMessage("开启后让应用重新产生流量。仅持续到本次内核运行结束，部分连接仍可能无法识别。")
            .setNegativeButton("取消", null)
            .setPositiveButton("开启", (d, which) -> change(Controller::identifyProcessesForSession, "已开启临时识别，请让应用产生流量。")).show();
        BottomSheetHelper.styleAlert(dialog);
        track(dialog);
    }

    private interface Action { void run() throws Exception; }

    private void change(Action action, String success) {
        if (!refresh.beginChange()) return;
        main.removeCallbacks(poll);
        stale = true;
        renderControls();
        status.setText("正在应用，请稍候…");
        RoutingStore.WORKER.execute(() -> {
            String message;
            try { if (!Module.status().running()) throw new java.io.IOException(); action.run(); message = success; }
            catch (Exception unavailable) { message = "操作未完成，请确认 TUN 就绪后重试。"; }
            String result = message;
            main.post(() -> {
                if (isDestroyed()) return;
                boolean readNow = refresh.finishChange();
                renderControls();
                android.widget.Toast.makeText(this, result, android.widget.Toast.LENGTH_SHORT).show();
                if (readNow) refresh();
            });
        });
    }
}
