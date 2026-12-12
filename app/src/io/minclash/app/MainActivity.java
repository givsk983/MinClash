package io.minclash.app;

import static io.minclash.app.AppUi.*;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.BaseAdapter;
import android.widget.ArrayAdapter;
import android.widget.CheckedTextView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;

public final class MainActivity extends ThemedActivity {
    private static final int PICK_PROFILE = 1;
    private static final int EXPORT_MODULE = 2;
    private static final int REQUEST_APP_LIST = 3;
    private static final int APP_LIST_SETTINGS = 4;
    private static final int REQUEST_NOTIFICATIONS = 5;
    private static final int UPDATE_INSTALL_PERMISSION = 6;
    private static final int EXPORT_BACKUP = 7;
    private static final int IMPORT_BACKUP = 8;
    private static final int REQUEST_SUBSCRIPTION_NOTIFICATIONS = 9;
    private static final int REQUEST_WEBRTC_APP_LIST = 10;
    static final String NOTIFICATION_CONTROL = "notification_control";
    private static final String ROOT_INVENTORY = "root_app_inventory";

    private static final ExecutorService worker = RoutingStore.WORKER;
    private final ExecutorService networkWorker = Executors.newFixedThreadPool(NetworkCheck.values().length + 2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable poll = this::pollStatus;
    private final Runnable pollLatency = () -> checkNetwork(false);
    private Module.Status status;
    private BundledModule.Info bundledModule = new BundledModule.Info("", 0, 0);
    private ModuleReleaseNotes moduleReleaseNotes = ModuleReleaseNotes.EMPTY;
    private boolean busy;
    private boolean polling;
    private boolean statusRefreshRequested;
    private long fastStatusUntil;
    private boolean visible;
    private NetworkObserver networkObserver;
    private boolean updatingSwitch;
    private AppUi ui;
    private ConnectionHeroCard connectionHeroCard;
    private NetworkCheckCard networkCheckCard;
    private TextView messageText;
    private final Runnable dismissMessage = () -> {
        messageText.setText("");
        messageText.setVisibility(View.GONE);
    };
    private Button importButton;
    private Button localProfilesButton;
    private String pendingLocalReplacement;
    private Button subscriptionButton;
    private Button addSubscriptionButton;
    private Button updateButton;
    private Button cancelSubscriptionButton;
    private Button checkAppUpdateButton;
    private Button repairDnsButton;
    private Switch autoUpdateSwitch;
    private Switch privateNodesSwitch;
    private Button editPrivateNodesButton;
    private TextView privateNodesSummary;
    private Switch experimentalSwitch;
    private View experimentalRouting;
    private TextView autoUpdateSummary;
    private AppUpdate.Release pendingUpdate;
    private BackgroundWork background;
    private AlertDialog backgroundDialog;
    private AlertDialog policyDialog;
    private AlertDialog backupPasswordDialog;
    private AlertDialog managementDialog;
    private boolean resumed;
    private boolean cachedNotificationEnabled;
    private boolean cachedOverlayAllowed;
    private boolean cachedForegroundAllowed;
    private boolean cachedNotificationCanShow;
    private boolean cachedReminderCanShow;
    private boolean previewEditing;
    private TextView subscriptionSummary;
    private TextView subscriptionBadge;
    private View configGuide;
    private View subscriptionGuide;
    private SubscriptionQuotaIndicator subscriptionIndicator;
    private View currentConfigCard;
    private boolean subscriptionNotificationSettingsOpened;
    private SubscriptionCatalog subscriptionCatalog;
    private SubscriptionCatalog.Snapshot subscriptions;
    private RoutingStore.PrivateNodesSettings privateNodesSettings;
    private List<RoutingStore.LocalProfile> localProfiles = Collections.emptyList();
    private ProxyModeRow modeRow;
    private OverviewActionRow groupsRow;
    private Controller.Overview proxySummary;
    private Button routingButton;
    private OverviewActionRow routingRow;
    private OverviewActionRow connectionsRow;
    private TrafficCard trafficCard;
    private record RulesScreen(RoutingStore.State state, int generation, List<String> targets) {}
    private record ProfileRulesTarget(String name, String id, boolean subscription) implements java.io.Serializable {}
    private record YamlRulesScreen(ProfileRulesTarget target, RoutingStore.SavedProfile profile, List<String> rules) {}
    private record PrivateNodesScreen(SubscriptionCatalog.Entry entry, RoutingStore.SavedProfile profile) {}
    private record YamlRulesSaved(String message) {}
    private record ProfileAppRouting(ProfileRulesTarget target, RoutingStore.SavedProfile profile, AppRouting.Screen screen) {}
    private record ProxyDnsScreen(RoutingStore.State state, List<String> targets, boolean eligible) {}
    private record ProxyDnsSaved(RoutingStore.ApplyMethod method, Module.Status status) {}
    private record DnsSettingsScreen(RoutingStore.State state, boolean strictDns, boolean running) {}
    private record TunSettingsScreen(TunSettings configured, TunSettings active, boolean running) {}
    private record TunSettingsSaved(RoutingStore.ApplyMethod method, Module.Status status) {}
    private record AppRoutingSaved(RoutingStore.ApplyMethod method, boolean active, List<AppRouting.Entry> apps, java.time.Instant cutoff) {}
    private record DisconnectApps(List<LiveConnections.DisconnectApp> apps, java.time.Instant cutoff) {}
    private record AppConnectionsClosed(int count) {}
    private record PersonalRulesSaved(RoutingStore.ApplyMethod method, RulesScreen screen) {}
    private String routingFilter = AppCategories.APPS;
    private String routingQuery = "";
    private ProfileRulesTarget pendingAppRoutingTarget;
    private final AppRouting.Loader routingLoader = new AppRouting.Loader();
    private record RoutingSnapshot(AppRouting.Screen screen, int epoch, int version, long time) {}
    private record RoutingRead(boolean root, int epoch, CompletableFuture<RoutingSnapshot> result) {}
    private RoutingSnapshot routingSnapshot;
    private RoutingRead routingRead;
    private int routingEpoch;
    private long lastRoutingAttempt = -30000;
    private AppIconLoader routingIcons;
    private TextView proxyHint;
    private Button refreshButton;
    private Button logsButton;
    private Button diagnosticsButton;
    private Switch bootSwitch;
    private Switch hotspotSwitch;
    private TextView hotspotSummary;
    private Switch keepAliveSwitch;
    private TextView keepAliveSummary;
    private Button keepAliveLevelButton;
    private Button keepAliveApplyButton;
    private Switch webRtcSwitch;
    private TextView webRtcSummary;
    private Button webRtcApplyButton;
    private Button webRtcRulesButton;
    private record WebRtcRules(Set<String> packages, List<AppRouting.Entry> installed) {}
    private Button notificationButton;
    private Button backgroundPermissionButton;
    private Button overlayPermissionButton;
    private Button foregroundAppButton;
    private Button backupExportButton;
    private Button backupImportButton;
    private LinearLayout aboutPage;
    private ImageView aboutLogo;
    private Button installButton;
    private Button standaloneButton;
    private Button moduleNotesButton;
    private Button exportButton;
    private TextView moduleSummary;
    private TextView profileSummary;
    private TextView setupHint;
    private int networkChecksPending;
    private volatile int networkCheckGeneration;
    private boolean googleReachable;
    private boolean cloudflareReachable;
    private boolean nodeLatencyAvailable;
    private boolean confirmNextLatency = true;

    private final View[] pages = new View[4];
    private BottomNavBar bottomNavBar;
    private int selectedPage;
    private SettingsNavigation settingsNavigation;
    private boolean settingsBackRegistered;
    private android.window.OnBackInvokedCallback settingsBack;

    private SharedPreferences appPreferences() {
        // Keep the original Activity preference file across all launcher aliases.
        return getSharedPreferences("MainActivity", MODE_PRIVATE);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new AppUi(this);
        Object retained = getLastNonConfigurationInstance();
        background = retained instanceof BackgroundWork work ? work : new BackgroundWork();
        busy = background.backupRestoring;
        cachedNotificationEnabled = appPreferences().getBoolean(NOTIFICATION_CONTROL, false);
        refreshNotificationPreference();
        if (retained == null) sweepStaleCacheFiles();
        routingIcons = new AppIconLoader(this);
        subscriptionCatalog = new SubscriptionCatalog(appPreferences(), new RoutingStore(getApplicationContext()));
        LinearLayout root = column();
        root.setBackgroundColor(BG);

        setContentView(root);
        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout overview = page(content, 0);
        LinearLayout overviewHeader = new LinearLayout(this);
        overviewHeader.setGravity(Gravity.CENTER_VERTICAL);
        overviewHeader.setMinimumHeight(dp(64));
        TextView overviewTitle = ui.title("MinClash", 28);
        overviewTitle.setAccessibilityHeading(true);
        overviewHeader.addView(overviewTitle, new LinearLayout.LayoutParams(0, -2, 1));
        subscriptionIndicator = new SubscriptionQuotaIndicator(this,
            () -> { if (subscriptions != null && subscriptions.active() != null) showUsage(subscriptions.active()); });
        subscriptionIndicator.setVisibility(View.GONE);
        overviewHeader.addView(subscriptionIndicator, new LinearLayout.LayoutParams(dp(56), dp(64)));
        add(overview, overviewHeader, 0);
        addConnectionCard(overview);

        setupHint = label("", 13, AMBER, true);
        setupHint.setPadding(dp(14), dp(12), dp(14), dp(12));
        setupHint.setBackground(ui.outlined(AMBER_SOFT, 16, AppUi.tone(0xFF4D3B1A, 0xFFFDE68A), dp(1)));
        setupHint.setGravity(Gravity.CENTER_VERTICAL);
        setupHint.setCompoundDrawablePadding(dp(10));
        Drawable hintLead = getDrawable(R.drawable.ic_module);
        Drawable hintTrail = getDrawable(R.drawable.ic_chevron_right);
        if (hintLead != null && hintTrail != null) {
            hintLead = hintLead.mutate();
            hintTrail = hintTrail.mutate();
            hintLead.setTint(AMBER);
            hintTrail.setTint(AMBER);
            hintLead.setBounds(0, 0, dp(18), dp(18));
            hintTrail.setBounds(0, 0, dp(16), dp(16));
            setupHint.setCompoundDrawablesRelative(hintLead, null, hintTrail, null);
        }
        setupHint.setOnClickListener(view -> {
            selectPage(2);
            settingsNavigation.show("module");
        });
        add(overview, setupHint, 12);

        LinearLayout firstSubscription = card(overview, 14);
        subscriptionGuide = firstSubscription;
        firstSubscription.setVisibility(View.GONE);
        LinearLayout guideHeader = ui.row();
        guideHeader.addView(ui.iconBadge(R.drawable.ic_link, MINT, ACCENT_SOFT, 34, 17));
        TextView guideTitle = label("添加订阅，开始连接", 17, TEXT, true);
        LinearLayout.LayoutParams guideTitleParams = new LinearLayout.LayoutParams(0, -2, 1);
        guideTitleParams.setMarginStart(dp(10));
        guideHeader.addView(guideTitle, guideTitleParams);
        add(firstSubscription, guideHeader, 0);
        add(firstSubscription, label("粘贴服务商提供的 Clash / Mihomo 订阅链接，预览并启用后即可启动 TUN。", 13, MUTED, false), 10);
        addSubscriptionButton = button("添加订阅", true);
        addSubscriptionButton.setOnClickListener(view -> {
            selectPage(1);
            showSubscriptions();
        });
        add(firstSubscription, addSubscriptionButton, 14);
        Button useLocalProfile = button("使用本地 YAML 配置", false);
        useLocalProfile.setOnClickListener(view -> selectPage(1));
        add(firstSubscription, useLocalProfile, 8);

        LinearLayout proxyControls = column();
        proxyControls.setBackground(ui.overviewCardSurface());
        proxyControls.setClipToOutline(true);
        ui.styleCardElevation(proxyControls);
        modeRow = new ProxyModeRow(this, this::changeProxyMode);
        groupsRow = new OverviewActionRow(this, "代理组与节点", true, R.drawable.ic_nodes, MINT, ACCENT_SOFT, () -> execute("", Controller::groups));
        routingRow = new OverviewActionRow(this, "分流规则", false, R.drawable.ic_routing, INFO, INFO_SOFT, this::openAppRouting);
        add(proxyControls, modeRow, 0);
        addDivider(proxyControls, 58);
        add(proxyControls, groupsRow, 0);
        addDivider(proxyControls, 58);
        add(proxyControls, routingRow, 0);
        add(overview, proxyControls, 14);
        proxyHint = label("", 13, MUTED, false);
        add(overview, proxyHint, 8);

        addNetworkCheckCard(overview);
        trafficCard = new TrafficCard(this);
        trafficCard.setOnClickListener(view -> startActivity(new Intent(this, TrafficActivity.class)));
        add(overview, trafficCard, 12);

        LinearLayout current = card(overview, 14);
        currentConfigCard = current;
        add(current, label("当前配置", 15, TEXT, true), 0);
        profileSummary = label("尚未导入配置", 13, MUTED, false);
        add(current, profileSummary, 6);
        Button manage = button("管理配置", false);
        manage.setOnClickListener(view -> selectPage(1));
        add(current, manage, 12);

        LinearLayout connections = column();
        connections.setBackground(ui.overviewCardSurface());
        connections.setClipToOutline(true);
        ui.styleCardElevation(connections);
        connectionsRow = new OverviewActionRow(this, "连接管理", false, R.drawable.ic_connections, MINT, ACCENT_SOFT,
            () -> startActivity(new Intent(this, ConnectionsActivity.class)));
        add(connections, connectionsRow, 0);
        add(overview, connections, 12);

        LinearLayout profiles = page(content, 1);
        ProfilesTabView profilesTab = new ProfilesTabView(this, profiles, appVersion(), appPreferences(),
            new ProfilesTabView.Callbacks() {
                @Override public void onManageSubscriptions() { showSubscriptions(); }
                @Override public void onUpdateCurrentSubscription() {
                    if (subscriptions != null) activateSubscription(subscriptions.active(), false);
                }
                @Override public void onCancelSubscriptionRequest() {
                    if (background.preview.cancellable() && background.usage.cancellable()) {
                        AlertDialog pick = new AlertDialog.Builder(MainActivity.this).setTitle("取消哪项请求？")
                            .setItems(new String[]{"取消订阅配置下载", "取消用量读取"}, (dialog, which) ->
                                cancelSubscriptionRequest(which == 0 ? background.preview : background.usage))
                            .setNegativeButton("继续等待", null).show();
                        BottomSheetHelper.styleAlert(pick);
                    } else cancelSubscriptionRequest(background.preview.cancellable() ? background.preview : background.usage);
                }
                @Override public void onOpenAppRouting() { openAppRouting(); }
                @Override public void onOpenProtection() { startActivity(new Intent(MainActivity.this, ProtectionActivity.class)); }
                @Override public void onToggleAutoUpdate(boolean enabled) {
                    if (enabled == appPreferences().getBoolean(SubscriptionUpdateJob.ENABLED, false)) return;
                    appPreferences().edit().putBoolean(SubscriptionUpdateJob.ENABLED, enabled).apply();
                    if (!SubscriptionUpdateJob.schedule(MainActivity.this, enabled)) {
                        appPreferences().edit().putBoolean(SubscriptionUpdateJob.ENABLED, false).apply();
                        autoUpdateSwitch.setChecked(false);
                        showMessage("Android 无法安排订阅自动更新，请重试。");
                    }
                    autoUpdateSummary.setText(SubscriptionUpdateJob.summary(MainActivity.this, appPreferences()));
                }
                @Override public void onImportLocalProfile() { pickProfile(null); }
                @Override public void onManageLocalProfiles() { showLocalProfiles(); }
            });
        subscriptionSummary = profilesTab.subscriptionSummary;
        subscriptionBadge = profilesTab.subscriptionBadge;
        subscriptionButton = profilesTab.subscriptionButton;
        updateButton = profilesTab.updateButton;
        cancelSubscriptionButton = profilesTab.cancelSubscriptionButton;
        routingButton = profilesTab.routingButton;
        experimentalRouting = profilesTab.experimentalRouting;
        autoUpdateSwitch = profilesTab.autoUpdateSwitch;
        autoUpdateSummary = profilesTab.autoUpdateSummary;
        importButton = profilesTab.importButton;
        localProfilesButton = profilesTab.localProfilesButton;
        configGuide = profilesTab.configGuide;

        LinearLayout preferences = page(content, 2);
        preferences.setPadding(dp(18), dp(14), dp(18), dp(24));
        settingsNavigation = new SettingsNavigation(this, preferences, (ScrollView) pages[2], this::updateSettingsBack);
        LinearLayout moduleSettings = settingsNavigation.group("模块与更新");
        LinearLayout modulePage = settingsNavigation.page(moduleSettings, "module", "内置模块", "查看版本、更新与安装",
            R.drawable.ic_module, MINT, ACCENT_SOFT);
        LinearLayout commonSettings = settingsNavigation.group("常用");
        LinearLayout notificationPage = settingsNavigation.page(commonSettings, "notification", "通知栏控制", "连接、网速与快捷切换",
            R.drawable.ic_bell, INFO, INFO_SOFT);
        settingsNavigation.action(commonSettings, "subscription", "订阅显示与提醒", "额度布局与到期通知",
            R.drawable.ic_link, MINT, ACCENT_SOFT, this::showSubscriptionSettings);
        LinearLayout privateNodesPage = settingsNavigation.page(commonSettings, "private-nodes", "私人节点", "为指定应用选用自己的节点",
            R.drawable.ic_server, AMBER, AMBER_SOFT);
        buildPrivateNodesSettings(privateNodesPage);
        settingsNavigation.action(commonSettings, "appearance", "外观", "深浅色与桌面图标",
            R.drawable.ic_palette, INFO, INFO_SOFT, this::showAppearance);
        LinearLayout connectionSettings = settingsNavigation.group("连接");
        settingsNavigation.action(connectionSettings, "protection", "应用防泄漏保护 · 开发中", "指定应用使用代理，断线时暂停联网",
            R.drawable.ic_shield, AMBER, AMBER_SOFT, () -> startActivity(new Intent(this, ProtectionActivity.class)));
        LinearLayout servicePage = settingsNavigation.page(connectionSettings, "connection", "连接与启动", "开机自启与热点共享",
            R.drawable.ic_tune, MINT, ACCENT_SOFT);
        settingsNavigation.action(connectionSettings, "tun-settings", "TUN 高级设置", "调整协议栈和 MTU，排查连接兼容性",
            R.drawable.ic_speed, INFO, INFO_SOFT, this::openTunSettings);
        LinearLayout webRtcPage = settingsNavigation.page(connectionSettings, "webrtc", "WebRTC 管理", "按应用限制点对点连接",
            R.drawable.ic_webrtc, RED, RED_SOFT);
        LinearLayout keepAlivePage = settingsNavigation.page(connectionSettings, "keepalive", "后台连接保活", "改善后台长连接恢复",
            R.drawable.ic_refresh, MINT, ACCENT_SOFT);
        settingsNavigation.page(connectionSettings, "background-guide", "后台连接恢复指南", "返回后连接中、消息刷新慢",
            R.drawable.ic_info, MUTED, SURFACE_ALT,
            page -> new BackgroundConnectionGuide(this, page, this::showMessage,
                () -> settingsNavigation.show("keepalive"), () -> runDiagnostics(null)));
        LinearLayout networkSettings = settingsNavigation.group("DNS 与规则集");
        settingsNavigation.action(networkSettings, "proxy-dns", "DNS 查询出口", "为当前配置选择 DNS 查询使用的出口",
            R.drawable.ic_dns, INFO, INFO_SOFT, this::openProxyDns);
        settingsNavigation.action(networkSettings, "dns-settings", "DNS 高级设置", "解析器、域名解析策略与 hosts",
            R.drawable.ic_dns, MINT, ACCENT_SOFT, this::openDnsSettings);
        settingsNavigation.action(networkSettings, "providers", "规则集与节点提供者", "查看和更新当前配置的提供者",
            R.drawable.ic_nodes, AMBER, AMBER_SOFT, this::openProviders);
        LinearLayout managementSettings = settingsNavigation.group("管理");
        LinearLayout experimentalPage = settingsNavigation.page(managementSettings, "experimental", "开发中功能", "默认关闭 · 开启后尝鲜",
            R.drawable.ic_flask, AMBER, AMBER_SOFT);
        LinearLayout expCard = card(experimentalPage, 0);
        experimentalSwitch = new Switch(this);
        experimentalSwitch.setText("开启开发中功能");
        ui.styleSwitch(experimentalSwitch);
        experimentalSwitch.setChecked(ExperimentalFeatures.enabled(this));
        experimentalSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (updatingSwitch || checked == ExperimentalFeatures.enabled(this)) return;
            if (checked) {
                mutate("已开启开发中功能。", () -> {
                    ExperimentalFeatures.enable(this);
                    return null;
                });
            } else {
                showMessage("正在关闭开发中功能…");
                mutate("已关闭开发中功能。", true, () -> {
                    RoutingMutations.recoverPending(this);
                    return ExperimentalFeatures.disable(this, Module.status());
                });
            }
        });
        add(expCard, experimentalSwitch, 0);
        add(expCard, label("开启后可设置「应用防泄漏保护」和「绕过 TUN」。", 13, MUTED, false), 10);
        add(expCard, label("关闭会清除应用防泄漏保护、域名查询保护和绕过 TUN 设置。应用恢复按普通分流联网，TUN 可能短暂重连。", 13, MUTED, false), 10);
        settingsNavigation.page(managementSettings, "backup", "备份与恢复", "配置、订阅与分流规则",
            R.drawable.ic_backup, INFO, INFO_SOFT, this::buildBackupSettings);

        LinearLayout service = card(servicePage, 0);
        bootSwitch = new Switch(this);
        bootSwitch.setText("开机自动启动");
        ui.styleSwitch(bootSwitch);
        bootSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (updatingSwitch) return;
            mutate(checked ? "已开启开机自启。" : "已关闭开机自启。", () -> {
                Module.run(checked ? Module.Command.BOOT_ON : Module.Command.BOOT_OFF, null);
                Module.Status bootStatus = Module.status();
                NotificationRestoreReceiver.setStandaloneBoot(this, bootStatus.appManaged && bootStatus.boot);
                return bootStatus;
            });
        });
        add(service, bootSwitch, 0);
        add(service, label("手机启动后自动连接，需先导入有效配置。", 12, MUTED, false), 6);

        LinearLayout hotspot = card(servicePage, 14);
        hotspotSwitch = new Switch(this);
        hotspotSwitch.setText("个人热点共享代理");
        ui.styleSwitch(hotspotSwitch);
        hotspotSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (updatingSwitch) return;
            mutate(checked ? "已开启热点共享代理，请重新开启系统热点；若下方提示需重启手机，请重启后使用。" : "已关闭热点共享代理。", () -> {
                Module.run(checked ? Module.Command.HOTSPOT_ON : Module.Command.HOTSPOT_OFF, null);
                return Module.status();
            });
        });
        add(hotspot, hotspotSwitch, 0);
        hotspotSummary = label("", 12, MUTED, false);
        add(hotspot, hotspotSummary, 6);

        LinearLayout notificationControls = card(notificationPage, 0);
        notificationButton = button("开启通知栏控制", false);
        notificationButton.setOnClickListener(view -> toggleNotificationControl());
        add(notificationControls, notificationButton, 0);
        add(notificationControls, label("显示连接与网速。点模式可切换代理模式，点节点名可打开节点浮窗。", 13, MUTED, false), 10);
        Switch groupPicker = new Switch(this);
        groupPicker.setText("节点浮窗使用「代理组与节点」");
        ui.styleSwitch(groupPicker);
        NotificationPreference pickerPreference = NotificationPreference.groupPicker(getFilesDir());
        try { groupPicker.setChecked(pickerPreference.enabled(false)); }
        catch (IOException error) { groupPicker.post(() -> showMessage("无法读取节点浮窗设置。")); }
        groupPicker.setOnCheckedChangeListener((button, checked) -> {
            try { pickerPreference.setEnabled(checked); }
            catch (IOException error) {
                button.setChecked(!checked);
                showMessage("无法保存节点浮窗设置，请重试。");
            }
        });
        add(notificationControls, groupPicker, 10);
        add(notificationControls, label("默认只修改当前应用的分流出口，需允许使用情况访问。开启后可切换代理组内的节点，影响使用该组的所有应用。", 12, MUTED, false), 2);
        LinearLayout notificationPosition = card(notificationPage, 14);
        add(notificationPosition, label("通知显示位置", 16, TEXT, true), 0);
        add(notificationPosition, label("默认以较高优先级静音常驻。亮屏时约每分钟刷新一次排序时间。切换模式或节点会及时显示，排列顺序由系统决定。", 13, MUTED, false), 8);
        Button notificationSettings = button("系统通知设置", false);
        notificationSettings.setOnClickListener(view -> openControlNotificationSettings());
        add(notificationPosition, notificationSettings, 12);
        add(notificationPosition, label("已手动调整的通知设置会保留。若手机提供置顶或重要显示选项，可在这里开启。", 12, MUTED, false), 8);
        LinearLayout notificationPermissions = card(notificationPage, 14);
        add(notificationPermissions, label("快捷控制与后台权限", 16, TEXT, true), 0);
        backgroundPermissionButton = button("后台运行设置", false);
        backgroundPermissionButton.setOnClickListener(view -> showBackgroundRunHelp());
        add(notificationPermissions, backgroundPermissionButton, 12);
        overlayPermissionButton = button("允许悬浮窗", false);
        overlayPermissionButton.setOnClickListener(view -> showOverlayPermissionHelp(true));
        add(notificationPermissions, overlayPermissionButton, 8);
        foregroundAppButton = button("授权显示当前应用", false);
        foregroundAppButton.setOnClickListener(view -> {
            try { startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); }
            catch (android.content.ActivityNotFoundException error) { showMessage("此设备没有使用情况访问的设置入口。"); }
        });
        add(notificationPermissions, foregroundAppButton, 8);
        add(notificationPermissions, label("悬浮窗用于切换模式与节点。使用情况访问用于识别当前应用、显示实际出口和修改应用分流。划掉后台后通知消失时，请检查自启动与省电策略。", 12, MUTED, false), 10);

        LinearLayout webRtc = card(webRtcPage, 0);
        webRtcSwitch = new Switch(this);
        webRtcSwitch.setText("限制 WebRTC 连接");
        ui.styleSwitch(webRtcSwitch);
        webRtcSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (!updatingSwitch) saveWebRtc(checked);
        });
        add(webRtc, webRtcSwitch, 0);
        webRtcSummary = label("", 13, MINT, false);
        add(webRtc, webRtcSummary, 8);
        webRtcRulesButton = button("应用规则", false);
        webRtcRulesButton.setOnClickListener(view -> {
            if (InstalledAppsAccess.needsRequest(this)) {
                requestPermissions(new String[] {InstalledAppsAccess.RUNTIME_PERMISSION}, REQUEST_WEBRTC_APP_LIST);
            } else openWebRtcRules();
        });
        add(webRtc, webRtcRulesButton, 10);
        webRtcApplyButton = button("重连 TUN 并应用", false);
        webRtcApplyButton.setOnClickListener(view -> applyWebRtc());
        add(webRtc, webRtcApplyButton, 10);
        add(webRtc, label("有些直播应用会通过点对点分享，把你正在观看的直播片段上传给其他观众，消耗上行流量。若某个直播应用观看时上传明显，可将它加入规则，再开启限制。",
            13, MUTED, false), 14);
        add(webRtc, label("只限制规则里选中的应用。要保留微信视频通话、屏幕共享或联机体验，让对应应用保持未勾选。",
            13, MUTED, false), 8);
        add(webRtc, label("仅拦截经过 TUN 的 UDP STUN 握手和常用 STUN／TURN 端口（3478、5349）。其他中继、自有协议、绕过 TUN 或无法归属到单个应用的连接仍可通过。",
            12, MUTED, false), 8);

        LinearLayout keepAlive = card(keepAlivePage, 0);
        add(keepAlive, label("后台连接保活", 16, TEXT, true), 0);
        keepAliveSwitch = new Switch(this);
        keepAliveSwitch.setText("启用连接保活");
        ui.styleSwitch(keepAliveSwitch);
        keepAliveSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (!updatingSwitch) saveKeepAlive(checked ? selectedKeepAliveLevel() : TcpKeepAlive.Mode.OFF);
        });
        add(keepAlive, keepAliveSwitch, 10);
        add(keepAlive, label("识别后台 TCP 长连接的失效状态，改善应用返回前台后的连接恢复。", 13, MUTED, false), 6);
        LinearLayout keepAliveExample = column();
        keepAliveExample.setPadding(dp(12), dp(12), dp(12), dp(12));
        keepAliveExample.setBackground(ui.surface(ACCENT_SOFT, 14));
        add(keepAliveExample, label("使用示例", 12, MINT, true), 0);
        add(keepAliveExample, label("例如：Telegram 在后台停留后，返回时长时间“连接中”、消息刷新延迟。请先检查 Telegram 自身的自启动与后台省电限制；仍有失效连接时，再尝试均衡保活。", 13, TEXT, false), 6);
        add(keepAlive, keepAliveExample, 12);
        Button backgroundGuideButton = button("查看后台连接恢复指南", false);
        backgroundGuideButton.setOnClickListener(view -> settingsNavigation.show("background-guide"));
        add(keepAlive, backgroundGuideButton, 10);
        add(keepAlive, label("默认关闭，连接正常时无需启用。开启可能增加探测流量与功耗，无法保证系统深度休眠期间即时接收消息。", 12, MUTED, false), 10);
        keepAliveLevelButton = button("保活强度：均衡", false);
        keepAliveLevelButton.setOnClickListener(view -> showKeepAliveLevels());
        add(keepAlive, keepAliveLevelButton, 12);
        keepAliveSummary = label("", 12, MUTED, false);
        add(keepAlive, keepAliveSummary, 8);
        keepAliveApplyButton = button("重连 TUN 使设置生效", false);
        keepAliveApplyButton.setOnClickListener(view -> {
            AlertDialog confirm = new AlertDialog.Builder(this).setTitle("重连以应用保活设置")
                .setMessage("将短暂断开当前连接，并尝试恢复原来的节点选择。下载、通话等可能受到影响。")
                .setNegativeButton("稍后", null).setPositiveButton("立即重连", (dialog, which) ->
                    mutate("保活设置已应用。", true, TcpKeepAlive::reconnect)).show();
            BottomSheetHelper.styleAlert(confirm);
        });
        add(keepAlive, keepAliveApplyButton, 10);

        LinearLayout moduleCard = card(modulePage, 0);
        add(moduleCard, label("内置模块", 16, TEXT, true), 0);
        moduleSummary = label("", 13, MUTED, false);
        add(moduleCard, moduleSummary, 8);
        moduleNotesButton = button("查看模块更新内容", false);
        moduleNotesButton.setOnClickListener(view -> showModuleReleaseNotes());
        add(moduleCard, moduleNotesButton, 12);
        installButton = button("安装内置模块", true);
        installButton.setOnClickListener(view -> {
            if (status == null) execute("", Module::status);
            else confirmInstall(status.appManaged);
        });
        add(moduleCard, installButton, 14);
        standaloneButton = button("SKRoot 独立安装", false);
        standaloneButton.setOnClickListener(view -> {
            if (status != null && status.appManaged) confirmStandaloneRemoval();
            else confirmInstall(true);
        });
        add(moduleCard, standaloneButton, 10);
        exportButton = button("导出模块安装包", false);
        exportButton.setOnClickListener(view -> exportModule());
        add(moduleCard, exportButton, 10);

        aboutPage = page(content, 3);
        updateLauncherIcon();

        messageText = label("", 13, TEXT, false);
        messageText.setPadding(dp(16), dp(12), dp(16), dp(12));
        messageText.setBackground(ui.outlined(SURFACE_ELEVATED, 14, AMBER, dp(1)));
        messageText.setElevation(dp(4));
        messageText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        messageText.setVisibility(View.GONE);
        messageText.setOnClickListener(view -> { main.removeCallbacks(dismissMessage); dismissMessage.run(); });
        FrameLayout.LayoutParams toastParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        toastParams.setMargins(dp(16), 0, dp(16), dp(12));
        content.addView(messageText, toastParams);

        addNavigation(root);
        try { bundledModule = BundledModule.info(this); }
        catch (IOException error) { showMessage("无法读取内置模块信息，现有模块仍可继续运行。"); }
        moduleReleaseNotes = ModuleReleaseNotes.load(this);
        if (savedInstanceState != null) {
            pendingUpdate = (AppUpdate.Release) savedInstanceState.getSerializable("pendingUpdate");
            pendingLocalReplacement = savedInstanceState.getString("pendingLocalReplacement");
            pendingAppRoutingTarget = (ProfileRulesTarget) savedInstanceState.getSerializable("pendingAppRoutingTarget");
        }
        if (autoUpdateSwitch.isChecked() && !SubscriptionUpdateJob.schedule(this, true)) {
            appPreferences().edit().putBoolean(SubscriptionUpdateJob.ENABLED, false).apply();
            autoUpdateSwitch.setChecked(false);
            showMessage("Android 无法安排订阅自动更新，请重新开启。");
        }
        if (savedInstanceState != null) settingsNavigation.restore(savedInstanceState);
        selectPage(savedInstanceState == null ? 0 : savedInstanceState.getInt("page", 0));
        render();
        worker.execute(this::refreshSubscriptionCatalog);
    }

    private void buildBackupSettings(LinearLayout backupPage) {
        LinearLayout backups = card(backupPage, 0);
        add(backups, label("备份与恢复", 16, TEXT, true), 0);
        add(backups, label("备份配置、订阅、应用分流、自定义分流、分类、节点收藏及偏好。支持密码加密，恢复前可预览。", 13, MUTED, false), 8);
        backupExportButton = button("导出备份", false);
        backupExportButton.setOnClickListener(view -> showBackupExport());
        backupImportButton = button("从备份恢复", false);
        backupImportButton.setOnClickListener(view -> {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(picker, IMPORT_BACKUP);
        });
        buttonRow(backups, backupExportButton, backupImportButton, 14);
        add(backups, label("恢复会替换备份范围内的数据，请先停止 TUN。系统授权、通知、图标、开机与热点设置保留本机选择。", 12, MUTED, false), 10);
        renderBackupButtons();
    }

    private void buildAbout(LinearLayout information) {
        AboutTabView about = new AboutTabView(this, information, appVersion(), LauncherIcon.current(this).drawable,
            new AboutTabView.Callbacks() {
                @Override public void onCheckAppUpdate() {
                    if (UpdateInstallReceiver.installing) return;
                    String version = appVersion();
                    if (background.updateCheck.start(BackgroundWork.DOWNLOADS, () -> AppUpdate.check(version))) {
                        showMessage("正在检查 App 更新…");
                        render();
                    }
                }
                @Override public void onOpenLink(String url) { openLink(url); }
                @Override public void onRefreshEnvironment() { refresh(); }
                @Override public void onOpenLogs() { execute("", () -> Module.run(Module.Command.LOGS, null)); }
                @Override public void onRunDiagnostics() {
                    if (background.diagnostics.running()) {
                        if (background.diagnostics.cancel()) showMessage("已取消诊断。");
                    } else runDiagnostics(null);
                }
                @Override public void onRepairDns() {
                    AlertDialog confirm = new AlertDialog.Builder(MainActivity.this)
                        .setTitle("修复本机 DNS 配置")
                        .setMessage("如果配置的 DNS 上游全部指向本机，将改用直连的公共加密 DNS。订阅、节点和分流规则会保留，运行中的 TUN 会短暂重连。")
                        .setNegativeButton("取消", null).setPositiveButton("修复", (dialog, which) ->
                            mutate("DNS 配置已修复。", true, () -> {
                                if (!new RoutingStore(MainActivity.this).repairDns()) throw new IOException("当前配置没有需要修复的纯本机 DNS 上游。");
                                return Module.status();
                            })).show();
                    BottomSheetHelper.styleAlert(confirm);
                }
            });
        aboutLogo = about.aboutLogo;
        checkAppUpdateButton = about.checkAppUpdateButton;
        refreshButton = about.refreshButton;
        logsButton = about.logsButton;
        diagnosticsButton = about.diagnosticsButton;
        repairDnsButton = about.repairDnsButton;
        renderAbout();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("page", selectedPage);
        state.putSerializable("pendingUpdate", pendingUpdate);
        state.putString("pendingLocalReplacement", pendingLocalReplacement);
        state.putSerializable("pendingAppRoutingTarget", pendingAppRoutingTarget);
        settingsNavigation.save(state);
        super.onSaveInstanceState(state);
    }

    @Override public Object onRetainNonConfigurationInstance() { return background; }

    @Override protected void onStart() {
        super.onStart();
        // Permissions and installed packages may have changed while outside the app.
        invalidateAppRouting();
        visible = true;
        networkObserver = new NetworkObserver(this, () -> {
            if (!visible || !appPreferences().getBoolean("connected", false)) return;
            if (isActive()) fastStatusUntil = SystemClock.elapsedRealtime() + 8000;
            ProxyNotificationService.connectionChanged(this);
            resetNetworkChecks();
            scheduleLatency(300);
            requestStatusRefresh();
        });
        confirmNextLatency = true;
        if (appPreferences().getBoolean("connected", false)) requestStatusRefresh();
        else if (status == null && appPreferences().contains(ExperimentalFeatures.KEY)
            && !ExperimentalFeatures.enabled(this)) refresh();
        scheduleLatency(0);
        warmAppRouting();
    }

    private boolean notificationEnabled() {
        return cachedNotificationEnabled;
    }

    private void refreshNotificationPreference() {
        Context appContext = getApplicationContext();
        worker.execute(() -> {
            boolean enabled = ProxyNotificationService.enabled(appContext);
            main.post(() -> {
                if (isDestroyed()) return;
                if (cachedNotificationEnabled != enabled) {
                    cachedNotificationEnabled = enabled;
                    render();
                }
            });
        });
    }

    private void sweepStaleCacheFiles() {
        Context appContext = getApplicationContext();
        worker.execute(() -> {
            java.io.File cache = appContext.getCacheDir();
            java.io.File[] files = cache == null ? null : cache.listFiles();
            if (files == null) return;
            long cutoff = System.currentTimeMillis() - 10 * 60_000L;
            for (java.io.File file : files) {
                String name = file.getName();
                if (((name.startsWith("minclash-module-") && name.endsWith(".zip"))
                    || (name.startsWith("minclash-update-") && name.endsWith(".apk")))
                    && file.lastModified() < cutoff) {
                    file.delete();
                }
            }
        });
    }

    private void toggleNotificationControl() {
        if (notificationEnabled()) {
            if (!ProxyNotificationService.setEnabled(this, false)) {
                showMessage("无法保存通知设置，请重试。");
                return;
            }
            cachedNotificationEnabled = false;
            ProxyNotificationService.sync(this, false);
            render();
        } else if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        } else {
            enableNotificationControl();
        }
    }

    private void enableNotificationControl() {
        if (!ProxyNotificationService.canShow(this)) {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            return;
        }
        if (!ProxyNotificationService.setEnabled(this, true)) {
            showMessage("无法保存通知设置，请重试。");
            return;
        }
        cachedNotificationEnabled = true;
        render();
        if (!Settings.canDrawOverlays(this)) showOverlayPermissionHelp(true);
    }

    private void openControlNotificationSettings() {
        String channel = ProxyNotificationChannels.ensure(this);
        try {
            startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()).putExtra(Settings.EXTRA_CHANNEL_ID, channel));
        } catch (android.content.ActivityNotFoundException error) {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
            catch (android.content.ActivityNotFoundException missing) { showMessage("此设备没有可用的通知设置入口。"); }
        }
    }

    private void showSubscriptionSettings() {
        trackManagement(SubscriptionSettingsDialog.show(this, appPreferences(), () -> {
            render();
            worker.execute(this::refreshSubscriptionCatalog);
            showMessage("订阅显示与提醒已保存。");
        }, this::requestSubscriptionNotifications));
    }

    private void requestSubscriptionNotifications() {
        SubscriptionReminders.createChannel(this);
        boolean missing = Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;
        if (missing && (!appPreferences().getBoolean("subscription_notification_permission_requested", false)
            || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            appPreferences().edit().putBoolean("subscription_notification_permission_requested", true).apply();
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQUEST_SUBSCRIPTION_NOTIFICATIONS);
            return;
        }
        try {
            subscriptionNotificationSettingsOpened = true;
            startActivity(new Intent(missing ? Settings.ACTION_APP_NOTIFICATION_SETTINGS : Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()).putExtra(Settings.EXTRA_CHANNEL_ID, SubscriptionReminders.CHANNEL));
        } catch (android.content.ActivityNotFoundException unavailable) {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
            catch (android.content.ActivityNotFoundException missingScreen) {
                subscriptionNotificationSettingsOpened = false;
                showMessage("此设备没有可用的通知设置入口。");
            }
        }
    }

    private void handleSubscriptionReminderIntent() {
        Intent intent = getIntent();
        if (resumed && intent.getBooleanExtra("background_connection_guide", false)) {
            intent.removeExtra("background_connection_guide");
            selectPage(2);
            settingsNavigation.show("background-guide");
        }
        if (!resumed || subscriptions == null || !SubscriptionReminders.ACTION_OPEN.equals(intent.getAction())) return;
        String key = intent.getStringExtra(SubscriptionReminders.EXTRA_KEY);
        intent.setAction(null);
        selectPage(1);
        SubscriptionCatalog.Entry entry = subscriptions.entries().stream()
            .filter(item -> SubscriptionReminders.key(item.address()).equals(key)).findFirst().orElse(null);
        if (entry == null) showMessage("此订阅已被移除。");
        else showUsage(entry);
    }

    private void showOverlayPermissionHelp(boolean mode) {
        boolean allowed = Settings.canDrawOverlays(this);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
            .setTitle(allowed ? "检查悬浮窗权限" : "允许悬浮窗")
            .setMessage(allowed
                ? "Android 当前已允许 MinClash 显示在其他应用上层。如果仍打不开，请在系统设置检查 MinClash 的悬浮窗权限和后台弹出限制，或点「重试」。"
                : "要从通知栏切换模式或节点，请在系统设置中选择 MinClash，开启「显示在其他应用上层」。")
            .setNegativeButton("稍后", null)
            .setPositiveButton(allowed ? "权限设置" : "去授权", (prompt, which) -> openOverlaySettings());
        if (allowed) {
            dialog.setNeutralButton("重试", (prompt, which) -> {
                if (!ProxyNotificationService.requestPanel(this, mode)) {
                    showMessage("请确认 TUN 正在运行且通知栏控制已开启，再从通知重试。");
                }
            });
        }
        AlertDialog shown = dialog.show();
        BottomSheetHelper.styleAlert(shown);
    }

    private void showBackgroundRunHelp() {
        boolean xiaomi = "Xiaomi".equalsIgnoreCase(Build.MANUFACTURER)
            || "Redmi".equalsIgnoreCase(Build.MANUFACTURER);
        AlertDialog.Builder help = new AlertDialog.Builder(this)
            .setTitle("允许通知在后台运行")
            .setMessage(xiaomi
                ? "请为 MinClash 开启「自启动」，并在「应用信息 → 省电策略」选择「无限制」。\n\n"
                    + "部分小米系统会在划掉后台时清理前台服务。允许自启动后，通知可在清理后自动恢复，期间可能短暂消失。"
                : "请在 MinClash 的应用信息中允许后台运行，并检查电池或省电限制。部分系统会在划掉后台时连同前台通知一起清理。")
            .setNegativeButton("关闭", null);
        if (xiaomi) {
            help.setPositiveButton("自启动设置", (dialog, which) -> openBackgroundSettings(true));
            help.setNeutralButton("应用信息", (dialog, which) -> openBackgroundSettings(false));
        } else {
            help.setPositiveButton("应用信息", (dialog, which) -> openBackgroundSettings(false));
        }
        AlertDialog shown = help.show();
        BottomSheetHelper.styleAlert(shown);
    }

    private void openBackgroundSettings(boolean autostart) {
        if (autostart) {
            try {
                startActivity(new Intent().setComponent(new android.content.ComponentName("com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity")));
                return;
            } catch (android.content.ActivityNotFoundException | SecurityException unavailable) { }
        }
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null)));
        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            showMessage("请在系统设置中打开 MinClash 的应用信息，允许自启动和后台运行。");
        }
    }

    private void openOverlaySettings() {
        try {
            startActivity(ProxyNotificationService.overlaySettings(this));
        } catch (android.content.ActivityNotFoundException unavailable) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); }
            catch (android.content.ActivityNotFoundException error) {
                showMessage("请在系统设置的特殊应用权限中允许 MinClash 显示在其他应用上层。");
            }
        }
    }

    @Override protected void onStop() {
        background.stopObserving();
        if (backgroundDialog != null) {
            backgroundDialog.dismiss();
            backgroundDialog = null;
        }
        if (networkObserver != null) { networkObserver.close(); networkObserver = null; }
        visible = false;
        statusRefreshRequested = false;
        main.removeCallbacks(poll);
        main.removeCallbacks(pollLatency);
        main.removeCallbacks(dismissMessage);
        dismissMessage.run();
        resetNetworkChecks();
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        trafficCard.setActive(selectedPage == 0);
        if (subscriptionNotificationSettingsOpened) {
            subscriptionNotificationSettingsOpened = false;
            worker.execute(this::refreshSubscriptionCatalog);
        }
        background.observe(main::post, this::deliverBackgroundResults);
        if (UpdateInstallReceiver.installing) {
            try {
                if (getPackageManager().getPackageInstaller().getMySessions().isEmpty()) {
                    UpdateInstallReceiver.installing = false;
                }
            } catch (RuntimeException ignored) { }
        }
        UpdateInstallReceiver.listen(this::onUpdateInstallResult);
        refreshNotificationPreference();
        if (appPreferences().getBoolean("connected", false)) requestStatusRefresh();
        render();
        Intent intent = getIntent();
        if (ProxyNotificationService.ACTION_OVERLAY_HELP.equals(intent.getAction())) {
            intent.setAction(null);
            selectPage(2);
            showOverlayPermissionHelp(intent.getBooleanExtra(ProxyNotificationService.EXTRA_MODE_PANEL, true));
        }
        deliverBackgroundResults();
        handleSubscriptionReminderIntent();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleSubscriptionReminderIntent();
    }

    @Override protected void onPause() {
        resumed = false;
        trafficCard.setActive(false);
        background.stopObserving();
        UpdateInstallReceiver.listen(null);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && settingsBackRegistered) getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(settingsBack);
        if (managementDialog != null) managementDialog.dismiss();
        if (policyDialog != null) policyDialog.dismiss();
        if (backupPasswordDialog != null) backupPasswordDialog.dismiss();
        if (backgroundDialog != null) backgroundDialog.dismiss();
        if (!isChangingConfigurations()) background.diagnostics.cancel();
        background.stopObserving();
        main.removeCallbacksAndMessages(null);
        routingIcons.close();
        networkWorker.shutdownNow();
        super.onDestroy();
    }

    private void addConnectionCard(LinearLayout overview) {
        connectionHeroCard = new ConnectionHeroCard(this, this::toggleTun);
        add(overview, connectionHeroCard, 6);
    }

    private void toggleTun() {
        if (status == null) { refresh(); return; }
        if (!status.installed()) {
            selectPage(2);
            settingsNavigation.show("module");
            return;
        }
        boolean stop = isActive();
        Context appContext = getApplicationContext();
        mutate("", true, () -> {
            Module.Status current = Module.status();
            if (stop != current.active()) return current;
            if (!stop) {
                if (RoutingMutations.recoverPending(appContext)) refreshSubscriptionCatalog();
                ExperimentalFeatures.reconcile(appContext, Module.status());
            }
            Module.run(stop ? Module.Command.STOP : Module.Command.START, null);
            if (stop) refreshSubscriptionCatalog();
            return Module.status();
        });
    }

    private void addNetworkCheckCard(LinearLayout overview) {
        networkCheckCard = new NetworkCheckCard(this,
            () -> startActivity(new Intent(this, ServiceCheckActivity.class)),
            () -> checkNetwork(true),
            () -> selectPage(3));
        add(overview, networkCheckCard, 12);
    }

    private void scheduleLatency(long delay) {
        main.removeCallbacks(pollLatency);
        if (visible && selectedPage == 0) main.postDelayed(pollLatency, delay);
    }

    private void checkNetwork(boolean manual) {
        if (!visible || selectedPage != 0 || networkChecksPending != 0) return;
        if (busy) {
            scheduleLatency(2500);
            return;
        }
        if (!hasProxyControl(status)) return;
        main.removeCallbacks(pollLatency);
        int generation = ++networkCheckGeneration;
        networkChecksPending = NetworkCheck.values().length;
        googleReachable = false;
        cloudflareReachable = false;
        nodeLatencyAvailable = false;
        boolean confirm = !manual && confirmNextLatency;
        if (confirm) confirmNextLatency = false;
        updateNetworkCheckAction();
        for (NetworkCheck target : NetworkCheck.values()) {
            if (manual || networkCheckCard.currentText(target).equals("—")) {
                showNetworkResult(target, "测速中", MUTED);
            }
        }
        measureNetworkTarget(generation, "DIRECT", NetworkCheck.BAIDU, confirm);
        if (!manual && proxySummary != null) {
            measureProxyTargets(generation, proxySummary.probeOutlet(), confirm);
            return;
        }
        networkWorker.execute(() -> {
            if (generation != networkCheckGeneration) return;
            String node = null;
            try { node = Controller.overview().probeOutlet(); }
            catch (Exception ignored) { }
            String outlet = node;
            main.post(() -> {
                if (isDestroyed() || generation != networkCheckGeneration) return;
                if (!visible || selectedPage != 0) {
                    resetNetworkChecks();
                    return;
                }
                measureProxyTargets(generation, outlet, confirm);
            });
        });
    }

    private void measureProxyTargets(int generation, String outlet, boolean confirm) {
        nodeLatencyAvailable = outlet != null;
        for (NetworkCheck target : NetworkCheck.values()) {
            if (target == NetworkCheck.BAIDU) continue;
            if (outlet == null) finishNetworkCheck(generation, target, -1);
            else measureNetworkTarget(generation, outlet, target, confirm);
        }
    }

    private void measureNetworkTarget(int generation, String outlet, NetworkCheck target, boolean confirm) {
        networkWorker.execute(() -> {
            if (generation != networkCheckGeneration) return;
            int delay;
            try { delay = Controller.testDelay(outlet, target); }
            catch (Exception ignored) { delay = 0; }
            int result = delay;
            main.post(() -> {
                if (isDestroyed() || generation != networkCheckGeneration) return;
                if (!confirm || result > 0 || !visible || selectedPage != 0) {
                    finishNetworkCheck(generation, target, result);
                    return;
                }
                showNetworkResult(target, "复测中", MUTED);
                main.postDelayed(() -> {
                    if (isDestroyed() || generation != networkCheckGeneration) return;
                    if (visible && selectedPage == 0) measureNetworkTarget(generation, outlet, target, false);
                    else finishNetworkCheck(generation, target, result);
                }, 1200);
            });
        });
    }

    private void finishNetworkCheck(int generation, NetworkCheck target, int delay) {
        if (isDestroyed() || generation != networkCheckGeneration) return;
        boolean reachable = delay > 0;
        if (target == NetworkCheck.GOOGLE) googleReachable = reachable;
        if (target == NetworkCheck.CLOUDFLARE) cloudflareReachable = reachable;
        int color = !reachable ? (delay < 0 ? MUTED : AMBER) : delay < 200 ? MINT : delay < 500 ? AMBER : RED;
        showNetworkResult(target, reachable ? delay + " ms" : delay < 0 ? "—" : "失败", color);
        if (--networkChecksPending == 0) {
            updateNetworkCheckAction();
            boolean foreignUnavailable = nodeLatencyAvailable && !googleReachable && !cloudflareReachable;
            if (hasProxyControl(status) && foreignUnavailable) {
                networkCheckCard.showWarning("节点的 Google 和 Cloudflare 测速均未通过 · 点此查看诊断");
            } else {
                networkCheckCard.showWarning("");
            }
            scheduleLatency(foreignUnavailable ? 30_000 : 60_000);
        }
    }

    private void resetNetworkChecks() {
        networkCheckGeneration++;
        networkChecksPending = 0;
        confirmNextLatency = true;
        networkCheckCard.showWarning("");
        for (NetworkCheck target : NetworkCheck.values()) showNetworkResult(target, "—", MUTED);
        updateNetworkCheckAction();
    }

    private void updateNetworkCheckAction() {
        boolean available = hasProxyControl(status);
        networkCheckCard.updateAction(available && !busy && networkChecksPending == 0, networkChecksPending != 0);
    }

    private void showNetworkResult(NetworkCheck target, String value, int color) {
        networkCheckCard.showResult(target, value, color);
    }

    private void refresh() {
        Context appContext = getApplicationContext();
        mutate("", () -> {
            Module.Status current = Module.status();
            try {
                if (RoutingMutations.recoverPending(appContext)) current = Module.status();
                return ExperimentalFeatures.reconcile(appContext, current);
            }
            catch (Exception error) {
                main.post(() -> {
                    if (isDestroyed()) return;
                    if (error instanceof RoutingStore.RecoveryPending || error instanceof BackupStore.RecoveryPending) {
                        showMessage(error.getMessage());
                        if (error instanceof RoutingStore.RecoveryPending pending && pending.conflict) showRoutingRecoveryConflict();
                    } else {
                        showMessage("关闭开发中功能时遇到问题，请在检测环境后重试。\n" + error.getMessage());
                    }
                });
                return Module.status();
            }
        });
    }

    private void pollStatus() {
        if (!visible || busy || polling) return;
        statusRefreshRequested = false;
        if (status == null) {
            refresh();
            return;
        }
        // A background status check must not change the controls' enabled state.
        polling = true;
        boolean fastRefresh = SystemClock.elapsedRealtime() < fastStatusUntil;
        boolean overview = selectedPage == 0;
        Context appContext = getApplicationContext();
        worker.execute(() -> {
            try {
                Module.Status updated = fastRefresh ? Module.status() : RuntimeStatusCache.read(appContext);
                Controller.Overview summary = overview ? readProxySummary(updated) : null;
                main.post(() -> {
                    if (isDestroyed()) return;
                    polling = false;
                    if (!busy) checkNetworkAfterStatus(updated, summary, false);
                    status = updated;
                    if (overview || !hasProxyControl(updated)) proxySummary = summary;
                    render();
                    schedulePoll();
                    deliverBackgroundResults();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isDestroyed()) return;
                    polling = false;
                    if (!busy) showMessage(error.getMessage() == null
                        ? "状态刷新失败，请重新检测环境。" : error.getMessage());
                    schedulePoll();
                });
            }
        });
    }

    private void requestStatusRefresh() {
        if (!visible) return;
        statusRefreshRequested = true;
        schedulePoll();
    }

    private void schedulePoll() {
        main.removeCallbacks(poll);
        if (!visible || busy || polling) return;
        if (statusRefreshRequested) {
            main.post(poll);
            return;
        }
        // Root's boot service, a tile, or a repair can start TUN while this screen says stopped.
        if (status != null && status.installed()) main.postDelayed(poll, statusPollDelay());
    }

    private long statusPollDelay() {
        if (SystemClock.elapsedRealtime() < fastStatusUntil) return 1000;
        return switch (status.phase()) {
            case STARTING, RETRYING, DEGRADED -> 4000;
            default -> selectedPage == 0 ? 8000 : 20_000;
        };
    }

    private static boolean hasProxyControl(Module.Status status) {
        return status != null && status.running() && status.control;
    }

    private static Controller.Overview readProxySummary(Module.Status status) {
        if (!hasProxyControl(status)) return null;
        try { return Controller.overview(); }
        catch (Exception error) { return null; }
    }

    private void refreshSubscriptionCatalog() {
        Context appContext = getApplicationContext();
        try {
            record CatalogView(SubscriptionCatalog.Snapshot subscriptions, List<RoutingStore.LocalProfile> locals,
                               RoutingStore.PrivateNodesSettings privateNodes) {}
            CatalogView loaded = RoutingMutations.run(appContext, () -> {
                RoutingMutations.recoverPending(appContext);
                RoutingStore routing = new RoutingStore(appContext);
                SubscriptionCatalog.Snapshot catalog = subscriptionCatalog.load();
                return new CatalogView(catalog, routing.localProfileEntries(), routing.privateNodesSettings(catalog.activeAddress()));
            });
            SubscriptionReminders.reconcile(appContext, loaded.subscriptions());
            main.post(() -> {
                if (isDestroyed()) return;
                subscriptions = loaded.subscriptions();
                localProfiles = loaded.locals();
                privateNodesSettings = loaded.privateNodes();
                render();
                handleSubscriptionReminderIntent();
            });
        } catch (Exception error) {
            main.post(() -> {
                if (isDestroyed()) return;
                if (subscriptions == null) subscriptionSummary.setText("无法读取订阅列表");
                showMessage(error instanceof BackupStore.RecoveryPending || error instanceof RoutingStore.RecoveryPending
                    ? error.getMessage() : "无法读取订阅列表。");
                if (error instanceof RoutingStore.RecoveryPending pending && pending.conflict) showRoutingRecoveryConflict();
            });
        }
    }

    private boolean recoveryConflictShown;

    private void showRoutingRecoveryConflict() {
        if (!visible || recoveryConflictShown) return;
        recoveryConflictShown = true;
        AlertDialog conflict = new AlertDialog.Builder(this).setTitle("配置已被其他操作修改")
            .setMessage("可以结束上次配置变更的恢复，保留手机上的现有配置。App 里的规则可能和模块不同，后续导入或订阅更新将按 App 规则重新生成配置。")
            .setNegativeButton("稍后", null)
            .setPositiveButton("保留现有配置", (dialog, which) ->
                mutate("已结束上次配置恢复。", () -> {
                    new RoutingStore(this).discardConflictedPending();
                    refreshSubscriptionCatalog();
                    return Module.status();
                }))
            .show();
        BottomSheetHelper.styleAlert(conflict);
    }

    private String appVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException error) { throw new IllegalStateException(error); }
    }

    private long appVersionCode() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode(); }
        catch (PackageManager.NameNotFoundException error) { throw new IllegalStateException(error); }
    }

    private void showAppUpdate(AppUpdate.Release release) {
        showMessage("");
        if (release == null) {
            background.updateCheck.clearResult();
            showMessage("当前已是最新版本 " + appVersion() + "。");
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "发现新版 MinClash " + release.version(), "可在 App 内下载并安装"))
            .setMessage(release.notes().isEmpty() ? "下载完成后，由 Android 确认安装。" : release.notes())
            .setNegativeButton("稍后", (d, which) -> dismissBackgroundResult(background.updateCheck))
            .setPositiveButton("下载并安装", (d, which) -> {
                dismissBackgroundResult(background.updateCheck);
                startAppUpdate(release);
            }).setOnCancelListener(d -> dismissBackgroundResult(background.updateCheck)).show();
        BottomSheetHelper.styleAlert(dialog);
        backgroundDialog = dialog;
    }

    private void startAppUpdate(AppUpdate.Release release) {
        if (UpdateInstallReceiver.installing || background.updateDownload.running()
            || background.updateDownload.outcome() != null) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            pendingUpdate = release;
            try {
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())), UPDATE_INSTALL_PERMISSION);
                showMessage("请允许 MinClash 安装应用，返回后继续下载。");
            } catch (android.content.ActivityNotFoundException error) {
                pendingUpdate = null;
                showMessage("系统没有提供允许安装应用的设置入口。");
            }
            return;
        }
        showMessage("正在下载新版 MinClash…");
        UpdateInstallReceiver.installing = true;
        Context context = getApplicationContext();
        background.updateDownload.start(BackgroundWork.DOWNLOADS, () -> {
            try { AppUpdate.downloadAndInstall(context, release); }
            catch (Exception error) {
                UpdateInstallReceiver.installing = false;
                throw error;
            }
            return null;
        });
        render();
    }

    private void dismissBackgroundResult(RetainedTask<?> task) {
        task.clearResult();
        if (task == background.preview) {
            background.editedPreview = null;
            background.copiedPreviewRules = false;
        }
        backgroundDialog = null;
        main.post(this::deliverBackgroundResults);
    }

    private boolean showBackgroundError(RetainedTask<?> task) {
        RetainedTask.Outcome<?> outcome = task.outcome();
        if (outcome == null || outcome.error() == null) return false;
        if (task == background.updateDownload) UpdateInstallReceiver.installing = false;
        Exception error = outcome.error();
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("操作未完成")
            .setMessage(error.getMessage() == null ? "操作失败，请重试。" : error.getMessage())
            .setNegativeButton("关闭", (view, which) -> dismissBackgroundResult(task))
            .setOnCancelListener(view -> dismissBackgroundResult(task));
        if (error instanceof Subscription.NetworkFailure failure) {
            dialog.setPositiveButton("诊断网络", (view, which) -> {
                dismissBackgroundResult(task);
                runDiagnostics(failure);
            });
        }
        AlertDialog shown = dialog.show();
        BottomSheetHelper.styleAlert(shown);
        backgroundDialog = shown;
        return true;
    }

    private void deliverBackgroundResults() {
        if (!resumed || isDestroyed()) return;
        if (background.backupRestoring && !background.backup.running() && background.backup.outcome() != null) {
            background.backupRestoring = false;
            busy = false;
            invalidateAppRouting();
            worker.execute(this::refreshSubscriptionCatalog);
            autoUpdateSwitch.setChecked(appPreferences().getBoolean(SubscriptionUpdateJob.ENABLED, false));
        }
        render();
        if (busy || backgroundDialog != null || managementDialog != null && managementDialog.isShowing()) return;
        var saved = background.subscriptionSave.outcome();
        if (saved != null && saved.error() == null) {
            background.subscriptionSave.clearResult();
            worker.execute(this::refreshSubscriptionCatalog);
            showMessage("订阅已保存。");
        }
        if (showBackgroundError(background.usage) || showBackgroundError(background.backup) || showBackgroundError(background.updateDownload) || showBackgroundError(background.preview)
            || showBackgroundError(background.subscriptionSave) || showBackgroundError(background.updateCheck)) {
            render();
            return;
        }
        if (background.updateDownload.outcome() != null) background.updateDownload.clearResult();
        if (background.usage.outcome() != null) {
            BackgroundWork.UsageResult result = background.usage.outcome().value();
            AlertDialog shown = usageDialog(result.entry(), result.value(), () -> dismissBackgroundResult(background.usage));
            backgroundDialog = shown;
            worker.execute(this::refreshSubscriptionCatalog);
            return;
        }
        if (background.backup.outcome() != null) {
            showBackupResult(background.backup.outcome().value());
            return;
        }
        if (background.preview.outcome() != null) {
            if (status == null) return;
            showProfilePreview(background.preview.outcome().value());
        }
        else if (background.updateCheck.outcome() != null) showAppUpdate(background.updateCheck.outcome().value());
        else if (selectedPage == 3) showReadyDiagnostic();
        render();
    }

    private void onUpdateInstallResult(Intent result) {
        int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation = result.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirmation != null) {
                try {
                    showMessage("请在系统安装界面确认更新。");
                    startActivity(confirmation);
                    return;
                } catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
            }
            UpdateInstallReceiver.installing = false;
            showMessage("无法打开 Android 安装界面。");
        } else {
            showMessage(switch (status) {
                case PackageInstaller.STATUS_SUCCESS -> "App 更新已安装。";
                case PackageInstaller.STATUS_FAILURE_ABORTED -> "安装已取消。";
                case PackageInstaller.STATUS_FAILURE_CONFLICT -> "无法覆盖安装，请确认新旧 APK 使用同一签名。";
                case PackageInstaller.STATUS_FAILURE_STORAGE -> "安装失败，设备可用存储空间不足。";
                default -> "Android 安装更新失败，请检查安装权限后重试。";
            });
        }
        render();
    }

    private void openLink(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (android.content.ActivityNotFoundException error) {
            showMessage("未找到可打开链接的应用，请安装浏览器后重试。");
        }
    }

    private void showModuleReleaseNotes() {
        AlertDialog shown = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "模块更新内容", null))
            .setMessage(moduleReleaseNotes.message(bundledModule, status))
            .setPositiveButton("关闭", null).show();
        BottomSheetHelper.asBottomSheet(shown);
        trackManagement(shown);
    }

    private void confirmStandaloneRemoval() {
        AlertDialog shown = new AlertDialog.Builder(this).setTitle("移除 SKRoot 独立安装")
            .setMessage("移除独立程序并关闭其开机自启，保留配置与订阅。请先停止 TUN 并关闭热点共享代理。")
            .setNegativeButton("取消", null).setPositiveButton("移除", (dialog, which) ->
                mutate("已移除独立安装。", () -> {
                    BundledModule.removeStandalone(this);
                    NotificationRestoreReceiver.setStandaloneBoot(this, false);
                    return Module.status();
                })).show();
        BottomSheetHelper.styleAlert(shown);
        trackManagement(shown);
    }

    private void confirmInstall(boolean standalone) {
        boolean replacePending = status != null && status.pendingUpdateAvailable(bundledModule.revision());
        boolean update = replacePending || status != null && status.updateAvailable(bundledModule.revision());
        String installExplanation = standalone
            ? "适用于已授权 su -c 的 SKRoot Lite、Pro 和 Skroot-Next。直接安装到 /data/adb/minclash/standalone，保留配置，无需重启。请先停止 TUN 并关闭热点共享代理。独立模式可在解锁后自启，不支持应用防泄漏。卸载 App 前请先在此移除独立安装。"
            : replacePending
            ? "将待生效的 " + status.pendingVersion + " 更新为内置模块 " + bundledModule.version()
                + "。安装完成后，重启一次即可启用新版。"
            : "通过 Root 管理器安装模块，保留已有配置。安装完成后，请手动重启手机使其生效。";
        AlertDialog shown = new AlertDialog.Builder(this).setTitle(standalone ? "SKRoot 独立安装" : update ? "确认更新模块" : "确认安装模块")
            .setMessage(installExplanation + "\n\n" + moduleReleaseNotes.message(bundledModule, status))
            .setNegativeButton("取消", null).setPositiveButton(update ? "更新" : "安装", (dialog, which) -> {
                showMessage("正在安装内置模块，请稍候…");
                mutate(standalone ? "独立安装完成，可直接使用。" : "模块安装完成，重启手机后生效。", () -> {
                    Module.Status before = Module.status();
                    if (before.functionalRevision() > bundledModule.revision()) {
                        throw new IOException("检测到更新的模块，请刷新模块状态。");
                    }
                    boolean replacing = before.hasPendingModule();
                    if (replacing && !before.pendingUpdateAvailable(bundledModule.revision())) {
                        throw new IOException("待生效模块状态已变化，请刷新模块状态。");
                    }
                    if (bundledModule.rustOnly() && before.profile) Profile.checkRustOnlyTun(Module.readProfile());
                    if (standalone && (before.active() || before.hotspotEnabled)) {
                        throw new IOException("请先停止 TUN 并关闭热点共享代理。");
                    }
                    BundledModule.install(this, standalone);
                    Module.Status after = Module.status();
                    if (standalone) {
                        if (!after.appManaged || after.functionalRevision() != bundledModule.revision())
                            throw new IOException("无法确认独立安装状态，请刷新后查看。");
                        NotificationRestoreReceiver.setStandaloneBoot(this, after.boot);
                    }
                    if (replacing && (after.pendingFunctionalRevision() != bundledModule.revision()
                        || !after.pendingVersion.equals(bundledModule.version()))) {
                        throw new IOException("暂未确认新版已暂存，请在 Root 管理器核对待生效版本后再重启。");
                    }
                    return after;
                });
            }).show();
        BottomSheetHelper.styleAlert(shown);
        trackManagement(shown);
    }

    private void exportModule() {
        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        picker.setType("application/zip");
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.putExtra(Intent.EXTRA_TITLE, "MinClash-Root-v" + bundledModule.version()
            + (bundledModule.rustOnly() ? "-rust.zip" : ".zip"));
        startActivityForResult(picker, EXPORT_MODULE);
    }

    private void showSubscriptions() {
        if (subscriptions == null || busy || savingSubscription()) return;
        List<SubscriptionCatalog.Entry> entries = subscriptions.entries();
        if (entries.isEmpty()) {
            promptSubscription();
            return;
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "管理订阅", "点击订阅切换、更新或配置规则"))
            .setNegativeButton("关闭", null).setPositiveButton("添加订阅", (view, which) -> promptSubscription());
        AppUi.Summaries adapter = ui.new Summaries();
        List<AppUi.Summary> rows = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            SubscriptionCatalog.Entry entry = entries.get(i);
            String update = SubscriptionUpdateStatus.load(appPreferences(), entry.address()).summary(this);
            String usage = SubscriptionUsage.load(appPreferences(), entry.address()).summary();
            rows.add(new AppUi.Summary(entry.name(), update + "\n" + usage,
                entry.address().equals(subscriptions.activeAddress()) ? "当前使用" : "", i));
        }
        adapter.set(rows);
        dialog.setAdapter(adapter, (view, index) -> {
            AppUi.Summary row = adapter.getItem(index);
            if (row != null) showSubscriptionActions(entries.get(row.sourceIndex()));
        });
        AlertDialog shown = dialog.show();
        trackManagement(shown);
        ui.styleList(shown);
        BottomSheetHelper.asBottomSheet(shown);
    }

    private void trackManagement(AlertDialog dialog) {
        trackManagement(dialog, () -> {});
    }

    private void trackManagement(AlertDialog dialog, Runnable onDismiss) {
        if (managementDialog != null && managementDialog != dialog) managementDialog.dismiss();
        managementDialog = dialog;
        trackDialog(dialog);
        dialog.setOnDismissListener(view -> {
            if (managementDialog == dialog) managementDialog = null;
            onDismiss.run();
            main.post(this::deliverBackgroundResults);
        });
    }

    private void showSubscriptionActions(SubscriptionCatalog.Entry entry) {
        ProfileRulesTarget target = new ProfileRulesTarget(entry.name(), entry.address(), true);
        boolean active = entry.address().equals(subscriptions.activeAddress());
        boolean failed = SubscriptionUpdateStatus.load(appPreferences(), entry.address()).failed();
        String use = active ? (failed ? "重试更新订阅" : "更新订阅") : "切换到此订阅";
        String download = failed ? "重试下载并切换" : "下载最新配置并切换";
        List<String> actions = new ArrayList<>();
        if (canPreviewProfile()) {
            actions.add(use);
            if (!active) actions.add(download);
        }
        actions.add("管理 YAML 规则");
        actions.add("私人节点");
        actions.add("应用分流");
        actions.add("重命名");
        actions.add("流量与有效期");
        if (!active) actions.add("删除");
        AlertDialog actionsDialog = new AlertDialog.Builder(this).setTitle(entry.name())
            .setItems(actions.toArray(new String[0]), (dialog, index) -> {
                String action = actions.get(index);
                switch (action) {
                    case "管理 YAML 规则" -> openYamlRules(target);
                    case "私人节点" -> openPrivateNodes(entry, target);
                    case "应用分流" -> openAppRouting(target);
                    case "流量与有效期" -> showUsage(entry);
                    case "重命名" -> renameSubscription(entry);
                    case "删除" -> {
                        AlertDialog confirm = new AlertDialog.Builder(this).setTitle("删除订阅")
                            .setMessage("删除「" + entry.name() + "」及其私人节点和个人规则？")
                            .setNegativeButton("取消", null).setPositiveButton("删除", (view, which) -> deleteSubscription(entry)).show();
                        BottomSheetHelper.styleAlert(confirm);
                        trackManagement(confirm);
                    }
                    default -> activateSubscription(entry, !active && !action.equals(download));
                }
            }).setNegativeButton("返回", (dialog, which) -> showSubscriptions()).show();
        trackManagement(actionsDialog);
        BottomSheetHelper.asBottomSheet(actionsDialog);
    }

    private void openPrivateNodes(SubscriptionCatalog.Entry entry, ProfileRulesTarget target) {
        execute("", () -> RoutingMutations.run(this, () -> new PrivateNodesScreen(entry, readRulesProfile(target))));
    }

    private void buildPrivateNodesSettings(LinearLayout page) {
        LinearLayout controls = card(page, 0);
        privateNodesSwitch = new Switch(this);
        privateNodesSwitch.setText("启用私人节点");
        ui.styleSwitch(privateNodesSwitch);
        privateNodesSwitch.setOnCheckedChangeListener((view, enabled) -> {
            if (updatingSwitch || busy || subscriptions == null || privateNodesSettings == null
                || enabled == privateNodesSettings.enabled()) return;
            String address = subscriptions.activeAddress();
            boolean hasNodes = privateNodesSettings.hasNodes();
            mutate(enabled ? "私人节点已开启。" : "私人节点已关闭。", hasNodes, () -> {
                try {
                    new RoutingStore(this).setPrivateNodesEnabled(address, enabled);
                    return hasNodes ? Module.status() : null;
                } finally {
                    refreshSubscriptionCatalog();
                }
            });
        });
        add(controls, privateNodesSwitch, 0);
        privateNodesSummary = label("请先下载并使用一份订阅", 13, MUTED, false);
        add(controls, privateNodesSummary, 6);
        editPrivateNodesButton = button("编辑当前订阅的私人节点", false);
        editPrivateNodesButton.setOnClickListener(view -> {
            SubscriptionCatalog.Entry entry = subscriptions == null ? null : subscriptions.active();
            if (entry != null) openPrivateNodes(entry, new ProfileRulesTarget(entry.name(), entry.address(), true));
        });
        add(controls, editPrivateNodesButton, 12);
        add(controls, label("关闭后，「私人出口」会隐藏。使用该出口的受保护应用会暂停联网，规则模式下分流到该出口的流量也会暂停。",
            13, MUTED, false), 10);

        LinearLayout guide = card(page, 14);
        add(guide, label("怎么让一个应用走私人节点？", 16, TEXT, true), 0);
        add(guide, label("节点是你购买的代理。添加后，「私人出口」会把这些节点放在一个列表里，方便你手动选一个。",
            13, MUTED, false), 8);
        add(guide, label("开启开关，再点「编辑当前订阅的私人节点」。粘贴服务商提供的 Mihomo / Clash 节点 YAML，例如配置文件中 proxies 开头的节点列表。",
            13, TEXT, false), 12);
        TextView example = label("proxies:\n  - name: 示例节点\n    type: socks5\n    server: proxy.example.com\n    port: 1080",
            12, MUTED, false);
        example.setTypeface(android.graphics.Typeface.MONOSPACE);
        example.setPadding(dp(12), dp(10), dp(12), dp(10));
        example.setBackground(ui.outlined(SURFACE_ALT, 12, BORDER, dp(1)));
        add(guide, example, 8);
        add(guide, label("上面只演示格式。请粘贴服务商给你的完整节点内容。", 12, MUTED, false), 6);
        add(guide, label("在「概览」启动 TUN，切到规则模式。打开「代理组与节点 → 私人出口」，选中你想用的节点。",
            13, TEXT, false), 10);
        add(guide, label("在「配置 → 应用分流」找到要单独使用的应用，选择「私人出口」并保存。重新打开该应用，让它用新出口建立连接。",
            13, TEXT, false), 10);
        add(guide, label("普通应用继续按订阅规则联网，订阅刷新会保留私人节点。只有分享链接时，可以向服务商索取 Mihomo / Clash YAML。",
            13, MUTED, false), 12);
    }

    private void showPrivateNodes(PrivateNodesScreen screen) {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(8), dp(20), dp(12));
        add(form, label("粘贴 Mihomo 节点 YAML。订阅刷新后仍会保留，可在应用分流中选择「私人出口」。清空后保存可移除节点。",
            13, MUTED, false), 0);
        if (!screen.profile().state().privateNodesEnabled()) {
            add(form, label("保存后，可在「设置 → 私人节点」为当前订阅开启。", 13, MUTED, false), 8);
        }
        EditText input = subscriptionInput("粘贴单个节点或 proxies 列表", InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHorizontallyScrolling(false);
        input.setMinLines(5);
        input.setMaxLines(10);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setTypeface(android.graphics.Typeface.MONOSPACE);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setText(screen.profile().state().privateNodes());
        add(form, input, 12);
        TextView feedback = label("", 13, TEXT, false);
        feedback.setVisibility(View.GONE);
        add(form, feedback, 8);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "私人节点", screen.entry().name()))
            .setView(scroll)
            .setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.show();
        BottomSheetHelper.asBottomSheet(dialog);
        trackManagement(dialog);
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(view -> {
            if (busy) return;
            String yaml = input.getText().toString();
            feedback.setText("正在保存私人节点…");
            feedback.setVisibility(View.VISIBLE);
            save.setEnabled(false);
            input.setEnabled(false);
            dialog.setCancelable(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            mutate("", screen.profile().active(), () -> {
                try {
                    new RoutingStore(this).savePrivateNodes(screen.profile(), yaml);
                    return screen.profile().active() ? Module.status() : null;
                } finally {
                    refreshSubscriptionCatalog();
                }
            }, error -> {
                if (error == null || error instanceof RoutingStore.SelectionRestoreFailure) {
                    dialog.dismiss();
                    showMessage(error == null ? "私人节点已保存。" : error.getMessage());
                    return;
                }
                feedback.setText(error.getMessage() == null ? "无法保存私人节点，请重试。" : error.getMessage());
                save.setEnabled(true);
                input.setEnabled(true);
                dialog.setCancelable(true);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
            });
        });
    }

    private void showUsage(SubscriptionCatalog.Entry entry) {
        trackManagement(usageDialog(entry, SubscriptionUsage.load(appPreferences(), entry.address()), null));
    }

    private AlertDialog usageDialog(SubscriptionCatalog.Entry entry, SubscriptionUsage usage, Runnable dismiss) {
        LinearLayout form = ui.column(); form.setPadding(dp(20), dp(6), dp(20), dp(8));
        SubscriptionCard card = new SubscriptionCard(this, null, null, null);
        boolean current = subscriptions != null && entry.address().equals(subscriptions.activeAddress());
        card.bind(entry, usage, appPreferences(), System.currentTimeMillis(), false, current);
        ui.add(form, card, 0);
        Button retry = null;
        if (SubscriptionUpdateStatus.load(appPreferences(), entry.address()).failed() && canPreviewProfile()) {
            retry = ui.button(current ? "重试更新订阅" : "重试下载并切换");
            ui.add(form, retry, 10);
        }
        TextView transfer = ui.label("上传  " + SubscriptionUsage.bytes(usage.upload())
            + "\n下载  " + SubscriptionUsage.bytes(usage.download()), 13, TEXT, false);
        ui.tnum(transfer);
        ui.add(form, transfer, 14);
        ui.add(form, ui.label(usage.checkedAt() == 0 ? "点击刷新读取服务商用量，不会切换订阅或应用配置。"
            : "服务商返回的最近一次快照，不是实时流量。缺失字段明确标注；总额 0 不推断是否不限量。", 11, MUTED, false), 10);
        ScrollView scroll = new ScrollView(this); scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "流量与有效期", entry.name()))
            .setView(scroll)
            .setNegativeButton("关闭", (view, which) -> { if (dismiss != null) dismiss.run(); })
            .setOnCancelListener(view -> { if (dismiss != null) dismiss.run(); })
            .setNeutralButton("显示与提醒", (view, which) -> { if (dismiss != null) dismiss.run(); showSubscriptionSettings(); })
            .setPositiveButton("刷新用量", (view, which) -> { if (dismiss != null) dismiss.run(); refreshUsage(entry); }).show();
        BottomSheetHelper.asBottomSheet(dialog);
        if (retry != null) retry.setOnClickListener(view -> {
            if (dismiss != null) dismiss.run();
            dialog.dismiss();
            activateSubscription(entry, false);
        });
        return dialog;
    }

    private void refreshUsage(SubscriptionCatalog.Entry entry) {
                if (background.usage.running() || background.usage.outcome() != null) { showMessage("正在读取另一份订阅用量，请稍后重试。"); return; }
                Context context = getApplicationContext();
                DownloadRequest request = new DownloadRequest();
                boolean started = background.usage.start(BackgroundWork.DOWNLOADS, () -> {
                    try (request) {
                    SubscriptionUsage usage = Subscription.usage(entry.address(), request);
                    return worker.submit(() -> {
                        request.seal();
                        SharedPreferences prefs = context.getSharedPreferences("MainActivity", MODE_PRIVATE);
                        SubscriptionCatalog catalog = new SubscriptionCatalog(prefs, new RoutingStore(context));
                        if (catalog.load().entries().stream().noneMatch(saved -> saved.address().equals(entry.address()))) {
                            throw new IOException("此订阅已被移除，未保存用量。");
                        }
                        SubscriptionUsage latest = usage.saveLatest(prefs, entry.address());
                        SubscriptionReminders.reconcile(context, catalog.load());
                        return new BackgroundWork.UsageResult(entry, latest);
                    }).get();
                    }
                }, request::cancel);
                if (!started) request.close();
                showMessage("正在读取服务商用量，不会切换或应用配置…");
                render();
    }

    private void cancelSubscriptionRequest(RetainedTask<?> task) {
        showMessage(task.cancel() ? "订阅请求已取消。" : "下载已完成，正在整理结果，请稍候。");
        render();
    }

    private EditText subscriptionInput(String hint, int inputType) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setTextColor(TEXT);
        input.setHintTextColor(SUBTLE);
        input.setTextSize(14);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setMinHeight(dp(48));
        input.setBackground(ui.inputSurface());
        input.setInputType(inputType);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        return input;
    }

    private void promptSubscription() {
        EditText nameInput = subscriptionInput("订阅名称（留空自动识别）", InputType.TYPE_CLASS_TEXT);
        EditText input = subscriptionInput("https://", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        Button paste = button("粘贴", false);
        paste.setContentDescription("粘贴订阅链接");
        paste.setOnClickListener(view -> pasteSubscriptionLink(input));
        LinearLayout linkRow = new LinearLayout(this);
        linkRow.setGravity(Gravity.CENTER_VERTICAL);
        linkRow.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams pasteLayout = new LinearLayout.LayoutParams(-2, -2);
        pasteLayout.setMarginStart(dp(8));
        linkRow.addView(paste, pasteLayout);
        LinearLayout content = column();
        content.setPadding(dp(20), dp(4), dp(20), dp(4));
        add(content, label("粘贴机场提供的 HTTPS 格式 Clash / Mihomo 订阅链接。\n" + Subscription.PROXY_HINT, 13, MUTED, false), 0);
        add(content, linkRow, 12);
        add(content, nameInput, 10);
        boolean canActivate = canPreviewProfile();
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "添加订阅", "导入 Clash / Mihomo 订阅"))
            .setView(content).setNegativeButton("取消", null).setPositiveButton(canActivate ? "保存并启用" : "保存", null);
        if (canActivate) builder.setNeutralButton("仅保存", null);
        AlertDialog dialog = builder.show();
        BottomSheetHelper.asBottomSheet(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> addSubscription(dialog, nameInput, input, canActivate));
        trackManagement(dialog);
        if (canActivate) dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            .setOnClickListener(view -> addSubscription(dialog, nameInput, input, false));
    }

    private void pasteSubscriptionLink(EditText input) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0) {
            ClipData.Item item = clip.getItemAt(0);
            CharSequence value = item.getText();
            Uri uri = item.getUri();
            if (value == null && uri != null
                && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                value = uri.toString();
            }
            String text = value == null ? "" : value.toString().trim();
            if (!text.isEmpty()) {
                input.setText(text);
                input.setSelection(input.length());
                input.setError(null);
                return;
            }
        }
        input.setError("剪贴板没有可粘贴的内容。");
    }

    private void addSubscription(AlertDialog dialog, EditText nameInput, EditText input, boolean activate) {
        if (busy || savingSubscription()) return;
        String address = input.getText().toString().trim();
        String host;
        try { host = Subscription.secureHost(address); }
        catch (IOException invalid) {
            input.setError(invalid.getMessage());
            return;
        }
        if (subscriptions.entries().stream().anyMatch(entry -> entry.address().equals(address))) {
            input.setError("此订阅已在列表中。");
            return;
        }
        String name = nameInput.getText().toString().trim();
        SubscriptionCatalog.Entry entry = new SubscriptionCatalog.Entry(name, address);
        dialog.dismiss();
        if (activate && canPreviewProfile()) {
            previewSubscription(entry, true, false);
        } else if (name.isEmpty()) {
            saveSubscriptionWithAutoName(address, host);
        } else {
            mutate("订阅已保存。", () -> {
                RoutingMutations.recoverPending(this);
                subscriptionCatalog.add(entry);
                refreshSubscriptionCatalog();
                return null;
            });
        }
    }

    private boolean savingSubscription() {
        return background.subscriptionSave.running() || background.subscriptionSave.outcome() != null;
    }

    private void saveSubscriptionWithAutoName(String address, String host) {
        Context context = getApplicationContext();
        SharedPreferences prefs = appPreferences();
        if (background.subscriptionSave.start(BackgroundWork.DOWNLOADS, () -> {
            String name = Subscription.lookupName(address, host);
            return worker.<Void>submit(() -> RoutingMutations.run(context, () -> {
                RoutingMutations.recoverPending(context);
                new SubscriptionCatalog(prefs, new RoutingStore(context)).add(new SubscriptionCatalog.Entry(name, address));
                return null;
            })).get();
        })) {
            showMessage("正在识别订阅名称…");
            render();
        }
    }

    private void renameSubscription(SubscriptionCatalog.Entry entry) {
        EditText input = subscriptionInput("订阅名称", InputType.TYPE_CLASS_TEXT);
        input.setText(entry.name());
        input.selectAll();
        LinearLayout content = column();
        content.setPadding(dp(20), dp(4), dp(20), 0);
        add(content, input, 0);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "重命名订阅", entry.name()))
            .setView(content).setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        BottomSheetHelper.asBottomSheet(dialog);
        trackManagement(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty()) { input.setError("请输入订阅名称。"); return; }
            List<SubscriptionCatalog.Entry> entries = new ArrayList<>(subscriptions.entries());
            entries.set(entries.indexOf(entry), new SubscriptionCatalog.Entry(name, entry.address()));
            dialog.dismiss();
            saveSubscriptions(entries, "订阅已重命名。");
        });
    }

    private void saveSubscriptions(List<SubscriptionCatalog.Entry> entries, String success) {
        mutate(success, () -> {
            RoutingMutations.recoverPending(this);
            subscriptionCatalog.save(entries);
            refreshSubscriptionCatalog();
            return null;
        });
    }

    private void deleteSubscription(SubscriptionCatalog.Entry entry) {
        mutate("已删除订阅。", () -> {
            RoutingMutations.recoverPending(this);
            SubscriptionCatalog.Snapshot catalog = subscriptionCatalog.load();
            if (entry.address().equals(catalog.activeAddress())) throw new IOException("请先切换到另一份配置。");
            List<SubscriptionCatalog.Entry> entries = new ArrayList<>(catalog.entries());
            entries.removeIf(saved -> saved.address().equals(entry.address()));
            subscriptionCatalog.save(entries);
            try {
                new RoutingStore(this).forgetSubscription(entry.address());
            } catch (Exception error) {
                try { subscriptionCatalog.save(catalog.entries()); }
                catch (Exception recovery) { error.addSuppressed(recovery); }
                throw error;
            } finally {
                refreshSubscriptionCatalog();
            }
            return null;
        });
    }

    private void activateSubscription(SubscriptionCatalog.Entry entry, boolean preferSaved) {
        if (entry == null || !canPreviewProfile()) return;
        previewSubscription(entry, false, preferSaved);
    }

    private void previewSubscription(SubscriptionCatalog.Entry entry, boolean adding, boolean preferSaved) {
        Context context = getApplicationContext();
        SharedPreferences prefs = appPreferences();
        DownloadRequest request = new DownloadRequest();
        if (background.preview.start(BackgroundWork.DOWNLOADS, () -> {
            try (request) {
                if (preferSaved) {
                    BackgroundWork.ProfilePreview saved = worker.submit(() -> RoutingMutations.run(context, () -> {
                        request.check();
                        RoutingMutations.recoverPending(context);
                        RoutingStore routing = new RoutingStore(context);
                        SubscriptionCatalog.Snapshot catalog = new SubscriptionCatalog(prefs, routing).load();
                        if (entry.address().equals(catalog.activeAddress())) return null;
                        if (catalog.entries().stream().noneMatch(listed -> listed.address().equals(entry.address()))) {
                            throw new IOException("订阅列表已变化，请重新选择订阅。");
                        }
                        RoutingStore.State target = routing.forSubscription(entry.address());
                        if (target == null) return null;
                        request.seal();
                        return buildProfilePreview(routing, entry, target.source(), false, target, target,
                            "将使用上次保存的订阅配置。", true);
                    })).get();
                    if (saved != null) return saved;
                }
                long attempt = SubscriptionUpdateStatus.begin();
                Subscription.Download downloaded;
                try { downloaded = Subscription.download(entry.address(), request); }
                catch (Exception error) {
                    if (!adding && !(error instanceof DownloadRequest.Cancelled)) {
                        SubscriptionUpdateStatus.complete(prefs, entry.address(), attempt, SubscriptionUpdateStatus.downloadFailure(error));
                    }
                    throw error;
                }
                // Snapshot and configuration writes share the same queue; downloading does not.
                try {
                    return worker.submit(() -> RoutingMutations.run(context, () -> {
                        RoutingMutations.recoverPending(context);
                        request.seal();
                        RoutingStore routing = new RoutingStore(context);
                        if (adding || new SubscriptionCatalog(prefs, routing).load().entries().stream()
                            .anyMatch(saved -> saved.address().equals(entry.address()))) {
                            downloaded.usage().cache(prefs, entry.address());
                        }
                        SubscriptionCatalog.Entry named = adding && entry.name().isEmpty()
                            ? new SubscriptionCatalog.Entry(downloaded.name(), entry.address()) : entry;
                        RoutingStore.State target = adding ? null : routing.forSubscription(named.address());
                        BackgroundWork.ProfilePreview preview = buildProfilePreview(routing, named, downloaded.source(), adding, target, target, "");
                        if (!adding && preview.changes().conflicts()) {
                            SubscriptionUpdateStatus.complete(prefs, entry.address(), attempt, "订阅缺少分流规则需要的代理组");
                        } else if (!adding && preview.changes().proxyDnsConflict()) {
                            SubscriptionUpdateStatus.complete(prefs, entry.address(), attempt, "新配置无法使用已保存的 DNS 出口");
                        }
                        return preview;
                    })).get();
                } catch (ExecutionException error) {
                    Exception cause = error.getCause() instanceof Exception known ? known : error;
                    if (!adding && !(cause instanceof DownloadRequest.Cancelled)) {
                        String reason = cause instanceof DownloadRequest.Expired ? SubscriptionUpdateStatus.downloadFailure(cause)
                            : "无法生成配置预览，请检查订阅与当前配置";
                        SubscriptionUpdateStatus.complete(prefs, entry.address(), attempt, reason);
                    }
                    throw cause;
                }
            }
        }, request::cancel)) {
            showMessage(preferSaved ? "正在准备切换订阅…" : "正在下载订阅并比较配置…");
            render();
        } else request.close();
    }

    private BackgroundWork.ProfilePreview buildProfilePreview(RoutingStore routing, SubscriptionCatalog.Entry entry,
            byte[] source, boolean adding, RoutingStore.State target, RoutingStore.State rules, String yamlAdjustment) throws Exception {
        return buildProfilePreview(routing, entry, source, adding, target, rules, yamlAdjustment, false);
    }

    private BackgroundWork.ProfilePreview buildProfilePreview(RoutingStore routing, SubscriptionCatalog.Entry entry,
            byte[] source, boolean adding, RoutingStore.State target, RoutingStore.State rules,
            String profileNotice, boolean cachedSubscription) throws Exception {
        Module.Status current = Module.status();
        RoutingStore.State active = routing.loadIfAvailable(current);
        List<Controller.Group> selections = current.running() ? null : Collections.emptyList();
        if (hasProxyControl(current)) {
            try { selections = Controller.groups().values(); }
            catch (Exception unavailable) { selections = null; }
        }
        SubscriptionPreview changes = SubscriptionPreview.compare(entry, source, RoutingStore.generation(this), adding,
            active, rules, selections);
        RoutingStore.State copyFrom = target == null && active != null && (!active.applications().isEmpty() || !active.rules().isEmpty())
            ? active : null;
        return new BackgroundWork.ProfilePreview(changes, copyFrom, routing.missingProtectionTargets(current, changes.rules().sourceWithPrivateNodes()),
            profileNotice, cachedSubscription);
    }

    private void showProfilePreview(BackgroundWork.ProfilePreview result) {
        SubscriptionPreview preview = background.editedPreview == null ? result.changes() : background.editedPreview;
        boolean local = preview.entry().address().isEmpty();
        List<String> missingProtection = preview.unresolvedProtectionTargets(result.missingProtectionTargets());
        showMessage("");
        LinearLayout form = column();
        form.setPadding(dp(20), dp(8), dp(20), dp(12));
        if (!result.profileNotice().isEmpty()) add(form, label(result.profileNotice(), 13, TEXT, false), 0);
        if (result.copyFrom() != null) {
            boolean copied = background.copiedPreviewRules;
            Button copy = button(copied ? "使用新配置自带的规则" : "从当前配置复制个人规则", false);
            copy.setOnClickListener(view -> {
                RoutingStore.State from = copied ? result.changes().rules() : result.copyFrom();
                runPreviewEdit(result,
                    () -> preview.withRules(preview.rules().withApplications(from.applications()).withRules(from.rules())),
                    () -> background.copiedPreviewRules = !copied,
                    error -> showMessage(error.getMessage()));
            });
            add(form, copy, result.profileNotice().isEmpty() ? 0 : 8);
            if (copied) add(form, label("已复制 " + preview.rules().applications().size() + " 项应用分流和 "
                + preview.rules().rules().size() + " 条自定义规则。", 12, MUTED, false), 6);
        }
        if (preview.conflicts()) {
            Button resolve = button("更换缺失出口（" + preview.missingTargets().size() + "）", false);
            resolve.setOnClickListener(view -> chooseMissingTarget(result, preview));
            add(form, resolve, 8);
        }
        if (preview.proxyDnsConflict()) {
            add(form, label("新配置无法使用已保存的 DNS 出口「" + preview.rules().proxyDnsTarget()
                + "」。请选择可用出口或跟随原配置。", 13, AMBER, false), 8);
        }
        if (preview.proxyDnsConflict() || !preview.proxyDnsTargets().isEmpty()) {
            String current = preview.rules().proxyDnsTarget();
            Button dns = button("DNS 查询出口 · " + (current.isEmpty() ? "跟随原配置" : current), false);
            dns.setOnClickListener(view -> choosePreviewProxyDns(result, preview));
            add(form, dns, 8);
        }
        if (!missingProtection.isEmpty()) {
            add(form, label("新配置缺少防泄漏保护需要的代理组「" + String.join("」、「", missingProtection)
                + "」。请选择新配置里的代理组。", 13, AMBER, false), 8);
            Button choose = button("选择保护出口", false);
            choose.setOnClickListener(view -> chooseProtectionTarget(result, preview, missingProtection));
            add(form, choose, 8);
        }
        if (!preview.protectionAliases().isEmpty()) {
            List<String> choices = preview.protectionAliases().entrySet().stream()
                .map(entry -> entry.getKey() + " → " + entry.getValue()).collect(java.util.stream.Collectors.toList());
            add(form, label("保护出口\n" + String.join("\n", choices) + "\n出口不可用时，受保护流量将继续阻断。", 13, TEXT, false), 8);
        }
        add(form, label(preview.summary(), 13, TEXT, false), 10);
        add(form, label("如果 TUN 正在运行，应用时可能短暂重连。", 12, MUTED, false), 10);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog shown = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, (local ? "本地配置预览" : "订阅变更预览"), preview.entry().name()))
            .setView(scroll).setNegativeButton("取消", (view, which) -> dismissBackgroundResult(background.preview))
            .setPositiveButton("应用配置", null)
            .setOnCancelListener(view -> dismissBackgroundResult(background.preview)).show();
        BottomSheetHelper.asBottomSheet(shown);
        backgroundDialog = shown;
        Button apply = shown.getButton(AlertDialog.BUTTON_POSITIVE);
        apply.setEnabled(!preview.conflicts() && !preview.proxyDnsConflict() && missingProtection.isEmpty());
        apply.setOnClickListener(view -> {
            if (!canApplyProfile()) {
                showMessage("TUN 正在切换状态，请稍后再应用。");
                return;
            }
            dismissBackgroundResult(background.preview);
            shown.dismiss();
            mutate(local ? "本地配置已应用。" : "订阅配置已应用。", true,
                () -> local ? applyLocalProfile(preview) : applySubscription(preview, result.cachedSubscription()));
        });
    }

    private boolean previewActive(BackgroundWork.ProfilePreview result) {
        RetainedTask.Outcome<BackgroundWork.ProfilePreview> outcome = background.preview.outcome();
        return !isDestroyed() && outcome != null && outcome.value() == result;
    }

    private void runPreviewEdit(BackgroundWork.ProfilePreview result, java.util.concurrent.Callable<SubscriptionPreview> edit,
                                Runnable onSuccess, java.util.function.Consumer<IOException> onError) {
        if (previewEditing || isDestroyed()) return;
        previewEditing = true;
        worker.execute(() -> {
            try {
                SubscriptionPreview next = edit.call();
                main.post(() -> {
                    previewEditing = false;
                    if (!previewActive(result)) return;
                    if (onSuccess != null) onSuccess.run();
                    updateProfilePreview(result, next);
                });
            } catch (IOException error) {
                main.post(() -> {
                    previewEditing = false;
                    if (!isDestroyed()) onError.accept(error);
                });
            } catch (Exception error) {
                main.post(() -> previewEditing = false);
            }
        });
    }

    private void choosePreviewProxyDns(BackgroundWork.ProfilePreview result, SubscriptionPreview preview) {
        List<String> targets = new ArrayList<>();
        targets.add("");
        targets.addAll(preview.proxyDnsTargets());
        String[] labels = targets.toArray(String[]::new);
        labels[0] = "跟随原配置";
        AlertDialog dialog = trackDialog(new AlertDialog.Builder(this).setTitle("DNS 查询出口")
            .setSingleChoiceItems(labels, targets.indexOf(preview.rules().proxyDnsTarget()), (view, index) -> {
                view.dismiss();
                String target = targets.get(index);
                runPreviewEdit(result, () -> preview.withRules(preview.rules().withProxyDns(target)),
                    null, error -> showMessage(error.getMessage()));
            }).setNegativeButton("取消", null).show());
        ui.styleList(dialog);
        BottomSheetHelper.asBottomSheet(dialog);
    }

    private void updateProfilePreview(BackgroundWork.ProfilePreview result, SubscriptionPreview edited) {
        background.editedPreview = edited;
        if (backgroundDialog != null) backgroundDialog.dismiss();
        showProfilePreview(result);
    }

    private void chooseMissingTarget(BackgroundWork.ProfilePreview result, SubscriptionPreview preview) {
        List<String> missing = preview.missingTargets();
        if (missing.size() == 1) {
            chooseReplacement(result, preview, missing.get(0));
            return;
        }
        AlertDialog shown = new AlertDialog.Builder(this).setTitle("选择要更换的旧出口")
            .setItems(missing.toArray(new String[0]), (dialog, which) -> chooseReplacement(result, preview, missing.get(which)))
            .setNegativeButton("返回预览", null).show();
        BottomSheetHelper.asBottomSheet(shown);
        trackManagement(shown);
    }

    private void chooseReplacement(BackgroundWork.ProfilePreview result, SubscriptionPreview preview, String oldTarget) {
        List<String> targets = preview.replacementTargets(oldTarget);
        String[] names = targets.stream().map(target -> switch (target) {
            case "DIRECT" -> "直连（DIRECT）";
            case "REJECT" -> "拒绝连接（REJECT）";
            default -> target;
        }).toArray(String[]::new);
        AlertDialog shown = new AlertDialog.Builder(this).setTitle("「" + oldTarget + "」的替代出口")
            .setItems(names, (dialog, which) -> {
                String target = targets.get(which);
                runPreviewEdit(result, () -> preview.replaceTarget(oldTarget, target),
                    null, error -> showMessage(error.getMessage()));
            }).setNegativeButton("返回预览", null).show();
        BottomSheetHelper.asBottomSheet(shown);
        trackManagement(shown);
    }

    private void chooseProtectionTarget(BackgroundWork.ProfilePreview result, SubscriptionPreview preview, List<String> missing) {
        if (missing.size() == 1) {
            chooseProtectionReplacement(result, preview, missing.get(0));
            return;
        }
        AlertDialog shown = new AlertDialog.Builder(this).setTitle("选择需要更换的保护出口")
            .setItems(missing.toArray(String[]::new), (dialog, index) -> chooseProtectionReplacement(result, preview, missing.get(index)))
            .setNegativeButton("返回预览", null).show();
        BottomSheetHelper.asBottomSheet(shown);
        trackManagement(shown);
    }

    private void chooseProtectionReplacement(BackgroundWork.ProfilePreview result, SubscriptionPreview preview, String alias) {
        if (previewEditing || isDestroyed()) return;
        previewEditing = true;
        worker.execute(() -> {
            try {
                List<String> targets = preview.protectionReplacementTargets(alias);
                main.post(() -> {
                    previewEditing = false;
                    if (!previewActive(result)) return;
                    AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("为「" + alias + "」选择代理组")
                        .setNegativeButton("返回预览", null);
                    if (targets.isEmpty()) dialog.setMessage("新配置中没有可用于此保护出口的代理组。");
                    else dialog.setItems(targets.toArray(String[]::new), (view, index) -> {
                        String target = targets.get(index);
                        runPreviewEdit(result, () -> preview.withProtectionAlias(alias, target),
                            null, this::showProtectionPreviewError);
                    });
                    AlertDialog shown = dialog.show();
                    if (targets.isEmpty()) BottomSheetHelper.styleAlert(shown);
                    else BottomSheetHelper.asBottomSheet(shown);
                    trackManagement(shown);
                });
            } catch (IOException error) {
                main.post(() -> {
                    previewEditing = false;
                    if (!isDestroyed()) showProtectionPreviewError(error);
                });
            }
        });
    }

    private void showProtectionPreviewError(IOException error) {
        AlertDialog shown = new AlertDialog.Builder(this).setTitle("无法设置保护出口")
            .setMessage(error.getMessage()).setPositiveButton("返回预览", null).show();
        BottomSheetHelper.styleAlert(shown);
        trackManagement(shown);
    }

    private void requireProfilePreviewCurrent(SubscriptionPreview preview) throws Exception {
        RoutingMutations.recoverPending(this);
        if (preview.generation() != RoutingStore.generation(this)) throw new IOException("当前配置已变化，请重新预览。");
        if (!canApplyProfile(Module.status())) throw new IOException("TUN 正在切换状态，请稍后重试。");
    }

    private Module.Status applySubscription(SubscriptionPreview preview, boolean cachedSubscription) throws Exception {
        String address = preview.entry().address();
        long attempt = cachedSubscription ? 0 : SubscriptionUpdateStatus.begin();
        boolean listed = !preview.adding();
        try {
            requireProfilePreviewCurrent(preview);
            boolean exists = subscriptionCatalog.load().entries().stream().anyMatch(entry -> entry.address().equals(address));
            if (exists == preview.adding()) throw new IOException("订阅列表已变化，请重新预览。");
            if (preview.adding()) {
                subscriptionCatalog.add(preview.entry());
                listed = true;
            }
            new RoutingStore(this).apply(preview.rules());
            if (!cachedSubscription) SubscriptionUpdateStatus.complete(appPreferences(), address, attempt, "");
        } catch (RoutingStore.SelectionRestoreFailure warning) {
            if (!cachedSubscription) SubscriptionUpdateStatus.complete(appPreferences(), address, attempt, "");
            throw warning;
        } catch (Exception error) {
            if (listed && !cachedSubscription) {
                SubscriptionUpdateStatus.complete(appPreferences(), address, attempt, SubscriptionUpdateStatus.applyFailure(error));
            }
            throw error;
        } finally {
            refreshSubscriptionCatalog();
        }
        return Module.status();
    }

    private void showLocalProfiles() {
        List<RoutingStore.LocalProfile> entries = localProfiles;
        String[] names = entries.stream().map(entry -> entry.name() + (entry.active() ? " · 当前使用" : "")).toArray(String[]::new);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "管理本地配置", "点击配置进行切换或规则编辑"))
            .setItems(names, (d, which) -> showLocalProfileActions(entries.get(which)))
            .setNegativeButton("关闭", null).show();
        trackManagement(dialog);
        BottomSheetHelper.asBottomSheet(dialog);
    }

    private void showLocalProfileActions(RoutingStore.LocalProfile entry) {
        ProfileRulesTarget target = new ProfileRulesTarget(entry.name(), entry.id(), false);
        String[] actions = entry.active() ? new String[] {"管理 YAML 规则", "应用分流", "替换 YAML"}
            : new String[] {"切换到此配置", "管理 YAML 规则", "应用分流", "替换 YAML 并使用", "删除"};
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(entry.name())
            .setItems(actions, (d, which) -> {
                switch (actions[which]) {
                    case "切换到此配置" -> previewLocalProfile(null, entry.id());
                    case "管理 YAML 规则" -> openYamlRules(target);
                    case "应用分流" -> openAppRouting(target);
                    case "删除" -> confirmDeleteLocalProfile(entry);
                    default -> pickProfile(entry.id());
                }
            }).setNegativeButton("返回", (d, which) -> showLocalProfiles()).show();
        trackManagement(dialog);
        BottomSheetHelper.asBottomSheet(dialog);
    }

    private void confirmDeleteLocalProfile(RoutingStore.LocalProfile entry) {
        AlertDialog confirm = new AlertDialog.Builder(this).setTitle("删除本地配置")
            .setMessage("删除「" + entry.name() + "」及其个人规则？")
            .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> mutate("已删除本地配置。", () -> {
                RoutingMutations.recoverPending(this);
                new RoutingStore(this).deleteLocalProfile(entry.id());
                refreshSubscriptionCatalog();
                return null;
            })).show();
        BottomSheetHelper.styleAlert(confirm);
        trackManagement(confirm);
    }

    private void pickProfile(String replacementId) {
        if (!canPreviewProfile()) return;
        pendingLocalReplacement = replacementId;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.setType("*/*");
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(picker, PICK_PROFILE);
    }

    private static String localFileName(Context context, Uri file) {
        try (Cursor cursor = context.getContentResolver().query(file, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null) {
                    name = name.replaceAll("[\\p{Cntrl}]", " ").trim();
                    if (!name.isEmpty()) return name.length() <= 128 ? name : name.substring(0, 128);
                }
            }
        } catch (RuntimeException unavailable) { }
        return "本地配置";
    }

    private static String uniqueLocalName(String name, List<RoutingStore.LocalProfile> entries) {
        Set<String> names = new LinkedHashSet<>();
        for (RoutingStore.LocalProfile entry : entries) names.add(entry.name());
        String candidate = name;
        for (int index = 2; names.contains(candidate); index++) {
            String suffix = " (" + index + ")";
            candidate = name.substring(0, Math.min(name.length(), 128 - suffix.length())).trim() + suffix;
        }
        return candidate;
    }

    private void previewLocalProfile(Uri uri, String profileId) {
        Context context = getApplicationContext();
        if (background.preview.start(BackgroundWork.DOWNLOADS, () -> {
            byte[] incoming = null;
            if (uri != null) {
                try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("无法打开所选文件。");
                    incoming = Profile.readLimited(input);
                }
            }
            byte[] source = incoming;
            String fileName = profileId == null ? localFileName(context, uri) : "";
            return worker.submit(() -> RoutingMutations.run(context, () -> {
                RoutingMutations.recoverPending(context);
                RoutingStore routing = new RoutingStore(context);
                RoutingStore.State target = profileId == null ? null : routing.forLocalProfile(profileId);
                if (profileId != null && target == null) throw new IOException("这份本地配置已被删除。");
                Profile.LocalYaml prepared = Profile.prepareLocalYaml(source == null ? target.source() : source);
                byte[] yaml = prepared.source();
                String adjustment = "";
                Profile.GroupChange group = prepared.group();
                if (group != null) {
                    adjustment = switch (group.update()) {
                        case CREATED -> "已自动添加代理组「" + group.name() + "」。";
                        case FILLED -> "已自动补全代理组「" + group.name() + "」。";
                        case NONE -> "";
                    };
                    if (group.nodes() > 0) adjustment += "\n已收录 " + group.nodes() + " 个代理节点。";
                    if (group.providers() > 0) adjustment += "\n已关联 " + group.providers() + " 个代理提供者，节点由 Mihomo 加载。";
                    if (group.addedCatchAll()) {
                        if (!adjustment.isEmpty()) adjustment += "\n";
                        adjustment += "原配置没有规则，已添加一条默认规则，将流量交给「" + group.name() + "」。";
                    }
                }
                RoutingStore.State rules = target == null ? new RoutingStore.State(yaml, Collections.emptyMap(), "", Collections.emptyList(),
                    Collections.emptySet(), UUID.randomUUID().toString(), uniqueLocalName(fileName, routing.localProfileEntries())) : target;
                return buildProfilePreview(routing, new SubscriptionCatalog.Entry(rules.localName(), ""), yaml, target == null, target, rules, adjustment);
            })).get();
        })) {
            showMessage("正在准备本地配置预览…");
            render();
        }
    }

    private Module.Status applyLocalProfile(SubscriptionPreview preview) throws Exception {
        requireProfilePreviewCurrent(preview);
        try { new RoutingStore(this).apply(preview.rules()); }
        finally { refreshSubscriptionCatalog(); }
        return Module.status();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == EXPORT_BACKUP) {
            byte[] bytes = background.pendingExport;
            background.pendingExport = null;
            if (result != RESULT_OK || data == null || data.getData() == null) { render(); return; }
            if (bytes == null) { showMessage("备份准备状态已丢失，请重新导出。"); return; }
            Uri uri = data.getData();
            Context context = getApplicationContext();
            background.backup.start(BackgroundWork.DOWNLOADS, () -> {
                try (OutputStream output = context.getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) throw new IOException("无法写入所选位置。");
                    output.write(bytes);
                }
                return new BackgroundWork.BackupDone(false, null, "");
            });
            render();
            return;
        }
        if (request == IMPORT_BACKUP) {
            if (result != RESULT_OK || data == null || data.getData() == null) return;
            Uri uri = data.getData();
            Context context = getApplicationContext();
            background.backup.start(BackgroundWork.DOWNLOADS, () -> {
                byte[] bytes;
                try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("无法读取所选备份。");
                    bytes = BackupArchive.read(input);
                }
                return BackupArchive.encrypted(bytes) ? new BackgroundWork.BackupLocked(bytes, false)
                    : decodeBackup(context, bytes, new char[0]);
            });
            render();
            return;
        }
        if (request == UPDATE_INSTALL_PERMISSION) {
            AppUpdate.Release release = pendingUpdate;
            pendingUpdate = null;
            if (release != null && getPackageManager().canRequestPackageInstalls()) startAppUpdate(release);
            else showMessage("未获得安装权限，可在「关于」重新检查更新。");
            return;
        }
        if (request == APP_LIST_SETTINGS) {
            resumeAppRouting();
            return;
        }
        if (request == EXPORT_MODULE && result == RESULT_OK && data != null && data.getData() != null) {
            Uri outputUri = data.getData();
            execute("模块安装包已导出，可在 Root 管理器中安装。", () -> {
                try (OutputStream output = getContentResolver().openOutputStream(outputUri, "wt")) {
                    if (output == null) throw new IOException("无法写入所选位置。");
                    BundledModule.copy(this, output);
                }
                return null;
            });
            return;
        }
        if (request != PICK_PROFILE) return;
        String replacement = pendingLocalReplacement;
        pendingLocalReplacement = null;
        if (result != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri != null) previewLocalProfile(uri, replacement);
    }

    private EditText backupPassword(String hint) {
        EditText input = subscriptionInput(hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(256)});
        return input;
    }

    private void showBackupExport() {
        if (busy || background.backup.running() || background.backup.outcome() != null) return;
        LinearLayout form = column();
        form.setPadding(dp(20), dp(6), dp(20), dp(6));
        add(form, label("包含订阅链接与节点凭据。建议设置密码；密码不会保存，遗忘后无法解密。", 13, MUTED, false), 0);
        Switch encrypted = new Switch(this);
        encrypted.setText("使用密码加密");
        ui.styleSwitch(encrypted);
        encrypted.setChecked(true);
        add(form, encrypted, 10);
        EditText password = backupPassword("密码（至少 8 个字符）");
        EditText confirmation = backupPassword("再次输入密码");
        add(form, password, 8);
        add(form, confirmation, 8);
        TextView plainHint = label("未加密备份会直接包含订阅链接与节点凭据，请妥善保管。", 12, AMBER, false);
        plainHint.setPadding(dp(12), dp(10), dp(12), dp(10));
        plainHint.setBackground(ui.surface(AMBER_SOFT, 12));
        plainHint.setVisibility(View.GONE);
        add(form, plainHint, 8);
        encrypted.setOnCheckedChangeListener((view, checked) -> {
            password.setVisibility(checked ? View.VISIBLE : View.GONE);
            confirmation.setVisibility(checked ? View.VISIBLE : View.GONE);
            plainHint.setVisibility(checked ? View.GONE : View.VISIBLE);
        });
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "导出备份", "将配置与规则打包为 .mcbak 文件"))
            .setView(scroll)
            .setNegativeButton("取消", null).setPositiveButton("选择保存位置", null).show();
        BottomSheetHelper.asBottomSheet(dialog);
        backupPasswordDialog = dialog;
        dialog.setOnDismissListener(view -> {
            password.getText().clear();
            confirmation.getText().clear();
            backupPasswordDialog = null;
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (encrypted.isChecked() && password.length() < 8) { password.setError("请设置至少 8 个字符的密码。"); return; }
            if (encrypted.isChecked() && !password.getText().toString().equals(confirmation.getText().toString())) {
                confirmation.setError("两次密码不一致。"); return;
            }
            char[] secret = new char[encrypted.isChecked() ? password.length() : 0];
            password.getText().getChars(0, secret.length, secret, 0);
            password.getText().clear();
            confirmation.getText().clear();
            dialog.dismiss();
            Context context = getApplicationContext();
            String version = appVersion();
            if (!background.backup.start(BackgroundWork.DOWNLOADS, () -> {
                try {
                    BackupArchive.Data snapshot = worker.submit(() -> RoutingMutations.run(context, () -> {
                        RoutingMutations.recoverPending(context);
                        return new BackupStore(context).capture(version);
                    })).get();
                    byte[] bytes = BackupArchive.encode(snapshot, secret);
                    return new BackgroundWork.BackupExport(bytes);
                } finally { java.util.Arrays.fill(secret, '\0'); }
            })) java.util.Arrays.fill(secret, '\0');
            showMessage("正在准备备份…");
            render();
        });
    }

    private static Object decodeBackup(Context context, byte[] bytes, char[] password) throws Exception {
        try {
            BackupArchive.Data data = BackupArchive.decode(bytes, password);
            String stamp = worker.submit(() -> RoutingMutations.run(context, () -> {
                RoutingMutations.recoverPending(context);
                return new BackupStore(context).stamp();
            })).get();
            return new BackgroundWork.BackupPreview(data, stamp);
        } catch (BackupArchive.PasswordFailure incorrect) {
            return new BackgroundWork.BackupLocked(bytes, true);
        } finally { java.util.Arrays.fill(password, '\0'); }
    }

    private void showBackupResult(Object result) {
        if (result instanceof BackgroundWork.BackupExport export) {
            background.backup.clearResult();
            background.pendingExport = export.bytes();
            Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,
                    "MinClash-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new java.util.Date()) + ".mcbak");
            try { startActivityForResult(picker, EXPORT_BACKUP); }
            catch (android.content.ActivityNotFoundException error) {
                background.pendingExport = null;
                showMessage("系统没有提供文件保存入口。");
            }
        } else if (result instanceof BackgroundWork.BackupLocked locked) {
            LinearLayout form = column();
            form.setPadding(dp(20), dp(6), dp(20), dp(6));
            add(form, label(locked.incorrect() ? "密码不正确，或文件已损坏。可重新输入密码。" : "此备份已加密，请输入导出时设置的密码。", 13, MUTED, false), 0);
            EditText password = backupPassword("备份密码");
            add(form, password, 10);
            AlertDialog dialog = new AlertDialog.Builder(this)
                .setCustomTitle(BottomSheetHelper.sheetHeader(this, "解密备份", "输入导出时设置的密码"))
                .setView(form)
                .setNegativeButton("取消", (view, which) -> dismissBackgroundResult(background.backup))
                .setOnCancelListener(view -> dismissBackgroundResult(background.backup))
                .setPositiveButton("解密并预览", null).show();
            BottomSheetHelper.asBottomSheet(dialog);
            backgroundDialog = dialog;
            dialog.setOnDismissListener(view -> password.getText().clear());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (password.length() == 0) { password.setError("请输入备份密码。"); return; }
                char[] secret = new char[password.length()];
                password.getText().getChars(0, secret.length, secret, 0);
                password.getText().clear();
                background.backup.clearResult();
                backgroundDialog = null;
                dialog.dismiss();
                Context context = getApplicationContext();
                if (!background.backup.start(BackgroundWork.DOWNLOADS, () -> decodeBackup(context, locked.bytes(), secret))) {
                    java.util.Arrays.fill(secret, '\0');
                }
                render();
            });
        } else if (result instanceof BackgroundWork.BackupPreview preview) {
            BackupArchive.Data data = preview.data();
            int applications = data.state().applications().size();
            int rules = data.state().rules().size();
            int bypassed = data.state().bypassedApps().size();
            int locals = data.state().subscription().isEmpty() ? 1 : 0;
            for (RoutingStore.State saved : data.inactiveProfiles()) {
                applications += saved.applications().size();
                rules += saved.rules().size();
                bypassed += saved.bypassedApps().size();
                if (saved.subscription().isEmpty()) locals++;
            }
            int favorites = 0;
            int categories = 0;
            for (Object value : data.preferences().values()) if (value instanceof Set<?> set) favorites += set.size();
            try { categories = new org.json.JSONArray((String) data.preferences().getOrDefault("routing_categories", "[]")).length(); }
            catch (org.json.JSONException invalid) { /* Already validated by BackupArchive. */ }
            String summary = "自定义分流  " + rules + " 条\n备份版本  " + data.appVersion() + "\n备份时间  "
                + java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(data.createdAt()))
                + "\n订阅  " + data.subscriptions().size() + " 个\n本地配置  " + locals + " 份\n应用分流  " + applications
                + " 项\n绕过 TUN  " + bypassed + " 项\n自定义分类  " + categories + " 个\n节点收藏  " + favorites + " 项"
                + "\n\n将替换全部配置及其个人规则、订阅列表、分类、收藏和订阅自动更新／节点列表偏好。"
                + "\n\n请先停止 TUN。恢复后不会自动启动 TUN；通知、图标、系统授权、开机与热点设置保留本机选择。";
            AlertDialog dialog = textDialog("恢复备份 · 内容预览", summary)
                .setNegativeButton("取消", (view, which) -> dismissBackgroundResult(background.backup))
                .setOnCancelListener(view -> dismissBackgroundResult(background.backup))
                .setNeutralButton("停止 TUN", null)
                .setPositiveButton("替换并恢复", null).show();
            BottomSheetHelper.asBottomSheet(dialog);
            backgroundDialog = dialog;
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                if (busy || status == null || !status.active()) return;
                mutate("TUN 已停止，可确认恢复备份。", () -> {
                    Module.run(Module.Command.STOP, null);
                    return Module.status();
                });
            });
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (busy) return;
                if (status == null || !status.installed() || !status.enabled || !status.state.equals("stopped")) {
                    showMessage("请先安装并启用模块、停止 TUN，再恢复备份。");
                    return;
                }
                background.backup.clearResult();
                backgroundDialog = null;
                dialog.dismiss();
                background.backupRestoring = true;
                busy = true;
                Context context = getApplicationContext();
                background.backup.start(worker, () -> RoutingMutations.run(context, () -> {
                    RoutingMutations.recoverPending(context);
                    new BackupStore(context).restore(data, preview.stamp());
                    SharedPreferences prefs = context.getSharedPreferences("MainActivity", MODE_PRIVATE);
                    String warning = "";
                    boolean scheduled;
                    try { scheduled = SubscriptionUpdateJob.schedule(context, prefs.getBoolean(SubscriptionUpdateJob.ENABLED, false)); }
                    catch (RuntimeException unavailable) { scheduled = false; }
                    if (!scheduled) {
                        prefs.edit().putBoolean(SubscriptionUpdateJob.ENABLED, false).apply();
                        warning = "自动订阅更新未能安排，请重新开启。";
                    }
                    Module.Status restored = null;
                    try { restored = Module.status(); }
                    catch (Exception unavailable) { warning += "请重新检测环境以刷新状态。"; }
                    return new BackgroundWork.BackupDone(true, restored, warning);
                }));
                render();
            });
        } else if (result instanceof BackgroundWork.BackupDone done) {
            background.backup.clearResult();
            if (done.status() != null) { status = done.status(); proxySummary = null; }
            showMessage((done.restored() ? "备份已恢复，TUN 保持停止。" : "备份已导出。") + done.warning());
            render();
            schedulePoll();
        }
    }

    private void updateLauncherIcon() {
        LauncherIcon icon = LauncherIcon.current(this);
        if (aboutLogo != null) aboutLogo.setImageResource(icon.drawable);
        settingsNavigation.summary("appearance", AppUi.ColorMode.current(this).label + " · " + icon.label);
    }

    private TcpKeepAlive.Mode selectedKeepAliveLevel() {
        if (status != null && status.keepAlive.configured() != TcpKeepAlive.Mode.OFF) return status.keepAlive.configured();
        TcpKeepAlive.Mode saved = TcpKeepAlive.Mode.parse(appPreferences().getString(TcpKeepAlive.LEVEL_PREFERENCE, "balanced"));
        return saved == TcpKeepAlive.Mode.OFF ? TcpKeepAlive.Mode.BALANCED : saved;
    }

    private void saveKeepAlive(TcpKeepAlive.Mode mode) {
        mutate("保活设置已保存，下次启动 TUN 生效。", () -> {
            if (!Module.status().keepAlive.available()) throw new IOException("当前模块不支持此功能，请先更新内置模块。");
            Module.run(mode.command, null);
            if (mode != TcpKeepAlive.Mode.OFF) appPreferences().edit().putString(TcpKeepAlive.LEVEL_PREFERENCE, mode.value).apply();
            return Module.status();
        });
    }

    private void saveWebRtc(boolean enabled) {
        mutate("WebRTC 设置已保存，下次启动 TUN 时应用。", () -> {
            Module.Status current = Module.status();
            if (!current.enabled || !current.webRtc.available() || enabled && !current.webRtc.rules()) {
                throw new IOException("请启用支持 WebRTC 应用规则的 MinClash 模块。");
            }
            Module.run(enabled ? Module.Command.WEBRTC_ON : Module.Command.WEBRTC_OFF, null);
            return Module.status();
        });
    }

    private void openWebRtcRules() {
        execute("", () -> {
            requireWebRtcRules();
            Set<String> packages = new LinkedHashSet<>();
            for (String line : Module.run(Module.Command.WEBRTC_GET, null).split("\\R")) {
                if (!line.isEmpty()) packages.add(line);
            }
            // Like application routing, try the Android inventory before the Root fallback.
            List<AppRouting.Entry> installed = routingLoader.installedApps(this, true);
            return new WebRtcRules(packages, installed);
        });
    }

    private void requireWebRtcRules() throws Exception {
        Module.Status current = Module.status();
        if (!current.enabled || !current.webRtc.rules()) {
            throw new IOException("请启用支持 WebRTC 应用规则的 MinClash 模块。");
        }
    }

    private void showWebRtcRules(WebRtcRules rules) {
        Set<String> selected = new LinkedHashSet<>(rules.packages());
        Map<String, AppRouting.Entry> entries = new TreeMap<>();
        for (AppRouting.Entry app : rules.installed()) {
            if (app.userFacing() || selected.contains(app.packageName())) entries.put(app.packageName(), app);
        }
        for (String name : selected) {
            entries.putIfAbsent(name, new AppRouting.Entry(name, name, "", false, false, false));
        }
        var collator = java.text.Collator.getInstance();
        List<AppRouting.Entry> apps = new ArrayList<>(entries.values());
        apps.sort(Comparator.comparing((AppRouting.Entry app) -> !selected.contains(app.packageName()))
            .thenComparing(AppRouting.Entry::label, collator).thenComparing(AppRouting.Entry::packageName));

        LinearLayout heading = column();
        heading.setPadding(dp(20), 0, dp(20), dp(10));
        heading.addView(BottomSheetHelper.grabber(this), new LinearLayout.LayoutParams(-1, -2));
        add(heading, ui.title("WebRTC 应用规则", 20), 4);
        AppUi.SearchBar searchBar = ui.searchBar("搜索应用名称或包名");
        EditText search = searchBar.input();
        add(heading, searchBar.container(), 12);
        TextView count = label("", 12, MUTED, false);
        add(heading, count, 8);
        AppUi.Summaries adapter = ui.new Summaries();
        AlertDialog dialog = new AlertDialog.Builder(this).setCustomTitle(heading)
            .setAdapter(adapter, null).setNegativeButton("取消", null).setPositiveButton("保存规则", null).show();
        trackManagement(dialog);
        ui.styleList(dialog);
        BottomSheetHelper.asBottomSheet(dialog);
        enableSearchKeyboard(dialog);
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Runnable filter = () -> {
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            List<AppUi.Summary> rows = new ArrayList<>();
            for (int i = 0; i < apps.size(); i++) {
                AppRouting.Entry app = apps.get(i);
                if (!(app.label() + " " + app.packageName()).toLowerCase(Locale.ROOT).contains(query)) continue;
                String detail = app.packageName() + (app.installed() ? "" : " · 未安装");
                rows.add(new AppUi.Summary(app.label(), detail,
                    selected.contains(app.packageName()) ? "✓ 限制" : "不限制", i));
            }
            adapter.empty("没有匹配的应用");
            adapter.set(rows);
            count.setText("仅限制已勾选的应用 · 已选 " + selected.size() + " 个");
            save.setEnabled(!busy && !selected.equals(rules.packages()));
        };
        filter.run();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { filter.run(); }
            @Override public void afterTextChanged(Editable text) {}
        });
        dialog.getListView().setOnItemClickListener((parent, view, position, id) -> {
            AppUi.Summary row = adapter.getItem(position);
            if (busy || row == null) return;
            String name = apps.get(row.sourceIndex()).packageName();
            if (!selected.remove(name)) {
                if (selected.size() >= 128) {
                    count.setText("最多选择 128 个应用");
                    return;
                }
                selected.add(name);
            }
            filter.run();
        });
        save.setOnClickListener(view -> {
            if (busy) return;
            byte[] payload = String.join("\n", selected).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            save.setEnabled(false);
            mutate("WebRTC 应用规则已保存。", false, () -> {
                requireWebRtcRules();
                Module.run(Module.Command.WEBRTC_SET_APPS, payload);
                return Module.status();
            }, error -> {
                if (!dialog.isShowing()) return;
                if (error == null) dialog.dismiss();
                else {
                    count.setText(error.getMessage() == null ? "保存失败，请重试。" : error.getMessage());
                    save.setEnabled(true);
                }
            });
        });
    }

    private void applyWebRtc() {
        mutate("WebRTC 设置已应用。", true, () -> {
            Module.Status before = Module.status();
            if (!before.webRtc.available() || !before.running()) {
                throw new IOException("请等待 TUN 就绪，或在下次启动时应用设置。");
            }
            if (!before.webRtc.needsRestart(true)) return before;
            try {
                RoutingStore.reconnect(before);
            } catch (Exception error) {
                throw new IOException("WebRTC 设置已保存，但重连或恢复节点选择未完成，请检查 TUN 状态与代理组。", error);
            }
            Module.Status after = Module.status();
            if (!after.running() || !after.webRtc.available() || after.webRtc.needsRestart(true)) {
                throw new IOException("WebRTC 设置已保存，等待 TUN 就绪后应用。");
            }
            return after;
        });
    }

    private void showKeepAliveLevels() {
        boolean enabled = status != null && status.keepAlive.configured() != TcpKeepAlive.Mode.OFF;
        trackManagement(KeepAliveDialog.show(this, selectedKeepAliveLevel(), enabled, mode -> {
            if (status != null && status.keepAlive.configured() != TcpKeepAlive.Mode.OFF) saveKeepAlive(mode);
            else {
                appPreferences().edit().putString(TcpKeepAlive.LEVEL_PREFERENCE, mode.value).apply();
                render();
            }
        }));
    }

    private void showAppearance() {
        LinearLayout body = column();
        body.setPadding(dp(20), dp(4), dp(20), dp(12));

        add(body, ui.sectionTitle("颜色模式"), 0);
        AppUi.ColorMode[] modes = AppUi.ColorMode.values();
        AppUi.ColorMode[] selectedMode = {AppUi.ColorMode.current(this)};
        LinearLayout modeTrack = ui.row();
        modeTrack.setPadding(dp(4), dp(4), dp(4), dp(4));
        modeTrack.setBackground(ui.surface(SURFACE_ALT, 15));
        TextView[] modeCells = new TextView[modes.length];
        Runnable renderModes = () -> {
            for (int i = 0; i < modes.length; i++) {
                boolean active = modes[i] == selectedMode[0];
                modeCells[i].setSelected(active);
                modeCells[i].setTextColor(active ? MINT : MUTED);
                modeCells[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
                modeCells[i].setBackground(active ? ui.outlined(AppUi.isLightMode() ? CARD : ACCENT_SOFT, 11, MINT, dp(1)) : null);
            }
        };

        AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < modes.length; i++) {
            AppUi.ColorMode mode = modes[i];
            TextView cell = ui.line(13, MUTED, false);
            cell.setText(mode.label);
            cell.setGravity(Gravity.CENTER);
            cell.setMinHeight(dp(42));
            cell.setFocusable(true);
            cell.setOnClickListener(view -> {
                if (mode == selectedMode[0]) return;
                boolean wasLight = AppUi.isLight(this);
                selectedMode[0] = mode;
                AppUi.ColorMode.save(this, mode);
                if (wasLight != AppUi.isLight(this)) {
                    if (holder[0] != null) holder[0].dismiss();
                    recreate();
                } else {
                    renderModes.run();
                    updateLauncherIcon();
                }
            });
            modeCells[i] = cell;
            modeTrack.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        }
        renderModes.run();
        add(body, modeTrack, 8);

        add(body, ui.sectionTitle("桌面图标"), 18);
        LauncherIcon[] icons = LauncherIcon.values();
        LauncherIcon[] selectedIcon = {LauncherIcon.current(this)};
        LinearLayout iconGrid = new LinearLayout(this);
        iconGrid.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout[] iconRings = new FrameLayout[icons.length];
        TextView[] iconLabels = new TextView[icons.length];
        LinearLayout[] iconItems = new LinearLayout[icons.length];
        Runnable renderIcons = () -> {
            for (int i = 0; i < icons.length; i++) {
                boolean active = icons[i] == selectedIcon[0];
                iconItems[i].setSelected(active);
                iconRings[i].setBackground(ui.outlined(SURFACE_ALT, 16, active ? MINT : BORDER, dp(active ? 2 : 1)));
                iconLabels[i].setTextColor(active ? MINT : MUTED);
                iconLabels[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
            }
        };
        for (int i = 0; i < icons.length; i++) {
            LauncherIcon icon = icons[i];
            LinearLayout item = column();
            iconItems[i] = item;
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(dp(2), dp(6), dp(2), dp(6));
            item.setFocusable(true);
            item.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), null, ui.surface(Color.WHITE, 14)));

            FrameLayout ring = new FrameLayout(this);
            ring.setPadding(dp(3), dp(3), dp(3), dp(3));
            ImageView preview = new ImageView(this);
            preview.setImageResource(icon.drawable);
            preview.setBackground(ui.surface(SURFACE_ALT, 12));
            preview.setClipToOutline(true);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            ring.addView(preview, new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER));
            iconRings[i] = ring;
            item.addView(ring, new LinearLayout.LayoutParams(dp(48), dp(48)));

            TextView name = ui.line(11, MUTED, false);
            name.setText(icon.label);
            name.setGravity(Gravity.CENTER);
            iconLabels[i] = name;
            add(item, name, 6);

            item.setOnClickListener(view -> {
                if (icon == selectedIcon[0]) return;
                try {
                    icon.select(this);
                    selectedIcon[0] = icon;
                    renderIcons.run();
                    showMessage("已选择" + icon.label + "图标，回到桌面查看。");
                } catch (IllegalArgumentException | SecurityException error) {
                    android.util.Log.w("MinClash", "Unable to change launcher icon", error);
                    showMessage("切换桌面图标失败，请重试。");
                }
                updateLauncherIcon();
            });
            iconGrid.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        }
        renderIcons.run();
        add(body, iconGrid, 10);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "外观", "切换深浅主题与桌面应用图标"))
            .setView(scroll).setNegativeButton("关闭", null).show();
        holder[0] = dialog;
        BottomSheetHelper.asBottomSheet(dialog);
        trackManagement(dialog);
    }

    private void changeProxyMode(Controller.Mode mode) {
        if (!hasProxyControl(status)) return;
        mutate("已切换到" + mode.label + "模式。", true, () -> {
            Module.run(mode.command, null);
            return Module.status();
        });
    }

    private void showGroups(List<Controller.Group> groups) {
        if (groups.isEmpty()) {
            AlertDialog empty = trackDialog(new AlertDialog.Builder(this).setTitle("代理组与节点")
                .setMessage("当前配置没有可手动选择的代理组。").setPositiveButton("关闭", null).show());
            BottomSheetHelper.styleAlert(empty);
            return;
        }
        List<Controller.Group> ordered = new ArrayList<>(groups);
        ordered.sort(Comparator.comparing((Controller.Group group) -> ProxyGroupSection.of(group.name()))
            .thenComparing(group -> !ProxyGroupSection.isProxies(group.name())));
        List<PolicyItem> items = new ArrayList<>();
        for (int i = 0; i < ordered.size(); i++) {
            Controller.Group group = ordered.get(i);
            items.add(new PolicyItem(group.name(), "当前出口 · " + groupRoute(group, groups),
                group.current().equals("DIRECT") ? "直连" : group.automatic() ? "自动" : "手动", false, true, i,
                ProxyGroupSection.of(group.name()).label));
        }
        showPolicyList("代理组与节点", groups.size() + " 个代理组 · 点击查看可选节点", "搜索代理组或当前出口", items,
            (dialog, index) -> { dialog.dismiss(); showNodes(ordered.get(index), groups, null); }, null, null,
            index -> ordered.get(index).name(), false, "");
    }

    private String groupRoute(Controller.Group group, List<Controller.Group> groups) {
        List<String> route = Controller.route(group, groups);
        if (route.isEmpty()) return "尚未选择";
        return TextUtils.join(" → ", route.stream().map(Controller::outletLabel).toArray());
    }

    private void showNodes(Controller.Group group, List<Controller.Group> groups, Runnable browseGroups) {
        if (Profile.PRIVATE_OUTLET.equals(group.name())) {
            execute("", () -> {
                RoutingStore.State state = new RoutingStore(this).load();
                String provider = state.privateNodesEnabled() && !state.privateNodes().isEmpty()
                    ? Profile.privateProviderName(state.source()) : "";
                return new PrivateNodePicker(group, groups, browseGroups, provider);
            });
            return;
        }
        showNodes(group, groups, browseGroups, "");
    }

    private record PrivateNodePicker(Controller.Group group, List<Controller.Group> groups, Runnable browseGroups, String provider) {}

    private void showNodes(Controller.Group group, List<Controller.Group> groups, Runnable browseGroups, String provider) {
        List<PolicyItem> items = new ArrayList<>();
        for (int i = 0; i < group.options().size(); i++) {
            String option = group.options().get(i);
            String detail = option.equals("DIRECT") ? "直接连接，不经过代理"
                : option.equals("REJECT") || option.equals("REJECT-DROP") ? "拒绝连接" : "代理节点";
            for (Controller.Group candidate : groups) if (candidate.name().equals(option)) {
                detail = "代理组 · " + groupRoute(candidate, groups);
                break;
            }
            boolean selected = option.equals(group.current());
            items.add(new PolicyItem(Controller.outletLabel(option), detail,
                selected ? "当前" : "", selected, false, i, ""));
        }
        showPolicyList(group.name() + " · 选择出口", group.options().size() + " 个选项 · 点击切换", "搜索节点或代理组", items,
            (dialog, index) -> {
                dialog.dismiss();
                String option = group.options().get(index);
                if (!option.equals(group.current())) selectNode(group.name(), option);
            }, group.automatic() ? () -> selectNode(group.name(), null) : null, browseGroups, group.options()::get, true, provider);
    }

    private record PolicyItem(String title, String detail, String badge, boolean selected, boolean navigates,
                              int index, String section) {}

    private void showPolicyList(String title, String subtitle, String hint, List<PolicyItem> items,
                                BiConsumer<AlertDialog, Integer> onPick, Runnable reset, Runnable browseGroups,
                                java.util.function.IntFunction<String> testName, boolean nodePicker, String provider) {
        if (policyDialog != null) policyDialog.dismiss();
        LinearLayout header = column();
        header.setPadding(dp(20), 0, dp(20), dp(10));
        header.addView(BottomSheetHelper.grabber(this), new LinearLayout.LayoutParams(-1, -2));
        add(header, ui.title(title, 20), 4);
        add(header, label(subtitle, 12, MUTED, false), 6);
        PolicyAdapter adapter = new PolicyAdapter(items, testName, nodePicker, provider);
        if (nodePicker) adapter.addControls(header);
        AppUi.SearchBar searchBar = ui.searchBar(hint);
        EditText search = searchBar.input();
        add(header, searchBar.container(), 12);
        adapter.filter("");
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                String query = text.toString().trim().toLowerCase(Locale.ROOT);
                adapter.filter(query);
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setCustomTitle(header)
            .setAdapter(adapter, null).setNegativeButton("关闭", null);
        if (reset != null) builder.setNeutralButton("恢复自动", (dialog, which) -> reset.run());
        if (browseGroups != null) builder.setPositiveButton("所有代理组", (dialog, which) -> browseGroups.run());
        AlertDialog dialog = builder.show();
        policyDialog = dialog;
        dialog.setOnDismissListener(dismissed -> {
            adapter.close();
            if (policyDialog == dialog) policyDialog = null;
        });
        dialog.getListView().setDivider(null);
        dialog.getListView().setPadding(dp(12), dp(4), dp(12), dp(8));
        dialog.getListView().setClipToPadding(false);
        dialog.getListView().setOnItemClickListener((parent, view, index, id) -> {
            if (adapter.configGeneration != RoutingStore.generation(this)) { adapter.refreshItems(); return; }
            PolicyItem item = adapter.getItem(index);
            if (item != null && item.index() >= 0 && !busy) onPick.accept(dialog, item.index());
        });
        BottomSheetHelper.asBottomSheet(dialog);
        enableSearchKeyboard(dialog);
    }

    private record PolicyRow(LinearLayout card, TextView title, TextView detail, ImageView favorite, TextView badge, ImageView arrow) {}

    private final class PolicyAdapter extends BaseAdapter {
        private final List<PolicyItem> entries = new ArrayList<>();
        private final List<PolicyItem> source;
        private final List<String> names = new ArrayList<>();
        private final java.util.function.IntFunction<String> testName;
        private final boolean nodePicker;
        private final String favoritesKey;
        private final Set<String> favorites;
        private final NodeLatencyBatch tests;
        private NodeLatencyBatch.Snapshot measurement;
        private String query = "";
        private boolean sortByDelay;
        private boolean hideFailed;
        private boolean closed;
        private final int configGeneration = RoutingStore.generation(MainActivity.this);
        private Button batchButton;
        private TextView progress;
        private final Runnable update = this::refreshItems;

        PolicyAdapter(List<PolicyItem> items, java.util.function.IntFunction<String> testName, boolean nodePicker, String provider) {
            this.source = items;
            this.testName = testName;
            this.nodePicker = nodePicker;
            for (PolicyItem item : items) names.add(testName.apply(item.index()));
            favoritesKey = NodeList.favoritesKey(subscriptions == null ? "" : subscriptions.activeAddress());
            favorites = new LinkedHashSet<>(appPreferences().getStringSet(favoritesKey, java.util.Collections.emptySet()));
            sortByDelay = appPreferences().getBoolean("node_sort_delay", false);
            hideFailed = appPreferences().getBoolean("node_hide_failed", false);
            tests = new NodeLatencyBatch(name -> Controller.testDelay(name, provider, NetworkCheck.GOOGLE), () -> main.post(update));
            measurement = tests.snapshot();
        }

        void addControls(LinearLayout header) {
            LinearLayout controls = new LinearLayout(MainActivity.this);
            batchButton = pickerControl("测本组", false);
            batchButton.setOnClickListener(view -> {
                if (measurement.running()) tests.cancel();
                else if (!busy) tests.start(names);
            });
            Button order = pickerControl("延迟排序", sortByDelay);
            order.setOnClickListener(view -> {
                sortByDelay = !sortByDelay;
                appPreferences().edit().putBoolean("node_sort_delay", sortByDelay).apply();
                stylePickerChip(order, sortByDelay);
                refreshItems();
            });
            Button hide = pickerControl("隐藏失败", hideFailed);
            hide.setOnClickListener(view -> {
                hideFailed = !hideFailed;
                appPreferences().edit().putBoolean("node_hide_failed", hideFailed).apply();
                stylePickerChip(hide, hideFailed);
                refreshItems();
            });
            for (Button control : new Button[] {batchButton, order, hide}) {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(40), 1);
                if (controls.getChildCount() > 0) params.setMarginStart(dp(8));
                controls.addView(control, params);
            }
            add(header, controls, 12);
            progress = label("Google 204 延迟 · 点击星标收藏并置顶", 11, MUTED, false);
            add(header, progress, 8);
        }

        private Button pickerControl(String title, boolean active) {
            Button control = button(title, false);
            control.setTextSize(12);
            control.setMinHeight(dp(40));
            control.setMinimumHeight(dp(40));
            control.setPadding(dp(6), 0, dp(6), 0);
            control.setSingleLine(true);
            stylePickerChip(control, active);
            return control;
        }

        private void stylePickerChip(Button control, boolean active) {
            control.setSelected(active);
            control.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                active ? ui.outlined(ACCENT_SOFT, 12, MINT, dp(1)) : ui.surface(SURFACE_ALT, 12), null));
            control.setTextColor(active ? MINT : TEXT);
        }

        private void measure(int index) {
            if (!closed && !busy) tests.startOne(testName.apply(index));
        }

        void close() {
            closed = true;
            tests.close();
            main.removeCallbacks(update);
        }

        void filter(String query) {
            this.query = query;
            refreshItems();
        }

        private void refreshItems() {
            if (closed || isDestroyed()) return;
            if (configGeneration != RoutingStore.generation(MainActivity.this)) {
                if (policyDialog != null) policyDialog.dismiss();
                showMessage("配置已变化，请重新打开代理组。");
                return;
            }
            measurement = tests.snapshot();
            if (batchButton != null) {
                batchButton.setText(measurement.running() ? "停止测速" : "测本组");
                batchButton.setEnabled(names.stream().anyMatch(NodeList::testable));
                String count = measurement.total() == 0 ? "" : (measurement.running() ? "测速中 " : "已测 ")
                    + measurement.completed() + "/" + measurement.total() + " · ";
                progress.setText(count + "Google 204 延迟 · 收藏置顶");
            }
            entries.clear();
            String section = "";
            List<PolicyItem> ordered = source;
            if (nodePicker) {
                ordered = new ArrayList<>();
                for (int index : NodeList.order(names, favorites, measurement.delays(), sortByDelay, hideFailed)) {
                    ordered.add(source.get(index));
                }
            }
            for (PolicyItem item : ordered) {
                if (!(item.title() + " " + item.detail()).toLowerCase(Locale.ROOT).contains(query)) continue;
                if (!item.section().isEmpty() && !section.equals(item.section())) {
                    section = item.section();
                    entries.add(new PolicyItem(section, "", "", false, false, -1, ""));
                }
                entries.add(item);
            }
            notifyDataSetChanged();
        }

        @Override public int getCount() { return Math.max(1, entries.size()); }
        @Override public PolicyItem getItem(int index) { return index < entries.size() ? entries.get(index) : null; }
        @Override public long getItemId(int index) { return index; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int index) {
            PolicyItem item = getItem(index);
            return item != null && item.index() >= 0;
        }
        @Override public View getView(int index, View reusable, ViewGroup parent) {
            PolicyItem item = getItem(index);
            if (item == null) {
                TextView empty = label(nodePicker && hideFailed ? "没有可显示的项目\n可关闭“隐藏失败”或修改搜索" : "没有匹配的项目", 14, MUTED, false);
                empty.setPadding(dp(20), dp(32), dp(20), dp(32));
                empty.setGravity(Gravity.CENTER);
                return empty;
            }
            if (item.index() < 0) {
                TextView heading = ui.sectionTitle(item.title());
                heading.setPadding(dp(8), dp(12), dp(8), dp(4));
                heading.setAccessibilityHeading(true);
                return heading;
            }
            LinearLayout row;
            PolicyRow holder;
            if (reusable instanceof LinearLayout layout && reusable.getTag() instanceof PolicyRow existing) {
                row = layout;
                holder = existing;
            } else {
                row = column();
                row.setPadding(dp(4), dp(4), dp(4), dp(4));
                LinearLayout card = new LinearLayout(MainActivity.this);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(dp(14), dp(13), dp(12), dp(13));
                card.setDuplicateParentStateEnabled(true);
                LinearLayout details = column();
                card.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
                TextView name = label("", 15, TEXT, true);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                add(details, name, 0);
                TextView detail = label("", 11, MUTED, false);
                detail.setMaxLines(2);
                detail.setEllipsize(TextUtils.TruncateAt.END);
                add(details, detail, 5);
                ImageView favorite = new ImageView(MainActivity.this);
                favorite.setScaleType(ImageView.ScaleType.FIT_CENTER);
                favorite.setPadding(dp(10), dp(12), dp(10), dp(12));
                favorite.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE_NEUTRAL), null, ui.surface(Color.WHITE, 20)));
                card.addView(favorite, new LinearLayout.LayoutParams(dp(40), dp(44)));
                TextView badge = label("", 11, MINT, true);
                ui.tnum(badge);
                badge.setSingleLine(true);
                badge.setGravity(Gravity.CENTER);
                badge.setMinHeight(dp(32));
                badge.setPadding(dp(10), dp(6), dp(10), dp(6));
                LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(-2, -2);
                badgeParams.setMarginStart(dp(6));
                card.addView(badge, badgeParams);
                ImageView arrow = new ImageView(MainActivity.this);
                arrow.setScaleType(ImageView.ScaleType.FIT_CENTER);
                arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(dp(16), dp(16));
                arrowParams.setMarginStart(dp(8));
                card.addView(arrow, arrowParams);
                add(row, card, 0);
                holder = new PolicyRow(card, name, detail, favorite, badge, arrow);
                row.setTag(holder);
            }
            holder.title().setText(item.title());
            holder.detail().setText(item.detail());
            String name = testName.apply(item.index());
            boolean testable = NodeList.testable(name);
            boolean measurable = testable || name.equals("DIRECT");
            boolean favorite = favorites.contains(name);
            holder.favorite().setVisibility(nodePicker && testable ? View.VISIBLE : View.GONE);
            Drawable star = getDrawable(favorite ? R.drawable.ic_star_filled : R.drawable.ic_star_outline);
            if (star != null) {
                star = star.mutate();
                star.setTint(favorite ? AMBER : SUBTLE);
                holder.favorite().setImageDrawable(star);
            }
            holder.favorite().setContentDescription((favorite ? "取消收藏 " : "收藏 ") + item.title());
            holder.favorite().setOnClickListener(view -> {
                if (!favorites.add(name)) favorites.remove(name);
                appPreferences().edit().putStringSet(favoritesKey, new LinkedHashSet<>(favorites)).apply();
                refreshItems();
            });
            Integer delay = measurement.delays().get(name);
            if (!measurable) {
                holder.badge().setText(item.badge());
                holder.badge().setVisibility(item.badge().isEmpty() ? View.GONE : View.VISIBLE);
                holder.badge().setContentDescription(item.badge());
                holder.badge().setEnabled(false);
                holder.badge().setClickable(false);
                holder.badge().setOnClickListener(null);
            } else {
                holder.badge().setText(measurement.pending().contains(name) ? "…"
                    : delay == null ? "测速" : delay > 0 ? delay + " ms" : "失败");
                holder.badge().setVisibility(View.VISIBLE);
                holder.badge().setContentDescription(item.title() + " · Google 204 延迟测速 · " + holder.badge().getText());
                holder.badge().setEnabled(!measurement.running());
                holder.badge().setClickable(true);
                holder.badge().setOnClickListener(view -> measure(item.index()));
            }
            int badgeTextColor;
            int badgeBgColor;
            if (!measurable || measurement.pending().contains(name) || delay == null) {
                boolean accent = item.selected() || item.badge().equals("直连") || item.badge().equals("自动");
                badgeTextColor = accent ? MINT : MUTED;
                badgeBgColor = accent ? ACCENT_SOFT : SURFACE_ELEVATED;
            } else if (delay <= 0) {
                badgeTextColor = RED;
                badgeBgColor = RED_SOFT;
            } else if (delay < 200) {
                badgeTextColor = MINT;
                badgeBgColor = ACCENT_SOFT;
            } else if (delay < 500) {
                badgeTextColor = AMBER;
                badgeBgColor = AMBER_SOFT;
            } else {
                badgeTextColor = RED;
                badgeBgColor = RED_SOFT;
            }
            holder.badge().setTextColor(badgeTextColor);
            holder.badge().setBackground(ui.surface(badgeBgColor, 100));
            holder.card().setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                ui.outlined(item.selected() ? ACCENT_SOFT : SURFACE_ALT, 16,
                    item.selected() ? MINT : BORDER, dp(1)), null));
            if (item.navigates() || item.selected()) {
                Drawable icon = getDrawable(item.navigates() ? R.drawable.ic_chevron_right : R.drawable.ic_check);
                if (icon != null) {
                    icon = icon.mutate();
                    icon.setTint(item.selected() ? MINT : SUBTLE);
                    holder.arrow().setImageDrawable(icon);
                }
                holder.arrow().setVisibility(View.VISIBLE);
            } else {
                holder.arrow().setVisibility(View.INVISIBLE);
            }
            return row;
        }
    }

    private void selectNode(String group, String node) {
        mutate(node == null ? "已恢复自动选点。" : "已切换到 " + node + "。", true, () -> {
            Controller.select(group, node);
            return Module.status();
        });
    }

    private void openAppRouting() {
        openAppRouting(null);
    }

    private void openAppRouting(ProfileRulesTarget target) {
        routingFilter = AppCategories.APPS;
        routingQuery = "";
        boolean allowRoot = appPreferences().getBoolean(ROOT_INVENTORY, false);
        if (InstalledAppsAccess.needsRequest(this)) {
            requestAppRoutingPermission(target);
            return;
        }
        loadAppRouting(allowRoot, false, target);
    }

    private void requestAppRoutingPermission(ProfileRulesTarget target) {
        pendingAppRoutingTarget = target;
        requestPermissions(new String[] {InstalledAppsAccess.RUNTIME_PERMISSION}, REQUEST_APP_LIST);
    }

    private void openAppRoutingSettings(ProfileRulesTarget target) {
        pendingAppRoutingTarget = target;
        try {
            startActivityForResult(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())), APP_LIST_SETTINGS);
        } catch (android.content.ActivityNotFoundException error) {
            pendingAppRoutingTarget = null;
            showMessage("无法打开系统应用设置。");
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == REQUEST_NOTIFICATIONS) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) enableNotificationControl();
            else showMessage("开启通知栏控制需要在系统设置中允许 MinClash 通知。");
            return;
        }
        if (request == REQUEST_SUBSCRIPTION_NOTIFICATIONS) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                worker.execute(this::refreshSubscriptionCatalog);
            } else showMessage("到期提醒需要通知权限，可在「订阅显示与提醒」中重新开启。");
            render();
            return;
        }
        if (request == REQUEST_APP_LIST) resumeAppRouting();
        if (request == REQUEST_WEBRTC_APP_LIST) {
            routingLoader.invalidate();
            openWebRtcRules();
        }
    }

    private void resumeAppRouting() {
        ProfileRulesTarget target = pendingAppRoutingTarget;
        pendingAppRoutingTarget = null;
        refreshAppRouting(appPreferences().getBoolean(ROOT_INVENTORY, false), target);
    }

    private void refreshAppRouting(boolean allowRoot, ProfileRulesTarget target) {
        invalidateAppRouting();
        loadAppRouting(allowRoot, false, target);
    }

    private void enableRootRouting(ProfileRulesTarget target) {
        invalidateAppRouting();
        loadAppRouting(true, true, target);
    }

    private void invalidateAppRouting() {
        routingEpoch++;
        routingSnapshot = null;
        lastRoutingAttempt = -30000;
        routingLoader.invalidate();
        routingIcons.invalidate();
    }

    private AppRouting.Screen cachedAppRouting(boolean allowRoot) {
        RoutingSnapshot snapshot = routingSnapshot;
        if (snapshot == null || snapshot.screen().allowRoot() != allowRoot
            || snapshot.version() != RoutingStore.generation(this) || SystemClock.elapsedRealtime() - snapshot.time() >= 60000) return null;
        return snapshot.screen();
    }

    private void warmAppRouting() {
        if (!visible || selectedPage != 1 || busy || status == null || !status.enabled || !status.profile
            || SystemClock.elapsedRealtime() - lastRoutingAttempt < 30000) return;
        boolean allowRoot = appPreferences().getBoolean(ROOT_INVENTORY, false);
        if (cachedAppRouting(allowRoot) == null) readAppRouting(allowRoot);
    }

    private CompletableFuture<RoutingSnapshot> readAppRouting(boolean allowRoot) {
        if (routingRead != null && routingRead.root() == allowRoot && routingRead.epoch() == routingEpoch
            && !routingRead.result().isDone()) return routingRead.result();
        int epoch = routingEpoch;
        Module.Status current = status;
        CompletableFuture<RoutingSnapshot> result = new CompletableFuture<>();
        routingRead = new RoutingRead(allowRoot, epoch, result);
        lastRoutingAttempt = SystemClock.elapsedRealtime();
        result.thenAccept(snapshot -> main.post(() -> {
            if (!isDestroyed() && snapshot.epoch() == routingEpoch) routingSnapshot = snapshot;
        }));
        worker.execute(() -> {
            try {
                int version = RoutingStore.generation(this);
                AppRouting.Screen screen = routingLoader.load(this, allowRoot, current);
                result.complete(new RoutingSnapshot(screen, epoch, version, SystemClock.elapsedRealtime()));
            } catch (Exception error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    private void loadAppRouting(boolean allowRoot, boolean rememberRoot, ProfileRulesTarget target) {
        if (target != null) {
            Module.Status current = status;
            execute("", false, () -> {
                RoutingStore.SavedProfile profile = RoutingMutations.run(this, () -> readRulesProfile(target));
                return new ProfileAppRouting(target, profile, routingLoader.load(this, allowRoot, current, profile.state()));
            }, error -> {
                if (error != null) showMessage(error.getMessage() == null ? "无法读取这份配置的应用分流。" : error.getMessage());
                else if (rememberRoot) appPreferences().edit().putBoolean(ROOT_INVENTORY, true).apply();
            });
            return;
        }
        AppRouting.Screen cached = cachedAppRouting(allowRoot);
        if (cached != null && (!cached.systemInventoryEmpty() || cached.rootInventory()) && !rememberRoot) {
            showAppRouting(cached);
            return;
        }
        TextView title = routingTitle(true);
        title.setPaddingRelative(dp(20), dp(12), dp(20), 0);
        AlertDialog loading = new AlertDialog.Builder(this).setCustomTitle(title)
            .setMessage("正在读取应用和出口…").setNegativeButton("关闭", null).show();
        BottomSheetHelper.styleAlert(loading);
        title.setOnClickListener(view -> {
            if (busy) return;
            loading.dismiss();
            openPersonalRules(loading);
        });
        readAppRouting(allowRoot).whenComplete((snapshot, error) -> main.post(() -> {
            if (isDestroyed() || !loading.isShowing()) return;
            if (error != null) {
                loading.setMessage(error.getMessage() == null ? "无法读取应用分流。" : error.getMessage());
                return;
            }
            loading.dismiss();
            if (!visible || snapshot.epoch() != routingEpoch) return;
            if (rememberRoot) appPreferences().edit().putBoolean(ROOT_INVENTORY, true).apply();
            showAppRouting(snapshot.screen());
        }));
    }

    private String iconSummary(AppRouting.Screen screen) {
        int loaded = 0, missing = 0;
        boolean denied = false;
        for (AppRouting.Entry app : screen.applications()) {
            if (!app.installed()) continue;
            AppIconLoader.Result icon = routingIcons.get(app.packageName());
            if (icon == null) continue;
            if (icon.bitmap() != null) loaded++;
            else { missing++; denied |= icon.issue().equals("permission"); }
        }
        return "已加载 " + loaded + " 个，按列表显示需要继续读取"
            + (missing == 0 ? "。" : "；" + missing + " 个读取失败" + (denied ? "，存在权限拒绝。" : "。"));
    }

    private void showAppPermissions(AppRouting.Screen screen, AlertDialog listDialog, ProfileRulesTarget target) {
        if (busy) return;
        boolean requestable = InstalledAppsAccess.needsRequest(this);
        String query = Build.VERSION.SDK_INT < 30 ? "此 Android 版本无需单独申请"
            : checkSelfPermission("android.permission.QUERY_ALL_PACKAGES") == android.content.pm.PackageManager.PERMISSION_GRANTED
                ? "已授予（普通权限，无需弹窗）" : "未授予";
        String runtime = !InstalledAppsAccess.supportsRequest(this) ? "此系统未提供动态申请入口"
            : requestable ? "尚未授予，可点击下方申请" : "已授予";
        boolean rootOption = !requestable && !screen.allowRoot() && screen.applications().stream().anyMatch(app -> {
            AppIconLoader.Result icon = routingIcons.get(app.packageName());
            return icon != null && icon.bitmap() == null;
        });
        AlertDialog permDialog = new AlertDialog.Builder(this).setTitle("应用列表与图标权限")
            .setMessage("查询已安装应用：" + query + "\n\n系统动态权限：" + runtime + "\n\n应用图标：" + iconSummary(screen)
                + "\n\n系统“应用权限”页主要展示可动态申请的权限，“未请求任何权限”不代表查询权限未声明。"
                + "\n\n图标读取失败也可能是应用被隐藏、已卸载或资源不可用；这里会按实际结果提示。")
            .setNegativeButton("关闭", null)
            .setNeutralButton("应用设置", (dialog, which) -> {
                listDialog.dismiss();
                openAppRoutingSettings(target);
            })
            .setPositiveButton(requestable ? "申请权限" : rootOption ? "用 Root 补充读取" : "重新读取", (dialog, which) -> {
                listDialog.dismiss();
                if (requestable) requestAppRoutingPermission(target);
                else if (rootOption) enableRootRouting(target);
                else refreshAppRouting(appPreferences().getBoolean(ROOT_INVENTORY, false), target);
            }).show();
        BottomSheetHelper.styleAlert(permDialog);
    }

    private void showAppRouting(AppRouting.Screen screen) {
        showAppRouting(screen, null);
    }

    private void showAppRouting(AppRouting.Screen screen, ProfileAppRouting scoped) {
        ProfileRulesTarget target = scoped == null ? null : scoped.target();
        boolean active = scoped == null || scoped.profile().active();
        if (screen.systemInventoryEmpty() && !screen.rootInventory() && (scoped == null || screen.applications().isEmpty())) {
            String reason = !InstalledAppsAccess.supportsRequest(this)
                ? "此系统没有可弹窗申请的应用列表权限；已声明的查询权限在安装时授予，但普通查询仍未返回其他应用。"
                : InstalledAppsAccess.needsRequest(this) ? "读取应用列表权限尚未授予，普通查询未返回其他应用。"
                : "读取应用列表权限已授予，但普通查询仍未返回其他应用。";
            TextView title = target == null ? routingTitle(true) : label("应用分流 · " + target.name(), 20, TEXT, true);
            title.setPaddingRelative(dp(20), 0, dp(20), 0);
            AlertDialog unavailable = new AlertDialog.Builder(this).setCustomTitle(title)
                .setMessage("未能读取应用列表。\n\n" + reason
                    + "\n\n可前往应用设置检查权限，或使用现有 Root 授权读取。选择 Root 后会记住此选择，每次仍先尝试普通查询。")
                .setNegativeButton("取消", null)
                .setNeutralButton("应用设置", (dialog, which) -> openAppRoutingSettings(target))
                .setPositiveButton("用 Root 读取", (dialog, which) -> enableRootRouting(target)).show();
            if (target == null) title.setOnClickListener(view -> openPersonalRules(unavailable));
            BottomSheetHelper.styleAlert(unavailable);
            trackManagement(unavailable);
            return;
        }
        LinearLayout content = column();
        AlertDialog[] listDialog = new AlertDialog[1];
        Runnable[] switchToPersonal = new Runnable[1];
        content.setPadding(dp(20), 0, dp(20), dp(8));
        content.addView(BottomSheetHelper.grabber(this), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        View titleView;
        TextView titleForEnable = null;
        if (target == null) {
            titleView = routingSwitcher(true, () -> {
                if (!busy && switchToPersonal[0] != null) switchToPersonal[0].run();
            });
            heading.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
        } else {
            titleForEnable = ui.title("应用分流", 20);
            titleForEnable.setAccessibilityHeading(true);
            titleView = titleForEnable;
            heading.addView(titleForEnable, new LinearLayout.LayoutParams(0, -2, 1));
        }
        Button permission = button("权限", false);
        permission.setTextSize(12);
        permission.setMinHeight(dp(36));
        permission.setMinimumHeight(dp(36));
        permission.setPadding(dp(12), dp(6), dp(12), dp(6));
        permission.setOnClickListener(view -> showAppPermissions(screen, listDialog[0], target));
        LinearLayout.LayoutParams permissionParams = new LinearLayout.LayoutParams(-2, -2);
        permissionParams.setMarginStart(dp(8));
        permissionParams.setMarginEnd(dp(6));
        heading.addView(permission, permissionParams);
        Button info = button("说明", false);
        info.setTextSize(12);
        info.setMinHeight(dp(36));
        info.setMinimumHeight(dp(36));
        info.setPadding(dp(12), dp(6), dp(12), dp(6));
        info.setOnClickListener(view -> {
            AlertDialog infoDialog = new AlertDialog.Builder(this).setTitle("应用分流说明")
                .setMessage("• 个人选择优先于订阅规则，仅在规则模式下生效。\n\n"
                    + (ExperimentalFeatures.enabled(this) ? "• “直连”仍经过 TUN；“绕过 TUN”让应用自己的 TCP／UDP 直接使用手机网络，在所有模式下生效。只能选择普通且独立 UID 的应用，同包名的其他 Android 资料也会一并绕过。\n\n"
                    + "• 有绕过应用时，DNS 改为返回真实 IP，防止虚拟 IP 导致游戏断网；系统代发的 DNS 仍可能经过 TUN。不能同时启用域名查询保护，也不能绕过已受防泄漏保护的应用。\n\n"
                    + "• 修改绕过设置会短暂重建 TUN，保存后请重新打开游戏；游戏卸载重装后，可在应用分流列表点击“重新应用绕过”，再保存并应用，或重启 TUN。\n\n" : "")
                    + "• 选择“跟随订阅规则”可移除个人设置。普通分流热更新后，现有连接继续使用原出口，规则模式下的新连接使用新规则。\n\n"
                    + "• “系统”包含系统应用和组件，“Google”按包名归类。自定义分类可包含任意应用，只用于筛选。\n\n"
                    + "• 图标按列表显示需要在后台加载，应用列表会短暂缓存；从系统设置返回后重新读取。\n\n"
                    + (screen.allowRoot() ? "读取方式：普通接口优先，必要时使用你选择的 Root 补充读取应用或图标。" : "读取方式：系统应用查询接口。"))
                .setPositiveButton("知道了", null).show();
            BottomSheetHelper.styleAlert(infoDialog);
        });
        heading.addView(info, new LinearLayout.LayoutParams(-2, -2));
        add(content, heading, 4);
        if (target != null) add(content, label(target.name(), 13, TEXT, true), 6);
        TextView count = label("", 12, MUTED, false);
        add(content, count, 8);
        String notice = active ? "可连续修改多个应用，最后保存并应用。" : "保存后在切换到此配置时生效。";
        if (active && ExperimentalFeatures.enabled(this)) notice += "绕过设置统一短暂重连一次。";
        add(content, label(notice, 12, MUTED, false), 6);
        TextView iconHint = label("图标按需加载 · 点此查看权限与读取状态", 11, MUTED, false);
        iconHint.setOnClickListener(view -> showAppPermissions(screen, listDialog[0], target));
        add(content, iconHint, 4);
        TextView saveHint = label("", 12, AMBER, false);
        saveHint.setVisibility(View.GONE);
        add(content, saveHint, 8);
        AppUi.SearchBar searchBar = ui.searchBar("搜索应用名称或包名");
        EditText search = searchBar.input();
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setText(routingQuery);
        add(content, searchBar.container(), 12);
        Button categoryButton = button("应用  ▾", false);
        categoryButton.setSingleLine(true);
        categoryButton.setEllipsize(TextUtils.TruncateAt.END);
        Button manageCategories = button("管理分类", false);
        buttonRow(content, categoryButton, manageCategories, 10);
        List<AppCategories.Category> custom = AppCategories.load(appPreferences());
        Map<String, AppRouting.Choice> pending = new TreeMap<>();
        boolean[] reapply = {false};
        RoutingAdapter adapter = new RoutingAdapter(screen.allowRoot());
        Runnable filter = () -> {
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            routingQuery = search.getText().toString();
            List<AppCategories.Category> categories = AppCategories.all(custom);
            AppCategories.Category category = categories.stream().filter(item -> item.id().equals(routingFilter))
                .findFirst().orElse(categories.get(0));
            routingFilter = category.id();
            categoryButton.setText(category.name() + "  ▾");
            adapter.entries.clear();
            for (AppRouting.Entry original : screen.applications()) {
                AppRouting.Choice edit = pending.get(original.packageName());
                AppRouting.Entry app = edit == null ? original : new AppRouting.Entry(original.label(), original.packageName(), edit.target(), original.installed(), original.system(), original.launchable(), edit.bypassed());
                if (!category.includes(app)) continue;
                if (!(app.label() + " " + app.packageName()).toLowerCase(Locale.ROOT).contains(query)) continue;
                adapter.entries.add(app);
            }
            count.setText("待应用 " + pending.size() + " 项 · " + adapter.entries.size() + " 个应用 · 已指定 " + (screen.state().applications().size() + screen.state().bypassedApps().size()) + " 个");
            adapter.notifyDataSetChanged();
        };
        categoryButton.setOnClickListener(view -> {
            List<AppCategories.Category> categories = AppCategories.all(custom);
            String[] names = categories.stream().map(AppCategories.Category::name).toArray(String[]::new);
            int selected = 0;
            for (int i = 0; i < categories.size(); i++) if (categories.get(i).id().equals(routingFilter)) selected = i;
            AlertDialog filterDialog = trackDialog(new AlertDialog.Builder(this)
                .setCustomTitle(BottomSheetHelper.sheetHeader(this, "筛选应用", "按分类筛选应用列表"))
                .setSingleChoiceItems(names, selected, (dialog, index) -> {
                    dialog.dismiss();
                    routingFilter = categories.get(index).id();
                    filter.run();
                }).setNegativeButton("取消", null).show());
            ui.styleList(filterDialog);
            BottomSheetHelper.asBottomSheet(filterDialog);
        });
        manageCategories.setOnClickListener(view -> showCategoryManager(screen, custom, filter));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { filter.run(); }
            @Override public void afterTextChanged(Editable text) {}
        });
        AlertDialog dialog = new AlertDialog.Builder(this).setCustomTitle(content)
            .setCancelable(false).setAdapter(adapter, null).setNegativeButton(target == null ? "关闭" : "返回", null)
            .setPositiveButton(active ? "保存并应用" : "保存", null)
            .setNeutralButton("重新应用绕过", null).create();
        listDialog[0] = dialog;
        routingIcons.observe(() -> {
            iconHint.setText(iconSummary(screen));
            adapter.notifyDataSetChanged();
        });
        filter.run();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(active && ExperimentalFeatures.enabled(this) ? View.VISIBLE : View.GONE);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (busy || pending.isEmpty() && !reapply[0]) return;
            Map<String, AppRouting.Choice> edits = new TreeMap<>(pending);
            boolean recreateTun = reapply[0];
            List<AppRouting.Entry> changed = screen.applications().stream()
                .filter(app -> edits.containsKey(app.packageName())).collect(java.util.stream.Collectors.toList());
            showMessage("");
            saveHint.setText(active ? "正在保存并应用，请稍候…" : "正在保存应用分流…");
            saveHint.setTextColor(MUTED);
            saveHint.setVisibility(View.VISIBLE);
            for (int which : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL})
                dialog.getButton(which).setEnabled(false);
            permission.setEnabled(false);
            titleView.setEnabled(false);
            categoryButton.setEnabled(false);
            manageCategories.setEnabled(false);
            mutate("", active, () -> {
                java.time.Instant cutoff = java.time.Instant.now();
                RoutingStore.SavedProfile expected = scoped == null ? new RoutingStore.SavedProfile(screen.state(), -1) : scoped.profile();
                var method = new RoutingStore(this).saveAppRouting(expected, edits, recreateTun);
                return new AppRoutingSaved(method, active, changed, cutoff);
            }, error -> {
                // A successful commit must not become a failed save because a later list refresh failed.
                if (error == null || error instanceof RoutingStore.SelectionRestoreFailure) {
                    dialog.dismiss();
                    routingSnapshot = null;
                    if (error != null) BottomSheetHelper.styleAlert(trackDialog(
                        new AlertDialog.Builder(this).setTitle("分流已保存，请检查节点")
                            .setMessage(error.getMessage()).setPositiveButton("知道了", null).show()));
                } else {
                    saveHint.setText((error.getMessage() == null ? "保存失败，请重试。" : error.getMessage())
                        + "\n你的修改已保留在此窗口，点击「重试保存」即可。");
                    saveHint.setTextColor(AMBER);
                    saveHint.announceForAccessibility(saveHint.getText());
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText("重试保存");
                    for (int which : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL})
                        dialog.getButton(which).setEnabled(true);
                    permission.setEnabled(true);
                    titleView.setEnabled(true);
                    categoryButton.setEnabled(true);
                    manageCategories.setEnabled(true);
                }
            });
        });
        Runnable closeList = () -> {
            dialog.dismiss();
            if (target != null) showRuleProfiles(target);
        };
        Runnable closeRouting = () -> {
            if (busy || !dialog.isShowing()) return;
            if (pending.isEmpty() && !reapply[0]) closeList.run();
            else {
                AlertDialog confirm = new AlertDialog.Builder(this).setTitle("放弃未应用的分流修改？")
                    .setNegativeButton("继续编辑", null).setPositiveButton("放弃", (d,w) -> closeList.run()).show();
                BottomSheetHelper.styleAlert(confirm);
            }
        };
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> closeRouting.run());
        bindAppRoutingBack(dialog, closeRouting);
        if (target == null) {
            switchToPersonal[0] = () -> {
                if (busy) return;
                if (pending.isEmpty() && !reapply[0]) openPersonalRules(dialog);
                else {
                    AlertDialog confirm = new AlertDialog.Builder(this).setTitle("切换前放弃未应用的分流修改？")
                        .setNegativeButton("继续编辑", null)
                        .setPositiveButton("放弃并切换", (d, w) -> openPersonalRules(dialog)).show();
                    BottomSheetHelper.styleAlert(confirm);
                }
            };
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            if (busy) return;
            reapply[0] = true;
            count.setText("已安排重新核对绕过应用，点击保存并应用后统一重连。");
        });
        dialog.getListView().setDivider(null);
        dialog.getListView().setPadding(dp(12), dp(4), dp(12), dp(8));
        dialog.getListView().setClipToPadding(false);
        dialog.getListView().setOnItemClickListener((parent, view, index, id) -> {
            if (busy) return;
            AppRouting.Entry app = adapter.getItem(index);
            if (app != null) showAppTarget(screen, app, active, choice -> {
                AppRouting.Choice original = new AppRouting.Choice(screen.state().applications().getOrDefault(app.packageName(), ""), screen.state().bypassedApps().contains(app.packageName()));
                if (original.equals(choice)) pending.remove(app.packageName()); else pending.put(app.packageName(), choice);
                filter.run();
            });
        });
        BottomSheetHelper.asBottomSheet(dialog);
        enableSearchKeyboard(dialog);
    }

    private void bindAppRoutingBack(AlertDialog dialog, Runnable closeRouting) {
        dialog.setOnKeyListener((ignored, key, event) -> {
            if (key != android.view.KeyEvent.KEYCODE_BACK) return false;
            if (event.getAction() == android.view.KeyEvent.ACTION_UP && !event.isCanceled()) closeRouting.run();
            return true;
        });
        if (Build.VERSION.SDK_INT >= 33) {
            OnBackInvokedDispatcher dispatcher = dialog.getOnBackInvokedDispatcher();
            OnBackInvokedCallback callback = closeRouting::run;
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            trackManagement(dialog, () -> {
                dispatcher.unregisterOnBackInvokedCallback(callback);
                routingIcons.stopObserving();
            });
        } else {
            trackManagement(dialog, routingIcons::stopObserving);
        }
    }

    private void showCategoryManager(AppRouting.Screen screen, List<AppCategories.Category> custom, Runnable refresh) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, "自定义分类", "管理应用分组筛选"))
            .setNegativeButton("关闭", null)
            .setPositiveButton("新建分类", (dialog, which) -> editCategory(screen, custom, null, refresh));
        if (custom.isEmpty()) builder.setMessage("把常用应用加入分类，方便在分流列表中查找。");
        else builder.setItems(custom.stream().map(category -> category.name() + "  ·  " + category.members().size() + " 个")
            .toArray(String[]::new), (dialog, which) -> editCategory(screen, custom, custom.get(which), refresh));
        AlertDialog shown = builder.show();
        BottomSheetHelper.asBottomSheet(shown);
    }

    private void editCategory(AppRouting.Screen screen, List<AppCategories.Category> custom,
                              AppCategories.Category existing, Runnable refresh) {
        Set<String> members = new LinkedHashSet<>();
        if (existing != null) members.addAll(existing.members());
        List<AppRouting.Entry> available = new ArrayList<>(screen.applications());
        Set<String> listed = new LinkedHashSet<>();
        for (AppRouting.Entry app : available) listed.add(app.packageName());
        for (String name : members) {
            if (!listed.contains(name)) available.add(new AppRouting.Entry(name, name, "", false, false, false));
        }

        LinearLayout form = column();
        form.setPadding(dp(16), dp(8), dp(16), dp(4));
        EditText name = subscriptionInput("分类名称", InputType.TYPE_CLASS_TEXT);
        if (existing != null) name.setText(existing.name());
        add(form, name, 0);
        EditText search = subscriptionInput("搜索应用名称或包名", InputType.TYPE_CLASS_TEXT);
        add(form, search, 8);
        TextView count = label("", 12, MUTED, false);
        add(form, count, 8);
        ListView choices = new ListView(this);
        choices.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        ArrayAdapter<String> labels = new ArrayAdapter<>(this, android.R.layout.simple_list_item_multiple_choice);
        labels.setNotifyOnChange(false);
        choices.setAdapter(labels);
        form.addView(choices, new LinearLayout.LayoutParams(-1, dp(230)));
        List<AppRouting.Entry> shown = new ArrayList<>();
        Runnable filter = () -> {
            shown.clear();
            labels.setNotifyOnChange(false);
            labels.clear();
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            for (AppRouting.Entry app : available) {
                if (!(app.label() + " " + app.packageName()).toLowerCase(Locale.ROOT).contains(query)) continue;
                shown.add(app);
                labels.add(app.label().equals(app.packageName()) ? app.packageName() : app.label() + "\n" + app.packageName());
            }
            labels.notifyDataSetChanged();
            choices.clearChoices();
            for (int i = 0; i < shown.size(); i++) choices.setItemChecked(i, members.contains(shown.get(i).packageName()));
            count.setText("已选 " + members.size() + " 个应用");
        };
        choices.setOnItemClickListener((parent, view, index, id) -> {
            String app = shown.get(index).packageName();
            if (choices.isItemChecked(index)) members.add(app);
            else members.remove(app);
            count.setText("已选 " + members.size() + " 个应用");
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { filter.run(); }
            @Override public void afterTextChanged(Editable text) {}
        });
        filter.run();
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(existing == null ? "新建分类" : "编辑分类")
            .setView(form).setNegativeButton("取消", null).setPositiveButton("保存", null);
        if (existing != null) builder.setNeutralButton("删除分类", (dialog, which) -> {
            AlertDialog confirmDelete = trackDialog(new AlertDialog.Builder(this).setTitle("删除「" + existing.name() + "」？")
                .setMessage("分类将从列表移除，应用分流规则会保留。")
                .setNegativeButton("取消", null).setPositiveButton("删除", (confirm, action) -> {
                    List<AppCategories.Category> next = new ArrayList<>(custom);
                    next.remove(existing);
                    storeCategories(custom, next, refresh);
                }).show());
            BottomSheetHelper.styleAlert(confirmDelete);
        });
        AlertDialog dialog = trackDialog(builder.show());
        BottomSheetHelper.asBottomSheet(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = name.getText().toString().trim();
            if (value.isEmpty() || value.length() > 24) {
                name.setError("请输入 1–24 字的分类名称");
                return;
            }
            for (AppCategories.Category category : AppCategories.all(custom)) {
                if (category != existing && value.equalsIgnoreCase(category.name())) {
                    name.setError("这个分类名称已存在");
                    return;
                }
            }
            String id = existing == null ? AppCategories.CUSTOM_PREFIX + UUID.randomUUID() : existing.id();
            AppCategories.Category category = new AppCategories.Category(id, value, members);
            List<AppCategories.Category> next = new ArrayList<>(custom);
            if (existing == null) next.add(category);
            else next.set(next.indexOf(existing), category);
            if (storeCategories(custom, next, () -> {
                routingFilter = id;
                refresh.run();
            })) dialog.dismiss();
        });
    }

    private boolean storeCategories(List<AppCategories.Category> current, List<AppCategories.Category> next, Runnable refresh) {
        try {
            AppCategories.save(appPreferences(), next);
            current.clear();
            current.addAll(next);
            refresh.run();
            return true;
        } catch (org.json.JSONException error) {
            showMessage("无法保存分类，请重试。");
            return false;
        }
    }

    private void enableSearchKeyboard(AlertDialog dialog) {
        // AlertDialog's text-editor detection does not inspect its custom title.
        dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
    }

    private record RoutingRow(ImageView icon, TextView missingIcon, TextView name, TextView packageName, TextView policy) {}

    private final class RoutingAdapter extends BaseAdapter {
        final List<AppRouting.Entry> entries = new ArrayList<>();
        private final boolean allowRoot;

        RoutingAdapter(boolean allowRoot) { this.allowRoot = allowRoot; }

        @Override public int getCount() { return Math.max(1, entries.size()); }
        @Override public AppRouting.Entry getItem(int index) { return index < entries.size() ? entries.get(index) : null; }
        @Override public long getItemId(int index) { return index; }
        @Override public boolean isEnabled(int index) { return !entries.isEmpty(); }

        @Override public View getView(int index, View reusable, ViewGroup parent) {
            AppRouting.Entry app = getItem(index);
            if (app == null) {
                LinearLayout empty = column();
                empty.setPadding(dp(20), dp(32), dp(20), dp(32));
                TextView title = label(routingFilter.equals(AppCategories.ASSIGNED) && routingQuery.trim().isEmpty()
                    ? "还没有指定应用" : "没有匹配的应用", 15, TEXT, true);
                title.setGravity(Gravity.CENTER);
                add(empty, title, 0);
                TextView hint = label(routingFilter.equals(AppCategories.ASSIGNED) ? "在“应用”中选择一个 App，为它指定出口。"
                    : "试试其他名称，或切换到“全部”查找系统组件。", 12, MUTED, false);
                hint.setGravity(Gravity.CENTER);
                add(empty, hint, 10);
                return empty;
            }
            LinearLayout row;
            RoutingRow holder;
            if (reusable instanceof LinearLayout layout && reusable.getTag() instanceof RoutingRow existing) {
                row = layout;
                holder = existing;
            } else {
                row = column();
                row.setPadding(dp(4), dp(4), dp(4), dp(4));
                LinearLayout card = new LinearLayout(MainActivity.this);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(dp(12), dp(12), dp(12), dp(12));
                card.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                    ui.outlined(SURFACE_ALT, 16, BORDER, dp(1)), null));
                card.setDuplicateParentStateEnabled(true);
                FrameLayout iconBox = new FrameLayout(MainActivity.this);
                iconBox.setBackground(ui.surface(SURFACE_ELEVATED, 12));
                iconBox.setClipToOutline(true);
                ImageView icon = new ImageView(MainActivity.this);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iconBox.addView(icon, new FrameLayout.LayoutParams(-1, -1));
                TextView missingIcon = label("!", 18, AMBER, true);
                missingIcon.setGravity(Gravity.CENTER);
                iconBox.addView(missingIcon, new FrameLayout.LayoutParams(-1, -1));
                card.addView(iconBox, new LinearLayout.LayoutParams(dp(40), dp(40)));
                LinearLayout details = column();
                LinearLayout.LayoutParams detailsParams = new LinearLayout.LayoutParams(0, -2, 1);
                detailsParams.setMarginStart(dp(12));
                card.addView(details, detailsParams);
                TextView name = label("", 15, TEXT, true);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                add(details, name, 0);
                TextView packageName = label("", 11, MUTED, false);
                packageName.setSingleLine(true);
                packageName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                add(details, packageName, 4);
                TextView policy = label("", 11, MUTED, true);
                policy.setSingleLine(true);
                policy.setEllipsize(TextUtils.TruncateAt.END);
                policy.setMaxWidth(dp(104));
                policy.setPadding(dp(10), dp(5), dp(10), dp(5));
                LinearLayout.LayoutParams policyParams = new LinearLayout.LayoutParams(-2, -2);
                policyParams.setMarginStart(dp(8));
                card.addView(policy, policyParams);
                ImageView arrow = ui.icon(R.drawable.ic_chevron_right, 16, SUBTLE);
                LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(dp(16), dp(16));
                arrowParams.setMarginStart(dp(8));
                card.addView(arrow, arrowParams);
                add(row, card, 0);
                holder = new RoutingRow(icon, missingIcon, name, packageName, policy);
                row.setTag(holder);
            }
            String name = app.label().isEmpty() ? app.packageName() : app.label();
            AppIconLoader.Result icon = routingIcons.get(app.packageName());
            boolean loaded = icon != null && icon.bitmap() != null;
            if (icon == null && app.installed()) routingIcons.request(app.packageName(), allowRoot);
            holder.icon().setImageBitmap(loaded ? icon.bitmap() : null);
            holder.icon().setContentDescription(name + "图标");
            holder.icon().setVisibility(loaded ? View.VISIBLE : View.GONE);
            holder.missingIcon().setVisibility(loaded ? View.GONE : View.VISIBLE);
            holder.missingIcon().setText(icon == null && app.installed() ? "…" : "!");
            holder.missingIcon().setTextColor(icon == null && app.installed() ? MUTED : AMBER);
            boolean denied = icon != null && icon.issue().equals("permission");
            holder.missingIcon().setContentDescription(loaded ? "" : icon == null && app.installed()
                ? "图标正在加载" : denied ? "图标读取无权限" : "图标未能读取");
            holder.name().setText(name);
            holder.packageName().setText(!app.installed() ? "未在应用列表中找到 · " + app.packageName()
                : denied ? "图标读取无权限 · " + app.packageName() : app.packageName());
            holder.policy().setText(app.bypassed() ? "绕过 TUN" : app.target().isEmpty() ? "跟随规则" : app.target().equals("DIRECT") ? "直连" : app.target());
            int policyColor = app.bypassed() ? AMBER : app.assigned() ? MINT : MUTED;
            int policyBg = app.bypassed() ? AMBER_SOFT : app.assigned() ? ACCENT_SOFT : SURFACE_ELEVATED;
            holder.policy().setTextColor(policyColor);
            holder.policy().setBackground(ui.surface(policyBg, 100));
            return row;
        }
    }

    private void showAppTarget(AppRouting.Screen screen, AppRouting.Entry app, boolean active, java.util.function.Consumer<AppRouting.Choice> stage) {
        boolean offersBypass = ExperimentalFeatures.enabled(this) && (app.bypassed() || app.installed() && !app.system());
        List<AppRouting.Choice> choices = AppRouting.choices(screen.targets(), offersBypass);
        String[] labels = choices.stream().map(choice -> choice.label() + (choice.bypassed() ? " · 开发中" : "")).toArray(String[]::new);
        int[] chosen = {choices.indexOf(new AppRouting.Choice(app.target(), app.bypassed()))};
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, app.label(), "选择该应用的分流出口"))
            .setSingleChoiceItems(labels, chosen[0], (view, index) -> chosen[0] = index);
        if (active) dialog.setNeutralButton("当前连接", (view, which) -> showAppConnections(app));
        AlertDialog shown = trackDialog(dialog.setNegativeButton("取消", null).setPositiveButton("暂存", (view, which) -> {
                if (chosen[0] < 0) return;
                AppRouting.Choice choice = choices.get(chosen[0]);
                if (choice.bypassed() == app.bypassed() && choice.target().equals(app.target())) return;
                stage.accept(choice);
            }).show());
        ui.styleList(shown);
        BottomSheetHelper.asBottomSheet(shown);
    }

    private void openProxyDns() {
        if (!canPreviewProfile() || !status.profile) return;
        execute("", () -> RoutingMutations.run(this, () -> {
            RoutingMutations.recoverPending(this);
            RoutingStore.State current = new RoutingStore(this).load();
            boolean eligible = !current.dnsSettings().hasResolverOverrides() && Profile.canUseProxyDns(current.source());
            return new ProxyDnsScreen(current, eligible ? Profile.proxyDnsTargets(current.source()) : List.of(), eligible);
        }));
    }

    private void showProxyDns(ProxyDnsScreen screen) {
        String current = screen.state().proxyDnsTarget();
        List<String> choices = new ArrayList<>();
        choices.add("");
        choices.addAll(screen.targets());
        String[] labels = choices.toArray(String[]::new);
        labels[0] = "跟随原配置";
        int[] selected = {choices.indexOf(current)};

        LinearLayout heading = column();
        heading.setPadding(dp(20), 0, dp(20), dp(12));
        heading.addView(BottomSheetHelper.grabber(this), new LinearLayout.LayoutParams(-1, -2));
        add(heading, ui.title("DNS 查询出口", 20), 4);
        String summary = selected[0] == -1 ? "已保存的代理组不可用 · " + current
            : current.isEmpty() ? "当前设置 · 跟随原配置" : "当前设置 · " + current;
        add(heading, label(summary, 13, selected[0] == -1 ? AMBER : MUTED, false), 6);
        if (screen.targets().isEmpty()) {
            String detail = screen.eligible() ? "当前配置没有可用的代理出口。"
                : screen.state().dnsSettings().hasResolverOverrides() ? "当前配置已在 DNS 高级设置中指定解析器。"
                : "当前配置自带 DNS 设置。此功能适用于未指定 DNS 上游的配置。";
            add(heading, label(detail, 13, MUTED, false), 6);
        } else {
            add(heading, label("常规 DNS 查询通过所选代理。节点域名可通过直连加密 DNS 解析。开启严格 DNS 时以严格 DNS 为准。",
                12, MUTED, false), 6);
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setCustomTitle(heading)
            .setSingleChoiceItems(labels, selected[0], (view, index) -> {
                selected[0] = index;
                ((AlertDialog) view).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!current.equals(choices.get(index)));
            })
            .setNegativeButton("取消", null).setPositiveButton("保存并应用", (view, which) -> {
                if (!canApplyProfile()) {
                    showMessage("TUN 正在切换状态，请稍后再应用。");
                    return;
                }
                String target = choices.get(selected[0]);
                mutate("", true, () -> {
                    var method = new RoutingStore(this).setProxyDns(screen.state(), target);
                    return new ProxyDnsSaved(method, Module.status());
                });
            }).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        trackManagement(dialog);
        ui.styleList(dialog);
        BottomSheetHelper.asBottomSheet(dialog);
    }

    private void openDnsSettings() {
        if (!canPreviewProfile() || !status.profile) return;
        execute("", () -> RoutingMutations.run(this, () -> {
            RoutingMutations.recoverPending(this);
            RoutingStore store = new RoutingStore(this);
            Module.Status current = Module.status();
            return new DnsSettingsScreen(store.load(), store.strictDnsEnabled(current), current.running());
        }));
    }

    private void showDnsSettings(DnsSettingsScreen screen) {
        trackManagement(new DnsSettingsDialog(this).show(screen.state(), screen.strictDns(), screen.running(), (selected, complete) -> {
            if (!canApplyProfile()) { complete.accept(new IOException("TUN 正在切换状态，请稍后再应用。")); return; }
            mutate("", screen.running(), () -> {
                RoutingStore.ApplyMethod method = new RoutingStore(this).setDnsSettings(screen.state(), selected);
                return new ProxyDnsSaved(method, Module.status());
            }, error -> {
                complete.accept(error);
                if (error instanceof RoutingStore.SelectionRestoreFailure) showMessage(error.getMessage());
            });
        }));
    }

    private RulesScreen readPersonalRules() throws Exception {
        RoutingStore.State state = new RoutingStore(this).load();
        List<String> targets = state.selectableRoutingTargets();
        targets.add("REJECT");
        return new RulesScreen(state, RoutingStore.generation(this), targets);
    }

    private LinearLayout routingSwitcher(boolean applications, Runnable onSwitch) {
        LinearLayout track = ui.row();
        track.setPadding(dp(3), dp(3), dp(3), dp(3));
        track.setBackground(ui.surface(SURFACE_ALT, 12));

        TextView appSeg = ui.line(13, applications ? MINT : MUTED, applications);
        appSeg.setText("应用分流");
        appSeg.setGravity(Gravity.CENTER);
        appSeg.setMinHeight(dp(38));
        appSeg.setPadding(dp(10), 0, dp(10), 0);
        if (applications) {
            appSeg.setBackground(ui.outlined(AppUi.isLightMode() ? CARD : ACCENT_SOFT, 10, MINT, dp(1)));
            appSeg.setAccessibilityHeading(true);
        } else {
            appSeg.setContentDescription("应用分流，点击切换到应用分流");
            appSeg.setFocusable(true);
            appSeg.setOnClickListener(view -> onSwitch.run());
        }
        track.addView(appSeg, new LinearLayout.LayoutParams(0, -2, 1));

        TextView ruleSeg = ui.line(13, !applications ? MINT : MUTED, !applications);
        ruleSeg.setText("域名与 IP");
        ruleSeg.setGravity(Gravity.CENTER);
        ruleSeg.setMinHeight(dp(38));
        ruleSeg.setPadding(dp(10), 0, dp(10), 0);
        if (!applications) {
            ruleSeg.setBackground(ui.outlined(AppUi.isLightMode() ? CARD : ACCENT_SOFT, 10, MINT, dp(1)));
            ruleSeg.setAccessibilityHeading(true);
        } else {
            ruleSeg.setContentDescription("域名与 IP 分流，点击切换到域名与 IP 分流");
            ruleSeg.setFocusable(true);
            ruleSeg.setOnClickListener(view -> onSwitch.run());
        }
        track.addView(ruleSeg, new LinearLayout.LayoutParams(0, -2, 1));
        return track;
    }

    private TextView routingTitle(boolean applications) {
        String current = applications ? "应用分流" : "域名与 IP 分流";
        String other = applications ? "域名与 IP 分流" : "应用分流";
        TextView title = label(current + " ⇄", 20, TEXT, true);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setMinHeight(dp(48));
        title.setFocusable(true);
        title.setAccessibilityHeading(true);
        title.setContentDescription(current + "，点击切换到" + other);
        return title;
    }

    private void openPersonalRules(AlertDialog previous) {
        execute("", false, this::readPersonalRules, error -> {
            if (error == null) previous.dismiss();
            else BottomSheetHelper.styleAlert(trackDialog(new AlertDialog.Builder(this).setMessage(error.getMessage() == null
                ? "无法读取域名与 IP 分流。" : error.getMessage()).setPositiveButton("知道了", null).show()));
        });
    }

    private void showPersonalRules(RulesScreen screen) {
        List<PersonalRules.Rule> rules = screen.state().rules();
        LinearLayout heading = column();
        heading.setPadding(dp(20), 0, dp(20), dp(10));
        heading.addView(BottomSheetHelper.grabber(this), new LinearLayout.LayoutParams(-1, -2));
        AlertDialog[] holder = new AlertDialog[1];
        View switcher = routingSwitcher(false, () -> {
            if (busy || holder[0] == null) return;
            holder[0].dismiss();
            openAppRouting();
        });
        add(heading, switcher, 4);
        add(heading, label("应用分流 → 本列表顺序 → 订阅规则", 12, MUTED, false), 8);
        AppUi.SearchBar searchBar = ui.searchBar("搜索域名、网段或出口");
        EditText search = searchBar.input();
        add(heading, searchBar.container(), 10);
        TextView count = label("共 " + rules.size() + " 条 · 仅规则模式生效", 11, MUTED, false); add(heading, count, 8);
        AppUi.Summaries adapter = ui.new Summaries();
        java.util.function.Consumer<String> filter = query -> {
            List<AppUi.Summary> rows = new ArrayList<>();
            for (int i = 0; i < rules.size(); i++) {
                PersonalRules.Rule rule = rules.get(i);
                String type = new String[] {"精确域名", "域名及子域名", "IPv4 网段", "IPv6 网段"}[java.util.Arrays.asList(PersonalRules.TYPES).indexOf(rule.type())];
                if ((type + " " + rule.type() + " " + rule.value() + " " + rule.target()).toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT).trim())) {
                    rows.add(new AppUi.Summary(rule.value(), type + " · 出口 " + Controller.outletLabel(rule.target()), "#" + (i + 1), i));
                }
            }
            adapter.empty(rules.isEmpty() ? "还没有自定义规则\n点击“添加规则”开始设置" : "没有匹配的规则\n试试清空搜索或更换关键词");
            adapter.set(rows); count.setText("共 " + rules.size() + " 条 · 匹配 " + rows.size() + " 条 · 规则模式生效");
        };
        filter.accept("");
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { filter.accept(s.toString()); }
            public void afterTextChanged(Editable value) {}
        });
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setCustomTitle(heading)
            .setAdapter(adapter, null)
            .setNegativeButton("关闭", null).setPositiveButton("添加规则", (dialog, which) -> editPersonalRule(screen, -1));
        AlertDialog shown = builder.show();
        holder[0] = shown;
        trackManagement(shown); ui.styleList(shown);
        BottomSheetHelper.asBottomSheet(shown);
        enableSearchKeyboard(shown);
        shown.getListView().setOnItemClickListener((parent, view, position, id) -> {
            AppUi.Summary row = adapter.getItem(position); if (row == null) return;
            int index = row.sourceIndex(); shown.dismiss();
            List<String> actions = new ArrayList<>(); actions.add("编辑");
            if (index > 0) actions.add("上移"); if (index + 1 < rules.size()) actions.add("下移"); actions.add("删除");
            AlertDialog actionSheet = new AlertDialog.Builder(this).setTitle(rules.get(index).value())
                .setItems(actions.toArray(new String[0]), (selection, which) -> {
                    String choice = actions.get(which);
                    if (choice.equals("编辑")) { editPersonalRule(screen, index); return; }
                    List<PersonalRules.Rule> changed = new ArrayList<>(rules);
                    if (choice.equals("删除")) {
                        AlertDialog confirm = new AlertDialog.Builder(this).setTitle("删除这条规则？")
                            .setMessage(rules.get(index).type() + " · " + rules.get(index).value())
                            .setNegativeButton("取消", (c, buttonIndex) -> showPersonalRules(screen))
                            .setPositiveButton("删除", (c, item) -> { changed.remove(index); savePersonalRules(screen, changed); }).show();
                        BottomSheetHelper.styleAlert(confirm);
                        trackManagement(confirm);
                    } else {
                        int next = choice.equals("上移") ? index - 1 : index + 1;
                        if (next >= 0 && next < changed.size()) {
                            java.util.Collections.swap(changed, index, next);
                            savePersonalRules(screen, changed);
                        } else showPersonalRules(screen);
                    }
                }).setNegativeButton("返回", (selection, which) -> showPersonalRules(screen)).show();
            BottomSheetHelper.asBottomSheet(actionSheet);
            trackManagement(actionSheet);
        });
    }

    private void editPersonalRule(RulesScreen screen, int index) {
        AppUi ui = new AppUi(this);
        PersonalRules.Rule original = index < 0 ? null : screen.state().rules().get(index);
        LinearLayout form = column();
        form.setPadding(dp(20), dp(4), dp(20), dp(4));
        android.widget.Spinner type = new android.widget.Spinner(this);
        ui.styleSpinner(type);
        type.setAdapter(ui.spinner(
            new String[] {"精确域名", "域名及子域名", "IPv4 地址／网段", "IPv6 地址／网段"}));
        type.setSelection(original == null ? 1 : java.util.Arrays.asList(PersonalRules.TYPES).indexOf(original.type()));
        add(form, type, 0);
        EditText value = subscriptionInput("example.com 或 192.0.2.0/24", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        value.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(1024)});
        if (original != null) value.setText(original.value());
        add(form, value, 10);
        type.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                value.setHint(position < 2 ? "example.com" : position == 2 ? "192.0.2.0/24 或单个 IPv4" : "2001:db8::/32 或单个 IPv6");
            }
        });
        add(form, label("出口", 12, MUTED, true), 12);
        android.widget.Spinner target = new android.widget.Spinner(this);
        ui.styleSpinner(target);
        List<String> targets = new ArrayList<>(screen.targets());
        if (original != null && !targets.contains(original.target())) targets.add(0, "");
        target.setAdapter(ui.spinner(targets.stream().map(name -> name.isEmpty() ? "请选择策略" : Controller.outletLabel(name))
            .toArray(String[]::new)));
        target.setSelection(original == null ? 0 : Math.max(0, targets.indexOf(original.target())));
        add(form, target, 6);
        add(form, label("域名不填写协议、路径或通配符。IP 规则不额外触发域名解析，单个 IP 可省略前缀长度。", 12, MUTED, false), 10);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, original == null ? "添加分流规则" : "编辑分流规则", "仅在规则模式下按顺序匹配"))
            .setView(scroll).setNegativeButton("取消", (view, which) -> showPersonalRules(screen)).setPositiveButton("保存", null).show();
        BottomSheetHelper.asBottomSheet(dialog);
        trackManagement(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                String selected = targets.get(target.getSelectedItemPosition());
                if (selected.isEmpty()) throw new IOException("请选择新的分流策略。");
                PersonalRules.Rule rule = PersonalRules.create(PersonalRules.TYPES[type.getSelectedItemPosition()],
                    value.getText().toString(), selected);
                List<PersonalRules.Rule> changed = new ArrayList<>(screen.state().rules());
                if (index < 0) changed.add(rule); else changed.set(index, rule);
                if (changed.size() > 2000) throw new IOException("自定义规则最多 2000 条。");
                Set<String> unique = new LinkedHashSet<>();
                for (PersonalRules.Rule item : changed) if (!unique.add(item.type() + "," + item.value())) throw new IOException("有重复的自定义规则。");
                dialog.dismiss();
                savePersonalRules(screen, changed);
            } catch (IOException error) { value.setError(error.getMessage()); }
        });
    }

    private void savePersonalRules(RulesScreen screen, List<PersonalRules.Rule> rules) {
        mutate("", true, () -> {
            RoutingMutations.recoverPending(this);
            if (screen.generation() != RoutingStore.generation(this)) throw new IOException("配置已变化，请重新打开自定义分流。");
            RoutingStore store = new RoutingStore(this);
            RoutingStore.State latest = store.load();
            var method = store.apply(latest.withRules(rules));
            return new PersonalRulesSaved(method, new RulesScreen(latest.withRules(rules), RoutingStore.generation(this), screen.targets()));
        });
    }

    private String routingFeedback(RoutingStore.ApplyMethod method) {
        return switch (method) {
            case UNCHANGED -> "已保存，当前配置已包含这些设置。";
            case SAVED -> "已保存，下次启动 TUN 时应用。";
            case RELOADED -> "已热更新。规则模式下，新连接使用新规则，现有连接保留原出口。";
            case RESTARTED -> "已保存并重建 TUN。普通分流在规则模式下生效。";
        };
    }

    private RoutingStore.SavedProfile readRulesProfile(ProfileRulesTarget target) throws Exception {
        RoutingStore.SavedProfile profile = new RoutingStore(this).savedProfile(target.id(), target.subscription());
        if (profile == null) throw new IOException(target.subscription() ? "此订阅还没有保存的 YAML，请先下载并使用一次。"
            : "这份本地配置已不存在，请重新打开配置列表。");
        return profile;
    }

    private void showRuleProfiles(ProfileRulesTarget target) {
        if (target.subscription()) showSubscriptions(); else showLocalProfiles();
    }

    private void openYamlRules(ProfileRulesTarget target) {
        execute("", () -> RoutingMutations.run(this, () -> {
            RoutingStore.SavedProfile profile = readRulesProfile(target);
            return new YamlRulesScreen(target, profile, Profile.yamlRules(profile.state().source()));
        }));
    }

    private final class YamlRulesEditor {
        private final YamlRulesScreen screen;
        private final List<String> rules;
        private String query = "";
        private int firstVisible;

        YamlRulesEditor(YamlRulesScreen screen) {
            this.screen = screen;
            rules = new ArrayList<>(screen.rules());
        }

        void show() {
            LinearLayout heading = column();
            heading.setPadding(dp(20), 0, dp(20), dp(10));
            heading.addView(BottomSheetHelper.grabber(MainActivity.this), new LinearLayout.LayoutParams(-1, -2));
            add(heading, ui.title("YAML 规则 · " + screen.target().name(), 19), 4);
            String notice = screen.profile().active() ? "规则按列表顺序匹配。运行中的 TUN 可能短暂重连。"
                : "规则按列表顺序匹配，切换到此配置时生效。";
            if (screen.target().subscription()) notice += "\n更新订阅后将使用服务商的新规则。";
            add(heading, label(notice, 12, MUTED, false), 6);
            AppUi.SearchBar searchBar = ui.searchBar("搜索规则类型、目标或出口");
            EditText search = searchBar.input();
            search.setText(query);
            add(heading, searchBar.container(), 10);
            TextView count = label("", 12, MUTED, false);
            add(heading, count, 6);

            AppUi.Summaries adapter = ui.new Summaries();
            Runnable filter = () -> {
                String needle = query.trim().toLowerCase(Locale.ROOT);
                List<AppUi.Summary> rows = new ArrayList<>();
                for (int i = 0; i < rules.size(); i++) {
                    String rule = rules.get(i);
                    if (!rule.toLowerCase(Locale.ROOT).contains(needle)) continue;
                    int comma = rule.indexOf(',');
                    String type = comma < 0 ? "规则" : rule.substring(0, comma);
                    rows.add(new AppUi.Summary(type, rule, "#" + (i + 1), i));
                }
                adapter.empty(rules.isEmpty() ? "此配置的 YAML 没有规则" : "没有匹配的规则");
                adapter.set(rows);
                count.setText(needle.isEmpty() ? "共 " + rules.size() + " 条" : "匹配 " + rows.size() + " / " + rules.size() + " 条");
            };
            filter.run();
            search.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    query = s.toString();
                    filter.run();
                }
                public void afterTextChanged(Editable value) {}
            });

            AlertDialog dialog = new AlertDialog.Builder(MainActivity.this).setCustomTitle(heading).setAdapter(adapter, null)
                .setNegativeButton("返回", (view, which) -> close())
                .setNeutralButton("添加规则", (view, which) -> edit(-1))
                .setPositiveButton("保存", null).show();
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnCancelListener(view -> close());
            ui.styleList(dialog);
            BottomSheetHelper.asBottomSheet(dialog);
            enableSearchKeyboard(dialog);
            trackManagement(dialog);
            dialog.getListView().setSelection(Math.min(firstVisible, adapter.getCount() - 1));
            dialog.getListView().setOnItemClickListener((parent, view, position, id) -> {
                AppUi.Summary row = adapter.getItem(position);
                if (row == null) return;
                firstVisible = dialog.getListView().getFirstVisiblePosition();
                actions(row.sourceIndex());
            });
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!rules.equals(screen.rules()));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> save(dialog, search, count));
        }

        private void actions(int index) {
            List<String> actions = new ArrayList<>();
            actions.add("编辑");
            if (index > 0) actions.add("上移");
            if (index + 1 < rules.size()) actions.add("下移");
            actions.add("删除");
            AlertDialog actionSheet = new AlertDialog.Builder(MainActivity.this).setTitle("第 " + (index + 1) + " 条规则")
                .setItems(actions.toArray(new String[0]), (view, which) -> {
                    switch (actions.get(which)) {
                        case "编辑" -> { edit(index); return; }
                        case "上移" -> Collections.swap(rules, index, index - 1);
                        case "下移" -> Collections.swap(rules, index, index + 1);
                        case "删除" -> rules.remove(index);
                    }
                    show();
                }).setNegativeButton("返回", (view, which) -> show()).setOnCancelListener(view -> show()).show();
            BottomSheetHelper.asBottomSheet(actionSheet);
            trackManagement(actionSheet);
        }

        private void edit(int index) {
            LinearLayout form = column();
            form.setPadding(dp(20), dp(8), dp(20), dp(12));
            EditText input = subscriptionInput("DOMAIN-SUFFIX,example.com,DIRECT", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            input.setSingleLine(false);
            input.setMaxLines(5);
            if (index >= 0) input.setText(rules.get(index));
            add(form, input, 0);
            add(form, label("填写一条 Mihomo 规则，例如 DOMAIN-SUFFIX,example.com,DIRECT", 12, MUTED, false), 8);
            AlertDialog dialog = new AlertDialog.Builder(MainActivity.this)
                .setCustomTitle(BottomSheetHelper.sheetHeader(MainActivity.this, index < 0 ? "添加 YAML 规则" : "编辑 YAML 规则", null))
                .setView(form).setNegativeButton("取消", (view, which) -> show()).setOnCancelListener(view -> show())
                .setPositiveButton("确定", null).show();
            BottomSheetHelper.asBottomSheet(dialog);
            trackManagement(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String rule = input.getText().toString().trim();
                if (rule.indexOf(',') <= 0 || rule.indexOf('\n') >= 0 || rule.indexOf('\r') >= 0) {
                    input.setError("请输入一行以逗号分隔的 Mihomo 规则。");
                    return;
                }
                if (index >= 0) rules.set(index, rule);
                else {
                    int position = rules.size();
                    if (position > 0 && rules.get(position - 1).trim().regionMatches(true, 0, "MATCH,", 0, 6)) position--;
                    rules.add(position, rule);
                    query = "";
                    firstVisible = position;
                }
                show();
            });
        }

        private void close() {
            if (rules.equals(screen.rules())) {
                showRuleProfiles(screen.target());
                return;
            }
            AlertDialog confirm = new AlertDialog.Builder(MainActivity.this).setTitle("放弃未保存的 YAML 规则修改？")
                .setNegativeButton("继续编辑", (view, which) -> show()).setOnCancelListener(view -> show())
                .setPositiveButton("放弃", (view, which) -> showRuleProfiles(screen.target())).show();
            BottomSheetHelper.styleAlert(confirm);
            trackManagement(confirm);
        }

        private void save(AlertDialog dialog, EditText search, TextView count) {
            if (busy) return;
            dialog.setCancelable(false);
            dialog.getListView().setEnabled(false);
            search.setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
            count.setText("正在保存 YAML 规则…");
            boolean active = screen.profile().active();
            List<String> changed = List.copyOf(rules);
            execute("", active, () -> {
                RoutingStore.ApplyMethod method = new RoutingStore(MainActivity.this).saveYamlRules(screen.profile(), changed);
                return new YamlRulesSaved(active ? "YAML 规则" + routingFeedback(method) : "YAML 规则已保存，切换到此配置时生效。");
            }, error -> {
                if (error == null || error instanceof RoutingStore.SelectionRestoreFailure) {
                    dialog.dismiss();
                    if (error != null) showMessage(error.getMessage());
                    return;
                }
                dialog.setCancelable(true);
                dialog.getListView().setEnabled(true);
                search.setEnabled(true);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                count.setText(error.getMessage() == null ? "无法保存 YAML 规则，请重试。" : error.getMessage());
            });
        }
    }

    private void showAppRoutingSaved(AppRoutingSaved saved) {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("应用分流已保存")
            .setMessage(saved.active() ? routingFeedback(saved.method()) : "切换到此配置时生效。").setNegativeButton("关闭", null);
        if (!saved.apps().isEmpty() && saved.method() != RoutingStore.ApplyMethod.SAVED) {
            dialog.setPositiveButton("查看当前连接", (view, which) ->
                pickRoutingApp("选择要查看的应用", saved.apps(), this::showAppConnections));
        }
        if (saved.method() == RoutingStore.ApplyMethod.RELOADED) {
            List<AppRouting.Entry> installed = saved.apps().stream().filter(AppRouting.Entry::installed)
                .collect(java.util.stream.Collectors.toList());
            if (!installed.isEmpty()) dialog.setNeutralButton("断开旧连接", (view, which) ->
                execute("", () -> new DisconnectApps(LiveConnections.inspectDisconnect(installed, this,
                    appPreferences().getBoolean(ROOT_INVENTORY, false), saved.cutoff()), saved.cutoff())));
        }
        AlertDialog shown = dialog.show();
        BottomSheetHelper.styleAlert(shown);
    }

    private void pickRoutingApp(String title, List<AppRouting.Entry> apps, java.util.function.Consumer<AppRouting.Entry> action) {
        if (apps.size() == 1) {
            action.accept(apps.get(0));
            return;
        }
        AlertDialog shown = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, title, null))
            .setItems(apps.stream().map(AppRouting.Entry::label).toArray(String[]::new),
                (picker, index) -> action.accept(apps.get(index)))
            .setNegativeButton("取消", null).show();
        BottomSheetHelper.asBottomSheet(shown);
    }

    private void showDisconnectApps(DisconnectApps screen) {
        LinearLayout heading = column();
        heading.setPadding(dp(20), 0, dp(20), dp(8));
        heading.addView(BottomSheetHelper.grabber(this), new LinearLayout.LayoutParams(-1, -2));
        add(heading, ui.title("断开旧连接", 20), 4);
        TextView notice = label("勾选要处理的应用。规则模式下，只断开保存前建立且能确认归属的连接。应用可能会自动重连。",
            12, MUTED, false);
        add(heading, notice, 8);
        String[] rows = screen.apps().stream().map(row -> {
            String process = switch (row.process()) {
                case RUNNING -> "检测到进程";
                case NO_PROCESS -> "未检测到进程";
                case UNKNOWN -> "进程状态未知";
            };
            String connections = row.oldConnections() < 0 ? "旧连接未知" : row.oldConnections() + " 条旧连接";
            return row.app().label() + "\n" + process + " · " + connections;
        }).toArray(String[]::new);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(heading)
            .setMultiChoiceItems(rows, null, null).setNeutralButton("全选", null)
            .setNegativeButton("取消", null).setPositiveButton("断开所选", null).show();
        ui.styleList(dialog);
        BottomSheetHelper.asBottomSheet(dialog);
        trackManagement(dialog);
        ListView list = dialog.getListView();
        Button selectAll = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        Button action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        Runnable updateSelection = () -> {
            int count = list.getCheckedItemCount();
            selectAll.setEnabled(rows.length > 0);
            selectAll.setText(rows.length > 0 && count == rows.length ? "取消全选" : "全选");
            action.setEnabled(count > 0);
            action.setText(count == 0 ? "断开所选" : "断开所选（" + count + "）");
        };
        list.setOnItemClickListener((parent, view, position, id) -> updateSelection.run());
        selectAll.setOnClickListener(view -> {
            boolean checked = list.getCheckedItemCount() < rows.length;
            for (int i = 0; i < rows.length; i++) list.setItemChecked(i, checked);
            updateSelection.run();
        });
        updateSelection.run();
        action.setOnClickListener(view -> {
            if (list.getCheckedItemCount() == 0 || busy) return;
            List<String> targets = new ArrayList<>();
            for (int i = 0; i < rows.length; i++) {
                if (list.isItemChecked(i)) targets.add(screen.apps().get(i).app().packageName());
            }
            notice.setText("正在断开所选应用的旧连接…");
            notice.setTextColor(MUTED);
            dialog.setCancelable(false);
            list.setEnabled(false);
            selectAll.setEnabled(false);
            action.setEnabled(false);
            cancel.setEnabled(false);
            mutate("", false, () -> {
                int count = LiveConnections.disconnectBefore(targets, this, appPreferences().getBoolean(ROOT_INVENTORY, false), screen.cutoff());
                ProxyNotificationService.connectionChanged(this);
                return new AppConnectionsClosed(count);
            }, error -> {
                if (error == null) {
                    dialog.dismiss();
                    return;
                }
                notice.setText(error.getMessage() == null ? "暂时无法断开旧连接，请重试。" : error.getMessage());
                notice.setTextColor(AMBER);
                dialog.setCancelable(true);
                list.setEnabled(true);
                updateSelection.run();
                cancel.setEnabled(true);
            });
        });
    }

    private void showAppConnections(AppRouting.Entry app) {
        TextView result = label("", 13, TEXT, false);
        result.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(result);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setCustomTitle(BottomSheetHelper.sheetHeader(this, app.label(), "当前连接"))
            .setView(scroll).setNegativeButton("关闭", null).setPositiveButton("刷新", null)
            .setNeutralButton("临时识别应用", null).create();
        dialog.show();
        BottomSheetHelper.asBottomSheet(dialog);
        Button refresh = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button identify = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        Runnable read = () -> {
            refresh.setEnabled(false);
            identify.setVisibility(View.GONE);
            result.setText("正在读取当前连接…");
            networkWorker.execute(() -> {
                LiveConnections.View snapshot;
                try { snapshot = LiveConnections.read(app.packageName(), getPackageManager()); }
                catch (Exception error) {
                    snapshot = new LiveConnections.View("暂时无法读取连接，请确认 TUN 正在运行后重试。", false);
                }
                LiveConnections.View data = snapshot;
                main.post(() -> {
                    if (isDestroyed() || !dialog.isShowing()) return;
                    result.setText(data.details());
                    scroll.scrollTo(0, 0);
                    identify.setVisibility(data.offerIdentification() ? View.VISIBLE : View.GONE);
                    refresh.setEnabled(true);
                });
            });
        };
        identify.setOnClickListener(view -> {
            AlertDialog confirmIdentify = trackDialog(new AlertDialog.Builder(this).setTitle("临时识别应用")
                .setMessage("在本次 TUN 运行期间，Mihomo 会尝试识别新连接来自哪个应用。开启后请让该应用重新产生流量，再刷新查看。")
                .setNegativeButton("取消", null).setPositiveButton("开启", (confirm, which) -> {
                    identify.setEnabled(false);
                    refresh.setEnabled(false);
                    Context appContext = getApplicationContext();
                    worker.execute(() -> {
                        boolean enabled;
                        try {
                            RoutingMutations.run(appContext, () -> {
                                Controller.identifyProcessesForSession();
                                return null;
                            });
                            enabled = true;
                        } catch (Exception error) { enabled = false; }
                        boolean success = enabled;
                        main.post(() -> {
                            if (isDestroyed() || !dialog.isShowing()) return;
                            identify.setEnabled(true);
                            if (success) {
                                identify.setVisibility(View.GONE);
                                result.setText("已开启临时识别。请让应用重新产生流量，再点刷新。");
                            } else {
                                result.setText("暂时无法开启识别，请确认 TUN 状态后重试。");
                            }
                            refresh.setEnabled(true);
                        });
                    });
                }).show());
            BottomSheetHelper.styleAlert(confirmIdentify);
        });
        refresh.setOnClickListener(view -> read.run());
        read.run();
    }

    private void openTunSettings() {
        execute("", () -> {
            RoutingStore store = new RoutingStore(this);
            Module.Status current = Module.status();
            if (!current.enabled || !current.profile) throw new IOException("请先启用模块并导入配置。");
            if (current.active() && !current.running()) throw new IOException("请等待 TUN 就绪，或停止后再打开设置。");
            TunSettings active = null;
            if (current.running()) {
                try { active = Controller.tunSettings(); }
                catch (Exception unavailable) { /* The dialog can show the saved values while the API recovers. */ }
            }
            return new TunSettingsScreen(store.tunSettings(), active, current.running());
        });
    }

    private void showTunSettings(TunSettingsScreen screen) {
        trackManagement(TunSettingsDialog.show(this, screen.configured(), screen.active(), screen.running(), (selected, nextStart, complete) -> {
            if (busy) { complete.accept(new IOException("另一项操作正在进行，请稍后重试。")); return; }
            mutate("", screen.running() && !nextStart, () -> {
                RoutingStore.ApplyMethod method = new RoutingStore(this).setTunSettings(screen.configured(), selected, screen.running(), nextStart);
                return new TunSettingsSaved(method, Module.status());
            }, error -> {
                complete.accept(error);
                if (error instanceof RoutingStore.SelectionRestoreFailure) showMessage(error.getMessage());
            });
        }));
    }

    private void openProviders() {
        if (status == null) {
            showMessage(busy || polling || statusRefreshRequested ? "正在读取 Root 模块状态，请稍后再打开。"
                : "无法读取 Root 模块状态，请在「关于」检测环境。");
            return;
        }
        if (busy) return;
        if (!hasProxyControl(status)) {
            showMessage(!status.installed() ? "请先安装内置模块。"
                : !status.enabled ? "请在 Root 管理器启用 MinClash 模块。"
                : status.running() ? "当前模块缺少控制接口，请更新内置模块。"
                : status.active() ? "TUN 正在切换或恢复，请稍后再打开。" : "启动 TUN 后可查看规则集与节点提供者。");
            return;
        }
        trackManagement(new ProviderDialog(this, worker).dialog());
    }

    private void runDiagnostics(Subscription.NetworkFailure subscriptionFailure) {
        if (subscriptionFailure != null && !background.diagnostics.running()) background.diagnostics.clearResult();
        if (selectedPage != 3) selectPage(3);
        if (background.diagnostics.outcome() != null) { showReadyDiagnostic(); return; }
        if (busy || background.diagnostics.running()) return;
        String version = appVersion();
        long versionCode = appVersionCode();
        if (!background.diagnostics.startInterruptible(BackgroundWork.DIAGNOSTICS, () -> {
            ExecutorService probes = Executors.newFixedThreadPool(NetworkCheck.values().length + 2);
            try { return DiagnosticReport.collect(version, versionCode, Build.VERSION.SDK_INT, subscriptionFailure, probes); }
            finally { probes.shutdownNow(); }
        })) return;
        showMessage("正在检查模块、网络与节点 DNS…");
        renderAbout();
    }

    private void showReadyDiagnostic() {
        if (!resumed || busy || selectedPage != 3 || backgroundDialog != null
            || managementDialog != null && managementDialog.isShowing()) return;
        var outcome = background.diagnostics.outcome();
        if (outcome == null || showBackgroundError(background.diagnostics)) return;
        showDiagnosticReport(outcome.value().text());
    }

    private interface Operation { Object run() throws Exception; }

    private void mutate(String success, Operation operation) {
        mutate(success, false, operation);
    }

    private void mutate(String success, boolean checkConnection, Operation operation) {
        mutate(success, checkConnection, operation, null);
    }

    private void mutate(String success, boolean checkConnection, Operation operation,
                        java.util.function.Consumer<Exception> completion) {
        execute(success, checkConnection, () -> RoutingMutations.run(this, operation::run), completion);
    }

    private void execute(String success, Operation operation) {
        execute(success, false, operation);
    }

    private void execute(String success, boolean checkConnection, Operation operation) {
        execute(success, checkConnection, operation, null);
    }

    private void execute(String success, boolean checkConnection, Operation operation,
                         java.util.function.Consumer<Exception> completion) {
        if (busy) return;
        busy = true;
        main.removeCallbacks(poll);
        if (checkConnection) resetNetworkChecks();
        render();
        boolean overview = selectedPage == 0;
        worker.execute(() -> {
            try {
                Object result = operation.run();
                Module.Status updatedStatus = result instanceof Module.Status updated ? updated
                    : result instanceof AppRouting.Screen screen ? screen.status()
                    : result instanceof ProxyDnsSaved saved ? saved.status()
                    : result instanceof TunSettingsSaved saved ? saved.status() : null;
                Controller.Overview summary = overview ? readProxySummary(updatedStatus) : null;
                main.post(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    if (completion != null) completion.accept(null);
                    if (!success.isEmpty()) showMessage(success);
                    if (result instanceof Module.Status || result instanceof ProxyDnsSaved || result instanceof TunSettingsSaved) {
                        checkNetworkAfterStatus(updatedStatus, summary, checkConnection);
                        status = updatedStatus;
                        if (overview || !hasProxyControl(updatedStatus)) proxySummary = summary;
                        appPreferences().edit().putBoolean("connected", true).apply();
                        if (result instanceof ProxyDnsSaved saved) showMessage(switch (saved.method()) {
                            case UNCHANGED -> "DNS 设置已保存。";
                            case SAVED -> "DNS 设置已保存，下次启动 TUN 时应用。";
                            case RELOADED -> "DNS 设置已保存并重载配置。";
                            case RESTARTED -> "DNS 设置已保存，TUN 已重新连接。";
                        });
                        if (result instanceof TunSettingsSaved saved) showMessage(saved.method() == RoutingStore.ApplyMethod.RESTARTED
                            ? "TUN 已按新设置重新连接。" : "TUN 设置已保存，下次启动生效。");
                    } else if (visible) {
                        if (result instanceof String logs) showLogs(logs);
                        if (result instanceof Controller.Groups groups) showGroups(groups.values());
                        if (result instanceof PrivateNodePicker picker) showNodes(picker.group(), picker.groups(), picker.browseGroups(), picker.provider());
                        if (result instanceof WebRtcRules rules) showWebRtcRules(rules);
                        if (result instanceof RulesScreen screen) showPersonalRules(screen);
                        if (result instanceof YamlRulesScreen screen) new YamlRulesEditor(screen).show();
                        if (result instanceof PrivateNodesScreen screen) showPrivateNodes(screen);
                        if (result instanceof YamlRulesSaved saved) showMessage(saved.message());
                        if (result instanceof ProfileAppRouting scoped) showAppRouting(scoped.screen(), scoped);
                        if (result instanceof ProxyDnsScreen screen) showProxyDns(screen);
                        if (result instanceof DnsSettingsScreen screen) showDnsSettings(screen);
                        if (result instanceof TunSettingsScreen screen) showTunSettings(screen);
                        if (result instanceof AppRoutingSaved saved) showAppRoutingSaved(saved);
                        if (result instanceof DisconnectApps apps) showDisconnectApps(apps);
                        if (result instanceof AppConnectionsClosed closed)
                            showMessage(closed.count() == 0 ? "没有可确认的旧连接。" : "已处理 " + closed.count() + " 条旧连接。");
                        if (result instanceof PersonalRulesSaved saved) {
                            showMessage("自定义分流" + routingFeedback(saved.method()));
                            showPersonalRules(saved.screen());
                        }
                        if (result instanceof AppRouting.Screen screen) {
                            checkNetworkAfterStatus(screen.status(), summary, checkConnection);
                            status = screen.status();
                            if (overview || !hasProxyControl(status)) proxySummary = summary;
                            showAppRouting(screen);
                        }
                    }
                    render();
                    schedulePoll();
                    deliverBackgroundResults();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    if (completion != null) completion.accept(error);
                    else showMessage(error.getMessage() == null ? "操作失败，请重新检测环境。" : error.getMessage());
                    if (checkConnection) scheduleLatency(0);
                    render();
                    schedulePoll();
                    if (visible && error instanceof Subscription.NetworkFailure failure) showSubscriptionNetworkFailure(failure);
                    if (completion == null && visible && error instanceof Module.ProfileFailure failure) {
                        BottomSheetHelper.styleAlert(trackDialog(new AlertDialog.Builder(this).setTitle("配置校验失败").setMessage(failure.getMessage())
                            .setNegativeButton("关闭", null).setPositiveButton("内核日志", (dialog, which) ->
                                execute("", () -> Module.run(Module.Command.LOGS, null))).show()));
                    }
                    deliverBackgroundResults();
                });
            }
        });
    }

    private void checkNetworkAfterStatus(Module.Status updated, Controller.Overview summary, boolean requested) {
        boolean running = hasProxyControl(updated);
        if (!requested && running == hasProxyControl(status)
            && (!running || summary == null || summary.equals(proxySummary))) return;
        ProxyNotificationService.connectionChanged(this);
        if (selectedPage == 0) {
            resetNetworkChecks();
            scheduleLatency(0);
        }
    }

    private boolean isActive() { return status != null && status.active(); }

    private boolean canApplyProfile() {
        return !busy && canApplyProfile(status);
    }

    private boolean canPreviewProfile() {
        return canApplyProfile() && !background.preview.running() && background.preview.outcome() == null;
    }

    private static boolean canApplyProfile(Module.Status current) {
        return current != null && current.installed() && current.enabled
            && (current.state.equals("stopped") || current.state.equals("running"));
    }

    private void render() {
        boolean experimental = ExperimentalFeatures.enabled(this);
        experimentalRouting.setVisibility(experimental ? View.VISIBLE : View.GONE);
        settingsNavigation.visible("protection", experimental);
        settingsNavigation.summary("experimental", experimental ? "已开启 · 原入口可用" : "默认关闭 · 开启后尝鲜");
        updatingSwitch = true;
        experimentalSwitch.setChecked(experimental);
        experimentalSwitch.setEnabled(!busy);
        boolean privateEnabled = privateNodesSettings != null && privateNodesSettings.enabled();
        privateNodesSwitch.setChecked(privateEnabled);
        privateNodesSwitch.setEnabled(!busy && privateNodesSettings != null
            && (!privateNodesSettings.hasNodes() || canApplyProfile(status)));
        editPrivateNodesButton.setEnabled(!busy && privateNodesSettings != null);
        SubscriptionCatalog.Entry privateEntry = subscriptions == null ? null : subscriptions.active();
        privateNodesSummary.setText(privateNodesSettings == null || privateEntry == null ? "请先下载并使用一份订阅"
            : "当前订阅 · " + privateEntry.name() + (privateNodesSettings.hasNodes() ? "\n已保存私人节点" : "\n尚未添加私人节点"));
        settingsNavigation.summary("private-nodes", privateNodesSettings == null ? "为指定应用选用自己的节点"
            : privateEnabled ? "当前订阅已开启" : "当前订阅已关闭");
        updatingSwitch = false;
        boolean installed = status != null && status.installed();
        boolean pending = status != null && status.hasPendingModule();
        boolean enabled = installed && status.enabled;
        boolean pendingUpdate = pending && bundledModule.valid() && status.pendingUpdateAvailable(bundledModule.revision());
        boolean moduleUpdate = pending ? pendingUpdate
            : installed && bundledModule.valid() && status.updateAvailable(bundledModule.revision());
        renderConnection(installed, pending, enabled);
        boolean running = installed && status.running();
        TrafficMonitor.INSTANCE.updateStatus(status);
        String setup = pendingUpdate ? "可在重启前更新待生效模块至 " + bundledModule.version()
            : pending ? "模块 " + status.pendingVersion + " 已暂存，重启手机后生效"
            : moduleUpdate ? "模块有功能更新 · " + bundledModule.version() + " · 查看模块" : "";
        setupHint.setText(setup);
        setupHint.setVisibility(setup.isEmpty() ? View.GONE : View.VISIBLE);
        SubscriptionCatalog.Entry active = subscriptions == null ? null : subscriptions.active();
        SubscriptionUsage activeUsage = active == null ? null : SubscriptionUsage.load(appPreferences(), active.address());
        boolean noSubscriptions = subscriptions != null && subscriptions.entries().isEmpty();
        boolean needsSubscription = noSubscriptions && (status == null || !status.profile);
        updateSubscriptionIndicator(active, activeUsage);
        subscriptionGuide.setVisibility(needsSubscription ? View.VISIBLE : View.GONE);
        addSubscriptionButton.setEnabled(!busy && noSubscriptions);
        currentConfigCard.setVisibility(active == null && !needsSubscription ? View.VISIBLE : View.GONE);
        configGuide.setVisibility(installed && status.profile ? View.GONE : View.VISIBLE);
        String activeLocal = localProfiles.stream().filter(RoutingStore.LocalProfile::active).map(RoutingStore.LocalProfile::name)
            .findFirst().orElse("");
        if (active != null && installed && status.profile) {
            subscriptionBadge.setText("订阅已启用");
            subscriptionBadge.setTextColor(MINT);
            subscriptionBadge.setBackground(ui.surface(ACCENT_SOFT, 100));
        } else if (installed && status.profile) {
            subscriptionBadge.setText("本地配置");
            subscriptionBadge.setTextColor(INFO);
            subscriptionBadge.setBackground(ui.surface(INFO_SOFT, 100));
        } else {
            subscriptionBadge.setText("待配置");
            subscriptionBadge.setTextColor(MUTED);
            subscriptionBadge.setBackground(ui.surface(SURFACE_ALT, 100));
        }
        String current = active != null ? "当前订阅 · " + active.name()
            : installed && status.profile ? (activeLocal.isEmpty() ? "本地配置已就绪" : "当前本地配置 · " + activeLocal)
            : noSubscriptions ? "还没有订阅，点击下方“添加订阅”开始使用。" : "尚未启用订阅";
        profileSummary.setText(installed && status.profile ? current : "尚未导入配置");
        SubscriptionUpdateStatus.Result update = active == null ? null : SubscriptionUpdateStatus.load(appPreferences(), active.address());
        if (subscriptions != null) subscriptionSummary.setText(current + (active == null ? "" : "\n"
            + activeUsage.summary() + "\n" + update.summary(this)));
        importButton.setEnabled(canPreviewProfile());
        localProfilesButton.setVisibility(localProfiles.isEmpty() ? View.GONE : View.VISIBLE);
        localProfilesButton.setEnabled(canPreviewProfile());
        subscriptionButton.setEnabled(!busy && subscriptions != null && !savingSubscription());
        subscriptionButton.setText(noSubscriptions ? "添加订阅" : "管理订阅");
        boolean subscribed = active != null && installed && status.profile;
        settingsNavigation.visible("proxy-dns", installed && status.profile);
        settingsNavigation.visible("dns-settings", installed && status.profile);
        settingsNavigation.enabled("proxy-dns", canPreviewProfile());
        settingsNavigation.enabled("dns-settings", canPreviewProfile());
        updateButton.setVisibility(subscribed ? View.VISIBLE : View.GONE);
        updateButton.setText(update != null && update.failed() ? "重试当前订阅" : "更新当前订阅");
        updateButton.setEnabled(subscribed && canPreviewProfile());
        cancelSubscriptionButton.setVisibility(background.preview.cancellable() || background.usage.cancellable() ? View.VISIBLE : View.GONE);
        cancelSubscriptionButton.setText(background.preview.cancellable() && background.usage.cancellable() ? "取消订阅请求…"
            : background.preview.cancellable() ? "取消订阅配置下载" : "取消用量读取");
        cancelSubscriptionButton.setEnabled(!busy);
        boolean hasControl = hasProxyControl(status);
        boolean canControl = !busy && hasControl;
        modeRow.render(hasControl && proxySummary != null ? proxySummary.mode() : null, canControl);
        groupsRow.setEnabled(canControl);
        String unavailable = hasControl ? "暂不可用" : "—";
        groupsRow.summary(!hasControl || proxySummary == null ? unavailable : proxySummary.node());
        routingButton.setEnabled(!busy && enabled && status.profile);
        routingRow.setEnabled(routingButton.isEnabled());
        connectionsRow.setEnabled(canControl);
        boolean needsProxyControl = installed && !status.control;
        proxyHint.setVisibility(needsProxyControl ? View.VISIBLE : View.GONE);
        if (needsProxyControl) proxyHint.setText("请升级 MinClash Root 模块以使用代理控制。");
        updateNetworkCheckAction();
        renderAbout();
        autoUpdateSummary.setText(SubscriptionUpdateJob.summary(this, appPreferences()));
        boolean newerInstalled = installed && status.functionalRevision() > bundledModule.revision();
        boolean standalone = installed && status.appManaged;
        moduleSummary.setText((standalone ? "SKRoot 独立模式 · 内置模块 " : "内置模块 ") + (bundledModule.valid() ? bundledModule.label() : "信息不可用")
            + (status == null ? "\n请授权 Root 并检测当前模块状态。"
            : pending ? "\n待生效模块 " + status.pendingVersion
                + (pendingUpdate ? "。可先更新至 " + bundledModule.version() + "，再重启手机。" : "，重启手机后生效。")
            : installed ? "\n当前模块 " + (status.version.isEmpty() ? "版本未知" : status.version)
                + (moduleUpdate ? "\n" + bundledModule.revisionChange(status.functionalRevision()) + "，可按需安装。"
                    : "\n现有模块可继续使用，无需重装。")
            : "\n无需另外下载，授权 Root 后即可安装。"));
        installButton.setText(status == null ? "检测模块状态" : pendingUpdate ? "更新待生效模块"
            : pending ? "等待重启" : newerInstalled ? "已安装更高修订版" : moduleUpdate ? "更新模块"
            : installed ? "重新安装模块" : "安装内置模块");
        installButton.setEnabled(!busy && !newerInstalled && (!pending || pendingUpdate) && bundledModule.valid());
        if (installButton.isActivated() != (!installed || moduleUpdate)) styleButton(installButton, !installed || moduleUpdate);
        standaloneButton.setVisibility(status != null && !pending && (!installed || standalone) ? View.VISIBLE : View.GONE);
        standaloneButton.setText(standalone ? "移除 SKRoot 独立安装" : "SKRoot 独立安装");
        standaloneButton.setEnabled(!busy && (standalone || bundledModule.valid()));
        moduleNotesButton.setEnabled(bundledModule.valid());
        exportButton.setEnabled(!busy && bundledModule.valid());
        renderBackupButtons();
        autoUpdateSwitch.setEnabled(!busy);
        updatingSwitch = true;
        bootSwitch.setText(standalone ? "开机解锁后自动启动" : "开机自动启动");
        bootSwitch.setChecked(installed && status.boot);
        bootSwitch.setEnabled(!busy && enabled);
        hotspotSwitch.setChecked(installed && status.hotspotEnabled);
        hotspotSwitch.setEnabled(!busy && enabled && status.hotspot);
        hotspotSummary.setText(installed ? status.hotspotSummary() : "安装新版内置模块并重启后可用。");
        boolean keepAliveAvailable = enabled && status.keepAlive.available();
        keepAliveSwitch.setChecked(installed && status.keepAlive.configured() != TcpKeepAlive.Mode.OFF);
        keepAliveSwitch.setEnabled(!busy && keepAliveAvailable);
        keepAliveLevelButton.setText("保活强度：" + selectedKeepAliveLevel().label);
        keepAliveLevelButton.setEnabled(!busy && keepAliveAvailable);
        keepAliveSummary.setText(installed ? status.keepAlive.summary(running) : "安装支持此功能的模块并重启后可用，默认关闭。");
        keepAliveApplyButton.setVisibility(installed && status.keepAlive.needsRestart(running) ? View.VISIBLE : View.GONE);
        keepAliveApplyButton.setEnabled(!busy && keepAliveAvailable && running);
        boolean webRtcAvailable = installed && status.webRtc.available();
        boolean webRtcRules = webRtcAvailable && status.webRtc.rules();
        boolean webRtcPending = webRtcAvailable && status.webRtc.needsRestart(running);
        webRtcSwitch.setChecked(webRtcAvailable && status.webRtc.configured());
        webRtcSwitch.setEnabled(!busy && enabled && webRtcAvailable && (webRtcRules || status.webRtc.configured()));
        webRtcRulesButton.setEnabled(!busy && enabled && webRtcRules);
        webRtcRulesButton.setText(webRtcRules ? "应用规则 · " + status.webRtc.ruleCount() + " 个" : "应用规则");
        webRtcApplyButton.setVisibility(webRtcPending ? View.VISIBLE : View.GONE);
        webRtcApplyButton.setEnabled(!busy && webRtcPending);
        updatingSwitch = false;
        String webRtcState = !webRtcAvailable ? "需要支持应用规则的模块"
            : !enabled ? "模块已禁用"
            : webRtcPending ? "有更改待应用"
            : !webRtcRules ? (status.webRtc.configured() ? "旧版全局限制已开启" : "需要更新模块")
            : !status.webRtc.configured() ? "已关闭"
            : status.webRtc.ruleCount() == 0 ? "已开启 · 尚未添加应用"
            : running ? "限制已生效" : "已开启 · 等待 TUN 就绪";
        webRtcSummary.setText(webRtcPending ? "规则有更改待应用。重连会短暂中断网络，TUN 下次启动也会应用。"
            : !webRtcRules && installed ? (webRtcAvailable && status.webRtc.configured() ? "旧版仍会全局限制，可在此关闭。" : "")
                + "更新内置模块并重启手机后可按应用限制。"
            : webRtcRules && status.webRtc.legacy() ? "旧版全局限制已停用，请添加应用后开启。"
            : webRtcState);
        settingsNavigation.summary("webrtc", webRtcState);
        boolean notification = notificationEnabled();
        if (selectedPage == 2) {
            cachedOverlayAllowed = notification && Settings.canDrawOverlays(this);
            cachedForegroundAllowed = notification && ForegroundApp.allowed(this);
            cachedNotificationCanShow = notification && ProxyNotificationService.canShow(this);
            cachedReminderCanShow = SubscriptionPreferences.enabled(appPreferences()) && SubscriptionReminders.canShow(this);
        }
        notificationButton.setText(notification ? "关闭通知栏控制" : "开启通知栏控制");
        overlayPermissionButton.setText(cachedOverlayAllowed ? "检查悬浮窗权限" : "允许悬浮窗");
        foregroundAppButton.setText(cachedForegroundAllowed ? "当前应用显示权限" : "授权显示当前应用");
        settingsNavigation.summary("notification", notification ? cachedNotificationCanShow
            ? "已开启 · 连接、网速与快捷切换" : "已开启 · 系统通知权限未允许" : "未开启 · 连接、网速与快捷切换");
        settingsNavigation.summary("subscription", (SubscriptionPreferences.DUAL.equals(SubscriptionPreferences.style(appPreferences())) ? "流量与有效期并列" : "额度优先")
            + " · " + (SubscriptionPreferences.enabled(appPreferences()) ? cachedReminderCanShow ? "到期提醒已开启" : "到期提醒待授权" : "到期提醒已关闭"));
        settingsNavigation.summary("connection", installed ? "开机自启" + (status.boot ? "开" : "关") + " · 热点共享" + (status.hotspotEnabled ? "开" : "关") : "开机自启与热点共享 · 模块未就绪");
        settingsNavigation.summary("keepalive", !keepAliveAvailable ? "当前模块暂不可用"
            : running && status.keepAlive.support() == TcpKeepAlive.Support.UNSUPPORTED ? "设备不支持 · 沿用默认行为"
            : status.keepAlive.needsRestart(running) ? "有更改待应用 · 下次启动生效"
            : status.keepAlive.configured() == TcpKeepAlive.Mode.OFF ? "已关闭 · 按需启用"
            : running ? "已开启 · " + status.keepAlive.configured().label : "已选择" + status.keepAlive.configured().label + " · 下次启动生效");
        settingsNavigation.summary("module", status == null ? "待检测 · 查看内置模块与安装说明" : pendingUpdate ? "待生效模块可更新"
            : pending ? "已提交安装 · 等待重启" : moduleUpdate ? "有功能更新 · 可按需安装"
            : installed ? "当前 " + status.version + " · 可继续使用" : "首次使用请安装内置模块");
        if (visible && !busy && status != null) ProxyNotificationService.sync(this, notification && enabled && isActive());
        NotificationRecovery.sync(this, status);
        messageText.setVisibility(messageText.length() == 0 ? View.GONE : View.VISIBLE);
        warmAppRouting();
    }

    private void renderAbout() {
        if (refreshButton == null || selectedPage != 3) return;
        boolean installed = status != null && status.installed();
        refreshButton.setText(busy ? "处理中…" : installed ? "刷新状态" : "检测环境");
        refreshButton.setEnabled(!busy);
        logsButton.setEnabled(!busy && installed);
        boolean diagnosing = background.diagnostics.running();
        diagnosticsButton.setText(diagnosing ? "取消诊断" : background.diagnostics.outcome() == null ? "生成诊断报告" : "查看诊断报告");
        diagnosticsButton.setEnabled(!busy || diagnosing);
        checkAppUpdateButton.setEnabled(!background.updateCheck.running() && background.updateCheck.outcome() == null
            && !background.updateDownload.running() && !UpdateInstallReceiver.installing);
        checkAppUpdateButton.setText(background.updateDownload.running() ? "正在下载更新…"
            : background.updateCheck.running() ? "正在检查更新…" : "检查更新");
        repairDnsButton.setEnabled(canApplyProfile() && status.profile);
    }

    private void renderBackupButtons() {
        if (backupExportButton == null) return;
        boolean backupIdle = !busy && !background.backup.running() && background.backup.outcome() == null
            && background.pendingExport == null;
        backupExportButton.setEnabled(backupIdle);
        backupImportButton.setEnabled(backupIdle);
    }

    private void renderConnection(boolean installed, boolean pending, boolean enabled) {
        Module.Phase phase = status == null ? null : status.phase();
        boolean running = phase == Module.Phase.RUNNING;
        boolean active = phase != null && phase.active;
        String title;
        String description;
        if (installed) {
            title = switch (phase) {
                case RUNNING -> "TUN 已连接";
                case STOPPED -> "TUN 已停止";
                default -> phase.label;
            };
            description = switch (phase) {
                case RUNNING -> !status.hotspotEnabled ? "本机流量已接管"
                    : status.hotspotState.startsWith("active") ? "本机与热点共享代理" : "本机流量已接管 · 热点共享待就绪";
                case STOPPED -> status.profile ? "配置已就绪，可以启动 TUN。" : "先添加订阅或导入本地配置。";
                case DISABLED -> "在 Root 管理器启用 MinClash 模块后重启手机。";
                case STARTING -> "正在建立连接，稍候片刻。";
                case WAITING_NETWORK -> "打开 Wi‑Fi 或移动数据，TUN 会自动恢复。";
                case RETRYING -> "TUN 会自动重试，可在「关于」运行诊断。";
                case ORPHANED -> "先停止 TUN，再重新启动。";
                case DEGRADED -> "TUN 正在尝试恢复，可在「关于」运行诊断。";
                case MISSING -> "前往设置，安装 App 内置的模块。";
            };
        } else {
            title = pending ? "等待重启" : phase == null ? "准备连接" : phase.label;
            description = pending ? "重启手机后，已暂存的模块 " + status.pendingVersion + " 将生效。"
                : phase == null ? "先检测环境，再导入你的配置。" : "安装模块后就能启动 TUN。";
        }

        StringBuilder detail = new StringBuilder(description);
        if (installed && status.runtime.protectionDegraded())
            detail.append("\n防泄漏规则未通过检查，正在尝试恢复。请查看保护设置。");
        if (installed && status.runtime.tun6Required() && !status.runtime.tun6())
            detail.append("\n检测到 IPv6 上游，IPv6 路由正在恢复。");
        if (installed && status.protectionArmed)
            detail.append("\n已配置防泄漏阻断；停止 TUN 不会解除，可在设置中关闭保护。");

        String buttonText = busy ? "处理中…" : !installed && pending ? "待重启" : status == null ? "检测环境"
            : !installed ? "安装模块" : active ? "停止 TUN" : "启动 TUN";
        boolean buttonEnabled = !busy && (status == null || !installed && !pending || installed && (active || enabled && status.profile));
        boolean pulsing = running || phase == Module.Phase.STARTING || phase == Module.Phase.RETRYING || phase == Module.Phase.DEGRADED;
        int beaconColor = running ? MINT : pending || active && phase != Module.Phase.STARTING ? AMBER : MUTED;
        connectionHeroCard.render(title, detail.toString(), buttonText, running, pulsing, beaconColor, !active, buttonEnabled);
    }

    private void showMessage(String text) {
        main.removeCallbacks(dismissMessage);
        messageText.animate().cancel();
        messageText.setText(text);
        if (text == null || text.isEmpty()) {
            messageText.setVisibility(View.GONE);
        } else {
            messageText.setAlpha(0f);
            messageText.setVisibility(View.VISIBLE);
            messageText.animate().alpha(1f).setDuration(180).start();
            int timeout = 5_000;
            if (Build.VERSION.SDK_INT >= 29) {
                android.view.accessibility.AccessibilityManager accessibility = getSystemService(android.view.accessibility.AccessibilityManager.class);
                if (accessibility != null) timeout = accessibility.getRecommendedTimeoutMillis(timeout,
                    android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT | android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS);
            }
            main.postDelayed(dismissMessage, timeout);
        }
    }

    private void updateSubscriptionIndicator() {
        SubscriptionCatalog.Entry active = subscriptions == null ? null : subscriptions.active();
        updateSubscriptionIndicator(active, active == null ? null : SubscriptionUsage.load(appPreferences(), active.address()));
    }

    private void updateSubscriptionIndicator(SubscriptionCatalog.Entry active, SubscriptionUsage usage) {
        subscriptionIndicator.setVisibility(selectedPage == 0 && active != null ? View.VISIBLE : View.GONE);
        if (active != null && usage != null) subscriptionIndicator.bind(active, usage, System.currentTimeMillis());
    }

    private void showLogs(String logs) {
        AlertDialog dialog = trackDialog(textDialog("内核日志", logs.isEmpty() ? "暂无内核日志。" : logs)
            .setPositiveButton("关闭", null).show());
        BottomSheetHelper.asBottomSheet(dialog);
    }

    private void showSubscriptionNetworkFailure(Subscription.NetworkFailure failure) {
        AlertDialog dialog = trackDialog(new AlertDialog.Builder(this).setTitle("订阅下载失败").setMessage(failure.getMessage())
            .setNegativeButton("关闭", null).setPositiveButton("诊断与反馈", (d, which) -> runDiagnostics(failure)).show());
        BottomSheetHelper.styleAlert(dialog);
    }

    private void showDiagnosticReport(String report) {
        backgroundDialog = textDialog("诊断报告 · 公开分享版", report)
            .setNegativeButton("关闭", (dialog, which) -> dismissBackgroundResult(background.diagnostics))
            .setOnCancelListener(dialog -> dismissBackgroundResult(background.diagnostics))
            .setNeutralButton("复制", (dialog, which) -> {
                dismissBackgroundResult(background.diagnostics);
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("MinClash 诊断报告", report));
                showMessage("已复制诊断报告，可附上故障现象和复现步骤再发送。");
            }).setPositiveButton("分享…", (dialog, which) -> {
                dismissBackgroundResult(background.diagnostics);
                Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report);
                startActivity(Intent.createChooser(share, "分享诊断报告"));
            }).show();
        BottomSheetHelper.asBottomSheet(backgroundDialog);
    }

    private AlertDialog.Builder textDialog(String title, String text) {
        TextView content = label(text, 12, TEXT, false);
        content.setTypeface(Typeface.MONOSPACE);
        content.setPadding(dp(20), dp(12), dp(20), dp(14));
        content.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        return new AlertDialog.Builder(this).setTitle(title).setView(scroll);
    }

    private LinearLayout column() {
        return ui.column();
    }

    private LinearLayout page(FrameLayout parent, int index) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            int left;
            int top;
            int right;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = safe.left;
                top = safe.top;
                right = safe.right;
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
            }
            view.setPadding(left, top, right, 0);
            return insets;
        });
        LinearLayout body = column();
        body.setPadding(dp(18), dp(index == 0 ? 8 : 14), dp(18), dp(28));
        scroll.addView(body);
        parent.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        pages[index] = scroll;
        return body;
    }

    private void addDivider(LinearLayout parent, int inset) {
        parent.addView(ui.divider(inset, 16));
    }

    private void addNavigation(LinearLayout root) {
        String[] titles = {"概览", "配置", "设置", "关于"};
        int[] icons = {R.drawable.ic_nav_overview, R.drawable.ic_nav_profiles, R.drawable.ic_nav_settings, R.drawable.ic_nav_about};
        bottomNavBar = new BottomNavBar(this, titles, icons, index -> {
            if (index == 2 && selectedPage == 2) settingsNavigation.back();
            selectPage(index);
        });
        root.addView(bottomNavBar);
    }

    private void selectPage(int index) {
        int previous = selectedPage;
        if (previous == 2 && index != 2) settingsNavigation.finishTyping();
        if (previous == 0 && index != 0) resetNetworkChecks();
        selectedPage = Math.max(0, Math.min(pages.length - 1, index));
        if (selectedPage == 3 && refreshButton == null) buildAbout(aboutPage);
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == selectedPage ? View.VISIBLE : View.GONE);
        }
        bottomNavBar.select(selectedPage);
        trafficCard.setActive(resumed && selectedPage == 0);
        updateSubscriptionIndicator();
        updateSettingsBack();
        scheduleLatency(0);
        if (selectedPage != previous) {
            if (selectedPage == 2) render();
            if (selectedPage == 0 && appPreferences().getBoolean("connected", false)) requestStatusRefresh();
            else schedulePoll();
        }
        if (selectedPage == 3) { renderAbout(); showReadyDiagnostic(); }
        warmAppRouting();
    }

    private void updateSettingsBack() {
        if (Build.VERSION.SDK_INT < 33) return;
        boolean handle = selectedPage == 2 && settingsNavigation != null && settingsNavigation.handlesBack();
        if (handle == settingsBackRegistered) return;
        if (handle) {
            if (settingsBack == null) settingsBack = () -> settingsNavigation.back();
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, settingsBack);
        }
        else getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(settingsBack);
        settingsBackRegistered = handle;
    }

    @Override public void onBackPressed() {
        if (selectedPage == 2 && settingsNavigation.back()) return;
        super.onBackPressed();
    }

    private void buttonRow(LinearLayout parent, Button first, Button second, int top) {
        LinearLayout row = new LinearLayout(this);
        row.addView(first, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams next = new LinearLayout.LayoutParams(0, -2, 1);
        next.leftMargin = dp(10);
        row.addView(second, next);
        add(parent, row, top);
    }

    private LinearLayout card(LinearLayout parent, int top) {
        LinearLayout layout = ui.card(20);
        add(parent, layout, top);
        return layout;
    }

    private void add(LinearLayout parent, View child, int top) {
        ui.add(parent, child, top);
    }

    private TextView label(String value, int size, int color, boolean bold) {
        return ui.label(value, size, color, bold);
    }

    private Button button(String title, boolean primary) {
        return primary ? ui.primaryButton(title) : ui.button(title);
    }

    private void styleButton(Button button, boolean primary) {
        ui.styleButton(button, primary);
    }

    private GradientDrawable shape(int color, int radius, boolean border) {
        return border ? ui.outlined(color, radius, BORDER, dp(1)) : ui.surface(color, radius);
    }

    private int dp(int value) { return ui.dp(value); }
}
