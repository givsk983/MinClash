package io.minclash.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TrafficActivity extends ThemedActivity {
    private static final long RECENT_MS = 60_000;
    private static final DateTimeFormatter HISTORY_DATE = DateTimeFormatter.ofPattern("MM-dd");
    private static final int APP_PREVIEW_LIMIT = 8;
    private final TrafficMonitor.Observer observer = this::bind;
    private final TextView[] values = new TextView[6];
    private final TextView[] dailyValues = new TextView[DailyTraffic.DAYS];
    private final TextView[] dailyDates = new TextView[DailyTraffic.DAYS];
    private final View[] dailyBars = new View[DailyTraffic.DAYS];
    private List<DailyTraffic.Day> displayedDaily = Collections.emptyList();
    private long displayedMaxTotal = -1;
    private List<AppDailyTraffic.Day> displayedAppDaily = Collections.emptyList();
    private List<LocalDate> appDates = Collections.emptyList();
    private final Map<Integer, Owner> appOwners = new HashMap<>();
    private AppUi ui;
    private TextView status;
    private Chart chart;
    private int selectedRange;
    private final TextView[] rangeTabs = new TextView[2];
    private Spinner appRange;
    private LinearLayout appRows;
    private TextView appHistoryMessage;
    private Button allApps;
    private int appSelection;
    private boolean appTrafficSupported;
    private AppIconLoader appIcons;
    private AlertDialog appHistoryDialog;

    private record Owner(String label, String packageName, long installed) {}
    private record AppRow(int uid, String label, String packageName) {}
    private record AppRowViews(ImageView icon, TextView name, TextView amount, View bar) {}

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new AppUi(this);
        appIcons = new AppIconLoader(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(AppUi.BG);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        ThemedActivity.applyEdgeToEdge(scroll, 0, 0, 0, 0, false);

        LinearLayout body = ui.column();
        body.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(24));
        scroll.addView(body);

        ui.add(body, ui.topBar("流量统计", "实时采样与 7 天历史", this::finish), 0);

        // Trend Chart Card
        LinearLayout trend = ui.card(22);
        LinearLayout trendHeader = ui.row();
        status = ui.label("暂无实时数据", 12, AppUi.MUTED, false);
        trendHeader.addView(status, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout rangeTrack = ui.row();
        rangeTrack.setBackground(new InsetDrawable(ui.surface(AppUi.SURFACE_ALT, 12), 0, ui.dp(5), 0, ui.dp(5)));
        rangeTrack.setPadding(ui.dp(3), 0, ui.dp(3), 0);
        String[] rangeLabels = {"1 分钟", "10 分钟"};
        for (int i = 0; i < rangeLabels.length; i++) {
            int idx = i;
            TextView tab = ui.line(12, AppUi.MUTED, false);
            tab.setText(rangeLabels[i]);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(ui.dp(12), 0, ui.dp(12), 0);
            tab.setMinHeight(ui.dp(48));
            tab.setFocusable(true);
            tab.setOnClickListener(view -> {
                if (idx != selectedRange) AppHaptics.tick(view);
                selectRange(idx);
            });
            rangeTabs[i] = tab;
            rangeTrack.addView(tab, new LinearLayout.LayoutParams(-2, -2));
        }
        trendHeader.addView(rangeTrack);
        ui.add(trend, trendHeader, 0);

        LinearLayout legend = ui.row();
        legend.addView(ui.icon(R.drawable.ic_arrow_up, 13, AppUi.AMBER));
        TextView uploadLabel = ui.label("上传", 12, AppUi.AMBER, true);
        LinearLayout.LayoutParams upParams = new LinearLayout.LayoutParams(-2, -2);
        upParams.setMarginStart(ui.dp(4));
        upParams.setMarginEnd(ui.dp(14));
        legend.addView(uploadLabel, upParams);
        legend.addView(ui.icon(R.drawable.ic_arrow_down, 13, AppUi.MINT));
        TextView downLabel = ui.label("下载", 12, AppUi.MINT, true);
        LinearLayout.LayoutParams downParams = new LinearLayout.LayoutParams(-2, -2);
        downParams.setMarginStart(ui.dp(4));
        legend.addView(downLabel, downParams);
        ui.add(trend, legend, 8);

        chart = new Chart(this);
        LinearLayout.LayoutParams plot = new LinearLayout.LayoutParams(-1, ui.dp(176));
        plot.topMargin = ui.dp(10);
        trend.addView(chart, plot);
        selectRange(state != null ? Math.max(0, Math.min(1, state.getInt("traffic_range"))) : 0);
        ui.add(body, trend, 16);

        // 2x3 Bento Metrics Card
        LinearLayout statistics = ui.card(20);
        String[] names = {"上传速度", "下载速度", "累计上传", "累计下载", "活动连接", "内核内存"};
        for (int i = 0; i < names.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setBaselineAligned(false);
            addMetricTile(row, names[i], i, false);
            addMetricTile(row, names[i + 1], i + 1, true);
            ui.add(statistics, row, i == 0 ? 0 : 10);
        }
        ui.add(body, statistics, 14);
        ui.add(body, ui.label("仅统计内核流量，累计值随内核重启重置。内核内存包括被系统换出的部分。", 12, AppUi.MUTED, false), 10);

        // 7-Day & Per-App History Card
        LinearLayout history = ui.card(22);
        TextView historyTitle = ui.label("近 7 天流量", 16, AppUi.TEXT, true);
        historyTitle.setAccessibilityHeading(true);
        ui.add(history, historyTitle, 0);
        ui.add(history, ui.label("本机按日保存内核采样。跨日缺少采样或内核重启时，部分流量可能未记入。",
            12, AppUi.MUTED, false), 6);
        for (int i = 0; i < DailyTraffic.DAYS; i++) {
            LinearLayout item = ui.column();
            LinearLayout row = ui.row();
            dailyDates[i] = ui.label("—", 12, AppUi.TEXT, true);
            ui.tnum(dailyDates[i]);
            dailyValues[i] = ui.label("—", 12, AppUi.MUTED, false);
            ui.tnum(dailyValues[i]);
            dailyValues[i].setGravity(Gravity.END);
            row.addView(dailyDates[i], new LinearLayout.LayoutParams(-2, -2));
            row.addView(dailyValues[i], new LinearLayout.LayoutParams(0, -2, 1));
            ui.add(item, row, 0);

            android.widget.FrameLayout track = new android.widget.FrameLayout(this);
            track.setBackground(ui.surface(AppUi.SURFACE_ALT, 4));
            View bar = new View(this);
            bar.setBackground(ui.surface(AppUi.MINT, 4));
            track.addView(bar, new android.widget.FrameLayout.LayoutParams(0, ui.dp(4)));
            dailyBars[i] = bar;
            LinearLayout.LayoutParams trackParams = new LinearLayout.LayoutParams(-1, ui.dp(4));
            trackParams.topMargin = ui.dp(6);
            item.addView(track, trackParams);
            ui.add(history, item, 12);
        }
        addAppHistory(history, state);
        ui.add(body, history, 14);
        setContentView(scroll);
    }

    private void selectRange(int index) {
        selectedRange = index;
        for (int i = 0; i < rangeTabs.length; i++) {
            boolean active = i == selectedRange;
            rangeTabs[i].setSelected(active);
            rangeTabs[i].setTextColor(active ? AppUi.MINT : AppUi.MUTED);
            rangeTabs[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
            rangeTabs[i].setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE),
                active ? new InsetDrawable(ui.outlined(AppUi.isLightMode() ? AppUi.CARD : AppUi.ACCENT_SOFT, 9, AppUi.MINT, ui.dp(1)),
                    0, ui.dp(8), 0, ui.dp(8)) : null,
                new InsetDrawable(ui.surface(0xFFFFFFFF, 9), 0, ui.dp(8), 0, ui.dp(8))));
            rangeTabs[i].setPadding(ui.dp(12), 0, ui.dp(12), 0);
        }
        chart.setContentDescription(selectedRange == 0
            ? "最近一分钟上传和下载速度趋势，未采样时段留空"
            : "最近十分钟上传和下载速度趋势，未采样时段留空");
        chart.invalidate();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("traffic_range", selectedRange);
        state.putInt("app_traffic_range", appSelection);
        super.onSaveInstanceState(state);
    }

    private void addMetricTile(LinearLayout row, String name, int index, boolean marginStart) {
        LinearLayout tile = ui.column();
        tile.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
        tile.setBackground(ui.surface(AppUi.SURFACE_ALT, 14));
        LinearLayout top = ui.row();
        if (index == 0 || index == 1) {
            View arrow = ui.icon(index == 0 ? R.drawable.ic_arrow_up : R.drawable.ic_arrow_down,
                12, index == 0 ? AppUi.AMBER : AppUi.MINT);
            LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(ui.dp(12), ui.dp(12));
            arrowParams.setMarginEnd(ui.dp(4));
            top.addView(arrow, arrowParams);
        }
        top.addView(ui.label(name, 11, AppUi.MUTED, false));
        ui.add(tile, top, 0);
        int color = index == 0 ? AppUi.AMBER : index == 1 ? AppUi.MINT : AppUi.TEXT;
        values[index] = ui.label("—", index < 2 ? 19 : 16, color, true);
        ui.tnum(values[index]);
        ui.add(tile, values[index], 5);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (marginStart) params.setMarginStart(ui.dp(10));
        row.addView(tile, params);
    }

    @Override protected void onResume() {
        super.onResume();
        appIcons.observe(this::refreshAppIcons);
        appIcons.invalidate();
        appOwners.clear();
        if (!displayedAppDaily.isEmpty()) renderAppHistory();
        if (appHistoryDialog != null) refreshAppIcons();
        TrafficMonitor.INSTANCE.observe(this, observer, true);
    }

    @Override protected void onPause() {
        TrafficMonitor.INSTANCE.stopObserving(observer);
        appIcons.stopObserving();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (appHistoryDialog != null) appHistoryDialog.dismiss();
        appIcons.close();
        super.onDestroy();
    }

    private void bind(TrafficMonitor.Reading reading, TrafficMonitor.Rate rate) {
        if (reading == null) {
            setText(status, "暂无实时数据");
            for (TextView value : values) setText(value, "—");
        } else {
            setText(status, "未采样时段留空");
            setText(values[0], TrafficMonitor.formatRate(rate.upload()));
            setText(values[1], TrafficMonitor.formatRate(rate.download()));
            setText(values[2], SubscriptionUsage.bytes(reading.uploaded()));
            setText(values[3], SubscriptionUsage.bytes(reading.downloaded()));
            setText(values[4], reading.connections() < 0 ? "—" : String.valueOf(reading.connections()));
            setText(values[5], reading.memory() > 0 ? SubscriptionUsage.bytes(reading.memory()) : "—");
        }
        chart.invalidate();
        List<DailyTraffic.Day> recent = TrafficMonitor.INSTANCE.daily();
        long maxTotal = 1;
        for (DailyTraffic.Day day : recent) {
            if (day.totals() != null) {
                maxTotal = Math.max(maxTotal, addBytes(day.totals().upload(), day.totals().download()));
            }
        }
        boolean peakChanged = maxTotal != displayedMaxTotal;
        for (int i = 0; i < recent.size(); i++) {
            DailyTraffic.Day day = recent.get(i);
            boolean unchanged = !peakChanged && i < displayedDaily.size() && day.equals(displayedDaily.get(i));
            if (unchanged) continue;
            setText(dailyDates[i], day.date().format(HISTORY_DATE) + (i == 0 ? " 今天" : ""));
            DailyTraffic.Totals total = day.totals();
            setText(dailyValues[i], total == null ? "暂无记录"
                : "↑ " + SubscriptionUsage.bytes(total.upload()) + "   ↓ " + SubscriptionUsage.bytes(total.download()));
            long sum = total == null ? 0 : addBytes(total.upload(), total.download());
            double ratio = total == null || maxTotal == 0 ? 0 : Math.min(1.0, (double) sum / maxTotal);
            updateBar(dailyBars[i], ratio);
        }
        displayedDaily = recent;
        displayedMaxTotal = maxTotal;
        List<AppDailyTraffic.Day> recentApps = TrafficMonitor.INSTANCE.appDaily();
        boolean appSupport = TrafficMonitor.INSTANCE.supportsAppTraffic();
        if (!displayedAppDaily.equals(recentApps) || appTrafficSupported != appSupport) {
            displayedAppDaily = recentApps;
            appTrafficSupported = appSupport;
            List<LocalDate> dates = new ArrayList<>(recentApps.size());
            for (AppDailyTraffic.Day day : recentApps) dates.add(day.date());
            if (!appDates.equals(dates)) {
                appDates = dates;
                String[] choices = new String[dates.size() + 1];
                choices[0] = "近 7 天合计";
                for (int i = 0; i < dates.size(); i++) choices[i + 1] = dates.get(i).format(HISTORY_DATE) + (i == 0 ? " 今天" : "");
                appRange.setAdapter(ui.spinner(choices));
                appRange.setSelection(Math.min(appSelection, dates.size()));
            }
            renderAppHistory();
        }
    }

    private void updateBar(View bar, double ratio) {
        if (bar == null || !(bar.getParent() instanceof View track)) return;
        Runnable apply = () -> {
            int width = track.getWidth();
            if (width <= 0) return;
            int target = ratio <= 0 ? 0 : Math.max(ui.dp(4), (int) Math.round(width * ratio));
            ViewGroup.LayoutParams params = bar.getLayoutParams();
            if (params.width != target) {
                params.width = target;
                bar.setLayoutParams(params);
            }
        };
        if (track.getWidth() > 0) apply.run();
        else track.post(apply);
    }

    private void addAppHistory(LinearLayout history, Bundle state) {
        ui.add(history, ui.divider(0, 0), 18);
        TextView heading = ui.label("按应用查看流量", 15, AppUi.TEXT, true);
        heading.setAccessibilityHeading(true);
        ui.add(history, heading, 16);
        appSelection = state == null ? 0 : state.getInt("app_traffic_range");
        appRange = new Spinner(this);
        appRange.setContentDescription("应用流量日期");
        ui.styleSpinner(appRange);
        appRange.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                appSelection = position;
                renderAppHistory();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        ui.add(history, appRange, 10);
        appHistoryMessage = ui.label("正在读取应用流量", 12, AppUi.MUTED, false);
        ui.add(history, appHistoryMessage, 8);
        appRows = ui.column();
        ui.add(history, appRows, 2);
        allApps = ui.button("查看全部应用");
        allApps.setVisibility(View.GONE);
        ui.add(history, allApps, 12);
    }

    private void renderAppHistory() {
        Map<AppRow, DailyTraffic.Totals> totals = new LinkedHashMap<>();
        LocalDate selected = appSelection > 0 && appSelection <= appDates.size() ? appDates.get(appSelection - 1) : null;
        ZoneId zone = ZoneId.systemDefault();
        for (AppDailyTraffic.Day day : displayedAppDaily) {
            if (selected != null && !selected.equals(day.date())) continue;
            long dayStart = day.date().atStartOfDay(zone).toInstant().toEpochMilli();
            day.totals().forEach((uid, usage) -> {
                Owner owner = appOwners.computeIfAbsent(uid, this::trafficOwner);
                // A newly installed package may have inherited a UID used earlier that day.
                AppRow key = owner.installed() > dayStart ? new AppRow(uid, "来源未识别 · UID " + uid, "")
                    : new AppRow(uid, owner.label(), owner.packageName());
                totals.merge(key, usage, (left, right) -> new DailyTraffic.Totals(
                    addBytes(left.upload(), right.upload()), addBytes(left.download(), right.download())));
            });
        }
        var sorted = new ArrayList<>(totals.entrySet());
        sorted.sort(Comparator.<Map.Entry<AppRow, DailyTraffic.Totals>>comparingLong(
            entry -> addBytes(entry.getValue().upload(), entry.getValue().download())).reversed()
            .thenComparing(entry -> entry.getKey().label()).thenComparingInt(entry -> entry.getKey().uid()));
        Map<String, Integer> nameCounts = new HashMap<>();
        for (var entry : sorted) nameCounts.merge(entry.getKey().label(), 1, Integer::sum);
        long maxApp = sorted.isEmpty() ? 1 : Math.max(1,
            addBytes(sorted.get(0).getValue().upload(), sorted.get(0).getValue().download()));
        appRows.removeAllViews();
        setText(appHistoryMessage, sorted.isEmpty()
            ? appTrafficSupported ? "暂无应用流量记录，使用 TUN 后会逐步显示。" : "更新内置模块并重启后，可开始记录应用流量。"
            : "应用流量从启用新版模块后记录，未能确认归属的流量单独显示。");
        for (int i = 0; i < Math.min(sorted.size(), APP_PREVIEW_LIMIT); i++) {
            LinearLayout row = createAppRow();
            bindAppRow(row, sorted.get(i), nameCounts, maxApp);
            ui.add(appRows, row, 8);
        }
        boolean more = sorted.size() > APP_PREVIEW_LIMIT;
        allApps.setVisibility(more ? View.VISIBLE : View.GONE);
        allApps.setOnClickListener(more ? view -> showAllApps(sorted, nameCounts, maxApp) : null);
    }

    private LinearLayout createAppRow() {
        LinearLayout card = ui.column();
        card.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        card.setBackground(ui.surface(AppUi.SURFACE_ALT, 14));

        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(36));
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setBackground(ui.surface(AppUi.SURFACE_ELEVATED, 10));
        icon.setClipToOutline(true);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34));
        iconSize.setMarginEnd(ui.dp(10));
        row.addView(icon, iconSize);
        TextView name = ui.label("", 13, AppUi.TEXT, true);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        TextView amount = ui.label("", 11, AppUi.MUTED, false);
        ui.tnum(amount);
        amount.setPaddingRelative(ui.dp(8), 0, 0, 0);
        amount.setGravity(Gravity.END);
        row.addView(amount, new LinearLayout.LayoutParams(-2, -2));
        ui.add(card, row, 0);

        android.widget.FrameLayout track = new android.widget.FrameLayout(this);
        track.setBackground(ui.surface(AppUi.CARD, 3));
        View bar = new View(this);
        bar.setBackground(ui.surface(AppUi.MINT, 3));
        track.addView(bar, new android.widget.FrameLayout.LayoutParams(0, ui.dp(3)));
        LinearLayout.LayoutParams trackParams = new LinearLayout.LayoutParams(-1, ui.dp(3));
        trackParams.topMargin = ui.dp(8);
        card.addView(track, trackParams);
        card.setTag(new AppRowViews(icon, name, amount, bar));
        return card;
    }

    private void bindAppRow(View row, Map.Entry<AppRow, DailyTraffic.Totals> entry, Map<String, Integer> nameCounts, long maxApp) {
        AppRowViews views = (AppRowViews) row.getTag();
        views.name().setText(appRowLabel(entry.getKey(), nameCounts));
        views.amount().setText(appUsage(entry.getValue()));
        views.icon().setTag(entry.getKey().packageName());
        long sum = addBytes(entry.getValue().upload(), entry.getValue().download());
        updateBar(views.bar(), maxApp <= 0 ? 0 : Math.min(1.0, (double) sum / maxApp));
        refreshAppIcon(row);
    }

    private void refreshAppIcon(View row) {
        if (!(row.getTag() instanceof AppRowViews views)) return;
        String packageName = (String) views.icon().getTag();
        AppIconLoader.Result result = packageName.isEmpty() ? null : appIcons.get(packageName);
        if (result == null && !packageName.isEmpty()) appIcons.request(packageName, false);
        if (result != null && result.bitmap() != null) views.icon().setImageBitmap(result.bitmap());
        else views.icon().setImageResource(android.R.drawable.sym_def_app_icon);
    }

    private void refreshAppIcons() {
        for (int i = 0; i < appRows.getChildCount(); i++) refreshAppIcon(appRows.getChildAt(i));
        if (appHistoryDialog == null) return;
        ListView list = appHistoryDialog.getListView();
        if (list == null) return;
        for (int i = 0; i < list.getChildCount(); i++) refreshAppIcon(list.getChildAt(i));
    }

    private void showAllApps(List<Map.Entry<AppRow, DailyTraffic.Totals>> entries, Map<String, Integer> nameCounts, long maxApp) {
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return entries.size(); }
            @Override public Map.Entry<AppRow, DailyTraffic.Totals> getItem(int position) { return entries.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                View row = recycled;
                if (row == null) row = createAppRow();
                bindAppRow(row, getItem(position), nameCounts, maxApp);
                return row;
            }
        };
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "应用流量", "按累计流量排序"))
            .setAdapter(adapter, null).setPositiveButton("关闭", null).create();
        dialog.setOnDismissListener(closed -> {
            if (appHistoryDialog == dialog) appHistoryDialog = null;
        });
        appHistoryDialog = dialog;
        dialog.show();
        ui.styleList(dialog);
        BottomSheetHelper.asBottomSheet(dialog);
    }

    private Owner trafficOwner(int uid) {
        if (uid == AppDailyTraffic.UNKNOWN_UID) return new Owner("来源未识别", "", 0);
        PackageManager packages = getPackageManager();
        try {
            String[] names = packages.getPackagesForUid(uid);
            if (names != null && names.length > 1) return new Owner("共享 UID " + uid, "", 0);
            if (names != null && names.length == 1) {
                PackageInfo info = packages.getPackageInfo(names[0], 0);
                if (info.applicationInfo != null && info.applicationInfo.uid == uid) {
                    return new Owner(info.applicationInfo.loadLabel(packages).toString(), names[0], info.firstInstallTime);
                }
            }
        } catch (PackageManager.NameNotFoundException | SecurityException ignored) { }
        return new Owner("来源未识别 · UID " + uid, "", 0);
    }

    private static String appRowLabel(AppRow row, Map<String, Integer> nameCounts) {
        if (nameCounts.getOrDefault(row.label(), 0) < 2) return row.label();
        return row.label() + "\n" + (row.packageName().isEmpty() ? "UID " + row.uid() : row.packageName());
    }

    private static long addBytes(long left, long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    private static String appUsage(DailyTraffic.Totals usage) {
        return "↑ " + SubscriptionUsage.bytes(usage.upload()) + "   ↓ " + SubscriptionUsage.bytes(usage.download());
    }

    private static void setText(TextView view, String value) {
        if (!TextUtils.equals(view.getText(), value)) view.setText(value);
    }

    private final class Chart extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path strokePath = new Path();
        private final Path fillPath = new Path();
        private final PathEffect gridDash = new DashPathEffect(new float[] {ui.dp(4), ui.dp(4)}, 0);
        private LinearGradient downloadFill, uploadFill;

        Chart(Context context) {
            super(context);
            setContentDescription("上传和下载速度趋势");
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            float top = ui.dp(10);
            float bottom = h - ui.dp(24);
            if (bottom > top) {
                downloadFill = new LinearGradient(0, top, 0, bottom,
                    (AppUi.MINT & 0x00FFFFFF) | (0x42 << 24), AppUi.MINT & 0x00FFFFFF, Shader.TileMode.CLAMP);
                uploadFill = new LinearGradient(0, top, 0, bottom,
                    (AppUi.AMBER & 0x00FFFFFF) | (0x34 << 24), AppUi.AMBER & 0x00FFFFFF, Shader.TileMode.CLAMP);
            } else {
                downloadFill = null;
                uploadFill = null;
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            boolean wideRange = selectedRange == 1;
            long window = wideRange ? TrafficMonitor.HISTORY_MS : RECENT_MS;
            long cutoff = SystemClock.elapsedRealtime() - window;
            List<TrafficMonitor.Rate> rates = TrafficMonitor.INSTANCE.history();
            long peak = -1;
            for (TrafficMonitor.Rate rate : rates) {
                if (rate.time() >= cutoff) peak = Math.max(peak, Math.max(rate.upload(), rate.download()));
            }
            paint.setTextSize(ui.dp(11));
            paint.setFontFeatureSettings("tnum");
            paint.setColor(AppUi.MUTED);
            if (peak < 0) {
                String empty = "此时间段暂无采样";
                canvas.drawText(empty, (getWidth() - paint.measureText(empty)) / 2,
                    (getHeight() - paint.ascent() - paint.descent()) / 2, paint);
                return;
            }

            double scale = 2_048;
            while (scale < peak) scale *= 2;
            String max = TrafficMonitor.formatRate((long) scale);
            String middle = TrafficMonitor.formatRate((long) (scale / 2));
            float left = Math.max(paint.measureText(max), paint.measureText(middle)) + ui.dp(10);
            float right = getWidth() - ui.dp(6);
            if (right <= left) return;
            float top = ui.dp(10);
            float bottom = getHeight() - ui.dp(24);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, ui.dpf(1f)));
            paint.setColor(AppUi.DIVIDER);
            paint.setPathEffect(gridDash);
            for (int i = 0; i < 3; i++) {
                float y = top + (bottom - top) * i / 2;
                canvas.drawLine(left, y, right, y, paint);
            }
            paint.setPathEffect(null);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(AppUi.SUBTLE);
            float baselineOffset = -(paint.ascent() + paint.descent()) / 2;
            canvas.drawText(max, 0, top + baselineOffset, paint);
            canvas.drawText(middle, 0, (top + bottom) / 2 + baselineOffset, paint);
            canvas.drawText("0 B/s", 0, bottom + baselineOffset, paint);
            float timeBaseline = getHeight() - ui.dp(4);
            String start = wideRange ? "10 分钟前" : "1 分钟前";
            String midpoint = wideRange ? "5 分钟前" : "30 秒前";
            float midX = (left + right - paint.measureText(midpoint)) / 2;
            float endX = right - paint.measureText("现在");
            canvas.drawText(start, left, timeBaseline, paint);
            if (midX > left + paint.measureText(start) + ui.dp(4)
                && midX + paint.measureText(midpoint) + ui.dp(4) < endX) {
                canvas.drawText(midpoint, midX, timeBaseline, paint);
            }
            canvas.drawText("现在", endX, timeBaseline, paint);

            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(ui.dpf(2.2f));
            for (int series = 0; series < 2; series++) {
                boolean upload = series == 1;
                int color = upload ? AppUi.AMBER : AppUi.MINT;
                fillPaint.setStyle(Paint.Style.FILL);
                fillPaint.setShader(upload ? uploadFill : downloadFill);

                strokePath.reset();
                fillPath.reset();
                long lastTime = -1;
                float segStartX = 0;
                float lastX = 0;
                float lastY = 0;
                boolean inSegment = false;
                for (TrafficMonitor.Rate rate : rates) {
                    long value = upload ? rate.upload() : rate.download();
                    if (rate.time() < cutoff || value < 0) {
                        if (inSegment) {
                            fillPath.lineTo(lastX, bottom);
                            fillPath.lineTo(segStartX, bottom);
                            fillPath.close();
                            inSegment = false;
                        }
                        lastTime = -1;
                        continue;
                    }
                    float x = left + (right - left) * (rate.time() - cutoff) / window;
                    float y = bottom - (bottom - top) * (float) (value / scale);
                    if (lastTime >= 0 && rate.time() - lastTime < TrafficMonitor.MAX_SAMPLE_GAP_MS) {
                        strokePath.lineTo(x, y);
                        fillPath.lineTo(x, y);
                    } else {
                        if (inSegment) {
                            fillPath.lineTo(lastX, bottom);
                            fillPath.lineTo(segStartX, bottom);
                            fillPath.close();
                        }
                        strokePath.moveTo(x, y);
                        fillPath.moveTo(x, y);
                        segStartX = x;
                        inSegment = true;
                    }
                    lastX = x;
                    lastY = y;
                    lastTime = rate.time();
                }
                if (inSegment) {
                    fillPath.lineTo(lastX, bottom);
                    fillPath.lineTo(segStartX, bottom);
                    fillPath.close();
                }
                canvas.drawPath(fillPath, fillPaint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(color);
                canvas.drawPath(strokePath, paint);
                if (lastTime >= 0) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor((color & 0x00FFFFFF) | 0x33000000);
                    canvas.drawCircle(lastX, lastY, ui.dpf(5f), paint);
                    paint.setColor(color);
                    canvas.drawCircle(lastX, lastY, ui.dpf(2.6f), paint);
                }
            }
        }
    }
}
