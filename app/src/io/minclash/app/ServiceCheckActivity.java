package io.minclash.app;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.net.ssl.HttpsURLConnection;

public final class ServiceCheckActivity extends ThemedActivity {
    private record Route(Controller.Mode mode, String mainNode, int configuration, String session) {}
    private record Reading(ServiceProbe.Result result, String time) {}
    private record ServiceRow(View dot, TextView status, Button test) {}

    private static final ExecutorService CLOSER = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "service-probe-close");
        thread.setDaemon(true);
        return thread;
    });

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newFixedThreadPool(3);
    private final List<Future<?>> tasks = new ArrayList<>();
    private final Set<HttpsURLConnection> activeConnections = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Map<ServiceProbe.Site, ServiceRow> rows = new EnumMap<>(ServiceProbe.Site.class);
    private final Map<ServiceProbe.Site, Reading> results = new EnumMap<>(ServiceProbe.Site.class);
    private final Map<ServiceProbe.Site, Reading> samples = new EnumMap<>(ServiceProbe.Site.class);
    private final EnumSet<ServiceProbe.Site> pending = EnumSet.noneOf(ServiceProbe.Site.class);
    private AppUi ui;
    private TextView status;
    private Button testAll;
    private Route resultRoute;
    private volatile int generation;
    private volatile boolean testing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new AppUi(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(AppUi.BG);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        ThemedActivity.applyEdgeToEdge(scroll, 0, 0, 0, 0, false);

        LinearLayout content = ui.column();
        content.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(24));
        scroll.addView(content);

        ui.add(content, ui.topBar("封锁测试", "当前分流下的公开入口检测", this::finish), 0);

        LinearLayout panel = ui.card(20);
        status = ui.label("按当前分流测试服务的公开入口。", 14, AppUi.TEXT, true);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(panel, status, 0);
        ui.add(panel, ui.label("登录、播放和订阅资格需在对应服务内确认。", 12, AppUi.MUTED, false), 5);
        testAll = ui.primaryButton("测试全部");
        testAll.setOnClickListener(view -> {
            if (testing) {
                stop();
                status.setText("已停止测试。");
                render();
            } else start(Arrays.asList(ServiceProbe.Site.values()));
        });
        ui.add(panel, testAll, 14);
        ui.add(content, panel, 16);

        for (ServiceProbe.Site site : ServiceProbe.Site.values()) addService(content, site);
        setContentView(scroll);
        render();
    }

    private void addService(LinearLayout content, ServiceProbe.Site site) {
        LinearLayout row = ui.row();
        row.setPaddingRelative(ui.dp(14), ui.dp(12), ui.dp(12), ui.dp(12));
        row.setBackground(ui.overviewCardSurface());
        ui.styleCardElevation(row);

        View dot = new View(this);
        dot.setBackground(ui.surface(AppUi.SUBTLE, 100));
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(ui.dp(8), ui.dp(8));
        dotParams.setMarginEnd(ui.dp(12));
        row.addView(dot, dotParams);

        LinearLayout labels = ui.column();
        TextView title = ui.label(site.label, 15, AppUi.TEXT, true);
        ui.add(labels, title, 0);
        TextView message = ui.label("", 12, AppUi.MUTED, false);
        ui.tnum(message);
        ui.add(labels, message, 4);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));

        Button test = ui.button("测试");
        test.setMinHeight(ui.dp(40));
        test.setMinimumHeight(ui.dp(40));
        test.setPadding(ui.dp(14), 0, ui.dp(14), 0);
        test.setTextSize(12);
        test.setContentDescription("测试 " + site.label);
        test.setOnClickListener(view -> start(java.util.Collections.singletonList(site)));
        LinearLayout.LayoutParams button = new LinearLayout.LayoutParams(-2, -2);
        button.setMarginStart(ui.dp(10));
        row.addView(test, button);

        rows.put(site, new ServiceRow(dot, message, test));
        ui.add(content, row, 10);
    }

    private void start(List<ServiceProbe.Site> sites) {
        if (testing) return;
        int run = ++generation;
        testing = true;
        pending.addAll(sites);
        status.setText("正在检查 TUN…");
        render();
        tasks.add(workers.submit(() -> {
            try {
                Route route = readRoute();
                main.post(() -> {
                    if (current(run)) launch(run, route, sites);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (current(run)) finishRun("TUN 或控制接口未就绪，请连接后重试。");
                });
            }
        }));
    }

    private Route readRoute() throws Exception {
        Module.Status module = Module.status();
        if (!module.running() || !module.control) throw new IOException("TUN 未就绪");
        Controller.Overview overview = Controller.overview(module);
        if (overview.mode() != Controller.Mode.DIRECT && "暂不可用".equals(overview.node())) {
            throw new IOException("TUN 或控制接口未就绪");
        }
        String session = module.runtime.coreSession();
        if (session.isEmpty() && module.runtime.trafficSummary()) {
            session = Controller.trafficStatistics(false).optString("session");
        }
        return new Route(overview.mode(), overview.node(), RoutingStore.generation(this), session);
    }

    private void launch(int run, Route route, List<ServiceProbe.Site> sites) {
        if (resultRoute != null && !resultRoute.equals(route)) {
            results.clear();
            resultRoute = null;
        }
        status.setText(route.mode().label + "模式 · 已测 0/" + sites.size());
        render();
        for (ServiceProbe.Site site : sites) {
            tasks.add(workers.submit(() -> {
                final HttpsURLConnection[] active = new HttpsURLConnection[1];
                ServiceProbe.Result result = ServiceProbe.run(site, connection -> {
                    if (connection != null) {
                        active[0] = connection;
                        synchronized (activeConnections) {
                            if (testing && run == generation) activeConnections.add(connection);
                            else CLOSER.execute(connection::disconnect);
                        }
                    } else if (active[0] != null) {
                        activeConnections.remove(active[0]);
                        active[0] = null;
                    }
                });
                main.post(() -> {
                    if (current(run)) complete(run, route, site, result, sites.size());
                });
            }));
        }
    }

    private void complete(int run, Route route, ServiceProbe.Site site, ServiceProbe.Result result, int total) {
        pending.remove(site);
        samples.put(site, new Reading(result, DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date())));
        status.setText(route.mode().label + "模式 · 已测 " + samples.size() + "/" + total);
        render();
        if (!pending.isEmpty()) return;
        tasks.add(workers.submit(() -> {
            boolean sameRoute;
            try { sameRoute = route.equals(readRoute()); }
            catch (Exception error) { sameRoute = false; }
            boolean confirmed = sameRoute;
            main.post(() -> {
                if (!current(run)) return;
                if (confirmed) {
                    resultRoute = route;
                    results.putAll(samples);
                    finishRun(route.mode().label + "模式 · 已测试 " + total + " 项");
                } else {
                    results.clear();
                    resultRoute = null;
                    finishRun("连接或分流已变化，请重新测试。");
                }
            });
        }));
    }

    private boolean current(int run) { return run == generation && testing && !isDestroyed(); }

    private void finishRun(String message) {
        stop();
        status.setText(message);
        render();
    }

    private void stop() {
        generation++;
        testing = false;
        pending.clear();
        samples.clear();
        List<HttpsURLConnection> open;
        synchronized (activeConnections) {
            open = new ArrayList<>(activeConnections);
            activeConnections.clear();
        }
        for (HttpsURLConnection connection : open) CLOSER.execute(connection::disconnect);
        for (Future<?> task : tasks) task.cancel(true);
        tasks.clear();
    }

    private void render() {
        testAll.setText(testing ? "停止测试" : "测试全部");
        ui.styleButton(testAll, !testing, testing);
        for (Map.Entry<ServiceProbe.Site, ServiceRow> entry : rows.entrySet()) {
            ServiceProbe.Site site = entry.getKey();
            ServiceRow row = entry.getValue();
            Reading reading = samples.get(site);
            if (reading == null) reading = results.get(site);
            int color;
            if (pending.contains(site)) {
                row.status().setText("测试中…");
                color = AppUi.INFO;
            } else if (reading == null) {
                row.status().setText("未测试");
                color = AppUi.SUBTLE;
            } else {
                row.status().setText(reading.result().summary() + " · " + reading.time());
                color = switch (reading.result().state()) {
                    case REACHABLE -> AppUi.MINT;
                    case RESTRICTED, CONNECTION_FAILED -> AppUi.RED;
                    case SIGN_IN, CHALLENGE, RATE_LIMITED -> AppUi.AMBER;
                    case UNCONFIRMED -> AppUi.MUTED;
                };
            }
            row.status().setTextColor(color == AppUi.SUBTLE ? AppUi.MUTED : color);
            row.dot().setBackground(ui.surface(color, 100));
            row.test().setText(reading == null ? "测试" : "重测");
            row.test().setEnabled(!testing);
        }
    }

    @Override protected void onDestroy() {
        stop();
        workers.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
