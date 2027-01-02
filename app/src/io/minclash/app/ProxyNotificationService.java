package io.minclash.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import android.widget.RemoteViews;
import android.widget.Toast;
import io.minclash.app.NotificationLifetime.AppOutletSample;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ProxyNotificationService extends Service {
    static final String ACTION_OPEN_PANEL = "io.minclash.app.OPEN_PROXY_PANEL";
    static final String ACTION_OVERLAY_HELP = "io.minclash.app.OVERLAY_HELP";
    static final String EXTRA_MODE_PANEL = "mode_panel";
    private static final String ACTION_REFRESH = "io.minclash.app.REFRESH_PROXY_STATUS";
    private static final int NOTIFICATION_ID = 1;
    private static final long SAMPLE_INTERVAL = 3000;
    private static final long CONNECTION_INTERVAL = 9000;
    private static final long IDLE_POLL_INTERVAL = 30_000;
    private boolean refreshConnection;

    static void connectionChanged(Context context) {
        if (!isRunning(context)) return;
        try {
            context.startService(new Intent(context, ProxyNotificationService.class).setAction(ACTION_REFRESH));
        } catch (IllegalStateException | SecurityException error) {
            Log.w("MinClash", "Cannot refresh proxy status notification", error);
        }
    }

    private record Connection(String mode, String node, boolean running, boolean inactive, boolean canReadOutlets) {}

    // Compare the text that System UI will show, so rounded samples don't cause reposts.
    record Speed(String down, String up) {
        static final Speed UNKNOWN = new Speed("—", "—");

        static Speed measured(long down, long up) {
            return new Speed(rate(down), rate(up));
        }

        private static String rate(long bytes) {
            if (bytes >= 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB/s", bytes / (1024.0 * 1024));
            if (bytes >= 1024) return String.format(Locale.ROOT, "%.0f KB/s", bytes / 1024.0);
            return bytes + " B/s";
        }
    }

    private record Sample(Connection connection, String app, String node, Speed speed, boolean overlayAllowed) {}
    private record CounterSample(Module.TunCounters counters, long time) {}
    private String coreSession = "";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable poll = this::pollStatus;
    private final RefreshGate refreshGate = new RefreshGate();
    private final NotificationLifetime lifetime = new NotificationLifetime();
    private NotificationManager manager;
    private String channelId;
    private ForegroundApp foregroundApp;
    private Sample current;
    private ProxyQuickControls panel;
    private boolean overlayFailed;
    private long rankingTime;
    private boolean destroyed;
    private NetworkObserver networkObserver;
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) closePanel();
            requestRefresh();
        }
    };
    // Owned by the worker.
    private Connection sampledConnection;
    private long connectionTime;
    private AppOutletSample sampledOutlet;
    private boolean recheckOutlet;
    private CounterSample previousCounters;
    private Module.TunCounters pollCounters;
    private boolean compactOverview;

    static boolean canShow(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(ProxyNotificationChannels.selected(context));
        return manager.areNotificationsEnabled() && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    private static boolean isRunning(Context context) {
        // Static fields belong to the caller's process, not necessarily the service's.
        for (android.service.notification.StatusBarNotification item :
                context.getSystemService(NotificationManager.class).getActiveNotifications()) {
            if (item.getId() == NOTIFICATION_ID && item.getTag() == null
                && (item.getNotification().flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) return true;
        }
        return false;
    }

    static Intent overlaySettings(Context context) {
        return new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.getPackageName(), null));
    }

    static Intent overlayHelp(Context context, boolean mode) {
        return new Intent(context, MainActivity.class).setAction(ACTION_OVERLAY_HELP).putExtra(EXTRA_MODE_PANEL, mode)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    static boolean requestPanel(Context context, boolean mode) {
        if (!isRunning(context) || !Settings.canDrawOverlays(context)) return false;
        try {
            context.startService(new Intent(context, ProxyNotificationService.class).setAction(ACTION_OPEN_PANEL)
                .putExtra(EXTRA_MODE_PANEL, mode));
            return true;
        } catch (IllegalStateException | SecurityException error) {
            Log.w("MinClash", "Cannot request proxy overlay", error);
            return false;
        }
    }

    static void sync(Context context, boolean enabled) {
        Intent intent = new Intent(context, ProxyNotificationService.class);
        if (enabled && !isRunning(context) && canShow(context)) {
            try {
                context.startForegroundService(intent);
            } catch (IllegalStateException | SecurityException error) {
                Log.w("MinClash", "Cannot start proxy status notification", error);
            }
        } else if (!enabled) {
            context.stopService(intent);
        }
    }

    static boolean enabled(Context context) {
        try {
            return new NotificationPreference(context.getFilesDir()).enabled(
                context.getSharedPreferences("MainActivity", MODE_PRIVATE)
                    .getBoolean(MainActivity.NOTIFICATION_CONTROL, false));
        } catch (java.io.IOException error) {
            Log.w("MinClash", "Cannot read notification preference", error);
            return false;
        }
    }

    static boolean setEnabled(Context context, boolean enabled) {
        try {
            new NotificationPreference(context.getFilesDir()).setEnabled(enabled);
            return true;
        } catch (java.io.IOException error) {
            Log.w("MinClash", "Cannot save notification preference", error);
            return false;
        }
    }

    static void restore(Context context) {
        if (!enabled(context) || !canShow(context)) return;
        try {
            context.startForegroundService(new Intent(context, ProxyNotificationService.class)
                .putExtra("restore", true));
        } catch (IllegalStateException | SecurityException error) {
            Log.w("MinClash", "Cannot restore proxy status notification", error);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        manager = getSystemService(NotificationManager.class);
        channelId = ProxyNotificationChannels.ensure(this);
        foregroundApp = new ForegroundApp(this);
        networkObserver = new NetworkObserver(this, this::requestRefresh);
        IntentFilter screen = new IntentFilter(Intent.ACTION_SCREEN_ON);
        screen.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, screen, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenReceiver, screen);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Also runs for a null intent when Android recreates this sticky foreground service.
        if (current == null) {
            Connection starting = new Connection("代理模式", "正在读取连接…", false, false, false);
            current = new Sample(starting, "MinClash", starting.node(), Speed.UNKNOWN, Settings.canDrawOverlays(this));
            startStatusForeground();
            main.post(poll);
        }
        // Satisfy startForegroundService even if the user disabled controls during startup.
        // pollStatus verifies the cross-process preference off the main thread.
        if (!canShow(this)) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent == null || intent.getBooleanExtra("restore", false)) {
            lifetime.restoring(SystemClock.elapsedRealtime());
        }
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) requestRefresh();
        if (intent != null && ACTION_OPEN_PANEL.equals(intent.getAction())) {
            requestOverlay(intent.getBooleanExtra(EXTRA_MODE_PANEL, false));
        }
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // Notification taps finish a temporary task before the requested panel opens.
        if (rootIntent != null && rootIntent.getComponent() != null
            && ProxyOverlayLauncher.class.getName().equals(rootIntent.getComponent().getClassName())) {
            super.onTaskRemoved(rootIntent);
            return;
        }
        // The launcher task can disappear while this foreground process continues running.
        closePanel();
        if (canShow(this) && current != null) {
            if (!isRunning(this)) startStatusForeground();
            requestRefresh();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        destroyed = true;
        if (networkObserver != null) networkObserver.close();
        unregisterReceiver(screenReceiver);
        main.removeCallbacksAndMessages(null);
        closePanel();
        worker.shutdownNow();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private void requestRefresh() {
        if (destroyed) return;
        refreshConnection = true;
        if (current != null) { main.removeCallbacks(poll); main.post(poll); }
    }

    private void pollStatus() {
        if (destroyed) return;
        if (!canShow(this)) { stopSelf(); return; }
        if (!refreshGate.request()) return;
        // Consume on the main thread so an in-flight sample cannot clear a newer request.
        boolean refresh = refreshConnection;
        refreshConnection = false;
        worker.execute(() -> {
            if (!enabled(this)) {
                main.post(() -> {
                    if (worker.isShutdown()) return;
                    refreshGate.finish();
                    stopSelf();
                });
                return;
            }
            Sample sample = sample(refresh);
            main.post(() -> {
                if (worker.isShutdown()) return;
                boolean reread = refreshGate.finish() || refreshConnection;
                if (reread && !lifetime.showsBeforeReread()) {
                    main.removeCallbacks(poll);
                    main.post(poll);
                    return;
                }
                boolean interactive = getSystemService(PowerManager.class).isInteractive();
                boolean inactive = sample.connection().inactive();
                if (!sample.overlayAllowed() || inactive || !interactive) closePanel();
                long now = SystemClock.elapsedRealtime();
                if (lifetime.shouldStop(inactive, now)) { stopSelf(); return; }
                boolean permissionChanged = sample.overlayAllowed() != current.overlayAllowed();
                boolean connectionChanged = !sample.connection().equals(current.connection());
                if (permissionChanged) overlayFailed = false;
                boolean updateContent = !sample.equals(current) && lifetime.canUpdate(
                    permissionChanged || connectionChanged, current.node(), sample.node(), now);
                boolean refreshRanking = !inactive && lifetime.shouldRefreshRanking(interactive, now);
                if (updateContent || refreshRanking) {
                    if (refreshRanking) refreshRankingTime(now);
                    current = sample;
                    lifetime.showedRead();
                    publishNotification();
                }
                if (!reread) schedulePoll();
                else { main.removeCallbacks(poll); main.post(poll); }
            });
        });
    }

    private void schedulePoll() {
        main.removeCallbacks(poll);
        boolean interactive = getSystemService(PowerManager.class).isInteractive();
        main.postDelayed(poll, interactive ? SAMPLE_INTERVAL : IDLE_POLL_INTERVAL);
    }

    private int outletGeneration = -1;

    private Sample sample(boolean refresh) {
        int generation = RoutingStore.generation(this);
        if (generation != outletGeneration) {
            try {
                new RoutingStore(this).read();
                refresh = true;
                outletGeneration = generation;
            } catch (Exception ignored) { }
        }
        long now = SystemClock.elapsedRealtime();
        boolean interactive = getSystemService(PowerManager.class).isInteractive();
        ForegroundApp.App app = new ForegroundApp.App(null, "MinClash");
        if (interactive) {
            try { app = foregroundApp.current(); }
            catch (RuntimeException error) { app = ForegroundApp.UNKNOWN; }
        }
        pollCounters = null;
        AppOutletSample previous = sampledOutlet;
        if (recheckOutlet) sampledOutlet = null;
        if (refresh || sampledConnection == null || now - connectionTime >= CONNECTION_INTERVAL) {
            sampledOutlet = null;
            sampledConnection = readConnection(interactive, app.packageName());
            connectionTime = SystemClock.elapsedRealtime();
        }
        String node = sampleAppOutlet(app.packageName());
        recheckOutlet = sampledOutlet != null && sampledOutlet.shouldRecheck(refresh, previous);
        Speed speed = sampleSpeed(interactive && sampledConnection.running());
        return new Sample(sampledConnection, app.label(), node, speed, Settings.canDrawOverlays(this));
    }

    private Controller.Overview readSummary(String packageName, boolean interactive) throws Exception {
        LiveConnections.AppIdentity identity = packageName == null ? null
            : LiveConnections.identity(getPackageManager(), packageName);
        int uid = identity != null && identity.uniqueUid() ? identity.uid() : -1;
        Controller.Summary summary = Controller.summary(uid, interactive);
        pollCounters = summary.counters();
        if (uid > 0) sampledOutlet = new AppOutletSample(packageName, summary.outlet(), SystemClock.elapsedRealtime());
        return summary.overview();
    }

    private String sampleAppOutlet(String packageName) {
        if (!sampledConnection.canReadOutlets() || packageName == null) {
            sampledOutlet = null;
        } else {
            long now = SystemClock.elapsedRealtime();
            // The first snapshot can arrive before the foreground app opens a connection.
            if (sampledOutlet == null || !packageName.equals(sampledOutlet.packageName())
                || now - sampledOutlet.time() >= CONNECTION_INTERVAL) {
                String node = "";
                try {
                    var identity = LiveConnections.identity(getPackageManager(), packageName);
                    if (compactOverview && identity.uniqueUid()) {
                        try {
                            var summary = Controller.summary(identity.uid(), true);
                            pollCounters = summary.counters();
                            node = summary.outlet();
                        } catch (Exception unavailable) {
                            compactOverview = false;
                        }
                    }
                    if (!compactOverview || !identity.uniqueUid()) {
                        node = LiveConnections.activeOutlet(Controller.connections(), packageName, identity);
                    }
                } catch (Exception ignored) { }
                sampledOutlet = new AppOutletSample(packageName, node, SystemClock.elapsedRealtime());
            }
            if (!sampledOutlet.node().isEmpty()) return sampledOutlet.node();
        }
        return sampledConnection.canReadOutlets() ? "默认 · " + sampledConnection.node() : sampledConnection.node();
    }

    private Speed sampleSpeed(boolean read) {
        if (read) {
            try {
                Module.TunCounters counters = pollCounters == null ? Module.tunCounters() : pollCounters;
                CounterSample before = previousCounters;
                previousCounters = new CounterSample(counters, SystemClock.elapsedRealtime());
                if (before == null) return Speed.UNKNOWN;
                long elapsed = previousCounters.time() - before.time();
                long down = counters.received() - before.counters().received();
                long up = counters.transmitted() - before.counters().transmitted();
                if (elapsed > 0 && down >= 0 && up >= 0) {
                    return Speed.measured(Math.round(down * 1000.0 / elapsed), Math.round(up * 1000.0 / elapsed));
                }
                return Speed.UNKNOWN;
            } catch (Exception ignored) { }
        }
        previousCounters = null;
        return Speed.UNKNOWN;
    }

    private Connection readConnection(boolean interactive, String packageName) {
        try {
            Module.Status status = RuntimeStatusCache.notification(this);
            compactOverview = status.runtime.compactOverview();
            boolean sessionChanged = !coreSession.equals(status.runtime.coreSession());
            if (sessionChanged) {
                coreSession = status.runtime.coreSession();
                sampledOutlet = null;
                previousCounters = null;
            }
            NotificationRecovery.sync(this, status, true);
            if (status.runtime.protectionDegraded()) {
                return new Connection("防泄漏规则待恢复", "请检查保护设置", status.running(), false, false);
            }
            if (!status.active()) {
                return new Connection("TUN 已停止", status.protectionArmed ? "防泄漏阻断仍保留" : "暂无节点", false, true, false);
            }
            if (!status.running()) {
                return new Connection(status.phase().label, "等待连接", false, false, false);
            }
            if (!interactive && sampledConnection != null && sampledConnection.canReadOutlets() && !sessionChanged) {
                return sampledConnection;
            }
            if (status.control) {
                try {
                    Controller.Overview overview;
                    if (compactOverview) {
                        try { overview = readSummary(packageName, interactive); }
                        catch (Exception unavailable) {
                            compactOverview = false;
                            overview = Controller.overview();
                        }
                    } else overview = Controller.overview();
                    String node = overview.mode() == Controller.Mode.DIRECT ? "直接连接" : overview.node();
                    return new Connection(overview.mode().label + "模式", node, true, false, true);
                } catch (Exception ignored) { }
            }
            return new Connection("TUN 运行中", "控制暂不可用", true, false, false);
        } catch (Exception error) {
            return new Connection("状态不可用", "暂无节点", false, false, false);
        }
    }

    private Notification notification() {
        Connection connection = current.connection();
        ProxyNotificationCard card = new ProxyNotificationCard(this);
        PendingIntent modePicker = openPicker(true);
        PendingIntent nodePicker = openPicker(false);
        String app = overlayFailed ? "浮窗受限 · 点此检查" : current.app();
        RemoteViews controls = card.view(app, connection.mode(), current.node(), current.speed(), modePicker, nodePicker);
        Notification.Builder builder = new Notification.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle("MinClash")
            .setContentText(connection.mode() + " · " + current.node())
            .setCustomContentView(controls)
            .setCustomBigContentView(new RemoteViews(controls))
            .setContentIntent(modePicker).setWhen(rankingTime).setShowWhen(false).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(new Notification.Builder(this, channelId).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("MinClash").setContentText("代理状态").setWhen(rankingTime).setShowWhen(false).build())
            .setOngoing(true);
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return builder.build();
    }

    private void startStatusForeground() {
        refreshRankingTime(SystemClock.elapsedRealtime());
        startForeground(NOTIFICATION_ID, notification());
        lifetime.posted(SystemClock.elapsedRealtime());
    }

    private void refreshRankingTime(long now) {
        // Android can treat a timestamp equal to the builder's creation time as unset.
        rankingTime = System.currentTimeMillis() - 1;
        lifetime.refreshedRanking(now);
    }

    private void publishNotification() {
        manager.notify(NOTIFICATION_ID, notification());
        lifetime.posted(SystemClock.elapsedRealtime());
    }

    private PendingIntent openPicker(boolean mode) {
        Intent intent = current.overlayAllowed() && !overlayFailed ? new Intent(this, ProxyOverlayLauncher.class)
            .putExtra(EXTRA_MODE_PANEL, mode)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
            : overlayHelp(this, mode);
        return PendingIntent.getActivity(this, mode ? 1 : 2, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private int panelGeneration;

    private void requestOverlay(boolean mode) {
        closePanel();
        int generation = panelGeneration;
        NotificationPreference.IO.execute(() -> {
            if (!enabled(this)) return;
            try {
                boolean appRouting = !mode && !NotificationPreference.groupPicker(getFilesDir()).enabled(false);
                main.post(() -> {
                    if (!destroyed && panelGeneration == generation && getSystemService(PowerManager.class).isInteractive()) {
                        showPanel(mode, appRouting);
                    }
                });
            } catch (java.io.IOException error) {
                main.post(() -> {
                    if (!destroyed && panelGeneration == generation) {
                        Toast.makeText(this, "无法读取节点浮窗设置，请在「通知栏控制」中重新选择", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void showPanel(boolean mode, boolean appRouting) {
        if (!Settings.canDrawOverlays(this)) {
            reportOverlayFailure("请点通知，允许 MinClash 显示在其他应用上层");
            return;
        }
        try {
            Context context = this;
            if (Build.VERSION.SDK_INT >= 30) {
                Display display = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
                if (display != null) {
                    context = createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
                }
            }
            ProxyQuickControls next = new ProxyQuickControls(context, mode, appRouting ? foregroundApp : null);
            next.setOnDismissListener(dialog -> {
                if (panel == next) panel = null;
            });
            next.show();
            panel = next;
            if (overlayFailed) {
                overlayFailed = false;
                publishNotification();
            }
        } catch (WindowManager.BadTokenException | WindowManager.InvalidDisplayException | SecurityException error) {
            Log.w("MinClash", "Cannot show proxy overlay", error);
            reportOverlayFailure("系统未能打开浮窗，请点通知检查权限");
        }
    }

    private void reportOverlayFailure(String message) {
        if (!overlayFailed) {
            overlayFailed = true;
            publishNotification();
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void closePanel() {
        panelGeneration++;
        if (panel == null) return;
        panel.dismiss();
        panel = null;
    }
}
