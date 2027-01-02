package io.minclash.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ChangedPackages;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.SystemClock;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

final class AppRouting {
    record Entry(String label, String packageName, String target, boolean installed, boolean system,
                 boolean launchable) {
        Entry withChoice(Choice choice) {
            return new Entry(label, packageName, choice.target(), installed, system, launchable);
        }
        boolean assigned() { return !target.isEmpty(); }
        boolean userFacing() { return !system || launchable || assigned(); }
    }

    record Screen(RoutingStore.State state, List<Entry> applications, List<String> targets,
                  Module.Status status, boolean rootInventory, boolean systemInventoryEmpty, boolean allowRoot) {}

    record Choice(String target) {
        String label() {
            return target.isEmpty() ? "跟随订阅规则"
                : target.equals("DIRECT") ? "直连" : "代理组：" + SubscriptionMix.targetLabel(target);
        }
    }

    static List<Choice> choices(List<String> targets) {
        List<Choice> result = new ArrayList<>();
        result.add(new Choice(""));
        if (targets.contains("DIRECT")) result.add(new Choice("DIRECT"));
        for (String target : new java.util.LinkedHashSet<>(targets)) {
            if (!target.isEmpty() && !target.equals("DIRECT")) result.add(new Choice(target));
        }
        return List.copyOf(result);
    }

    /** In-memory session shared across inventory reloads and Activity recreation. */
    static final class Draft {
        private final boolean active;
        private final String subscription, localId;
        private final Map<String, String> applications;
        final Map<String, Choice> edits = new TreeMap<>();
        String filter = AppCategories.APPS;
        String query = "";

        Draft(RoutingStore.SavedProfile original) {
            active = original.active();
            RoutingStore.State state = original.state();
            subscription = state.subscription();
            localId = state.localId();
            applications = state.applications();
        }

        boolean dirty() { return !edits.isEmpty(); }

        private Choice original(String name) {
            return new Choice(applications.getOrDefault(name, ""));
        }

        void stage(String name, Choice value) {
            if (original(name).equals(value)) edits.remove(name);
            else edits.put(name, value);
        }

        List<Entry> includeMissing(List<Entry> entries) {
            if (edits.isEmpty()) return entries;
            Set<String> missing = new java.util.TreeSet<>(edits.keySet());
            for (Entry app : entries) missing.remove(app.packageName());
            if (missing.isEmpty()) return entries;
            List<Entry> result = new ArrayList<>(entries);
            for (String name : missing) result.add(new Entry(name, name, applications.getOrDefault(name, ""),
                false, false, false));
            return result;
        }

        boolean compatible(RoutingStore.SavedProfile current, List<String> targets) {
            RoutingStore.State now = current.state();
            if (active != current.active()
                || !java.util.Objects.equals(subscription, now.subscription())
                || !java.util.Objects.equals(localId, now.localId())) return false;
            for (var entry : edits.entrySet()) {
                String name = entry.getKey(), target = entry.getValue().target();
                if (!original(name).equals(new Choice(now.applications().getOrDefault(name, "")))
                        || !target.isEmpty() && !targets.contains(target)) return false;
            }
            return true;
        }
    }

    // A saved rule is not proof of an observed connection. Only ordinary rule-mode
    // apps can benefit from closing old connections after a hot reload.
    record Effect(Controller.Mode mode, List<Entry> ordinary, String notice) {
        String feedback() {
            if (ordinary.isEmpty()) return notice;
            String prefix = notice.isEmpty() ? "" : notice + "\n";
            String subject = notice.isEmpty() ? "应用分流" : "其余应用的分流";
            if (mode == null) return prefix + "暂时无法确认当前模式。";
            if (mode != Controller.Mode.RULE)
                return prefix + "当前为" + mode.label + "模式，" + subject + "未生效。请切换至规则模式。";
            return prefix + subject + "在规则模式下仅对新连接生效。";
        }

        static Effect read(Context context, List<Entry> apps, boolean allowRoot) {
            Controller.Mode mode = null;
            try {
                Module.Status status = Module.status();
                if (!status.running()) return new Effect(null, List.of(), "TUN 未就绪，请检查连接状态。");
                try { mode = Controller.mode(true); }
                catch (Exception unavailable) { /* Still report overriding policies. */ }
                if (status.runtime.protectionDegraded())
                    return new Effect(mode, List.of(), "防泄漏规则待恢复，暂时无法确认分流状态。");
                List<ProtectionPolicy.App> protectedApps = status.protectionArmed
                    ? ProtectionPolicy.parse(new JSONObject(Module.readProtectionPolicy(status)).getJSONObject("policy")).apps
                    : List.of();
                Map<String, LiveConnections.AppIdentity> identities = protectedApps.isEmpty() ? Map.of()
                    : LiveConnections.resolveApps(apps.stream().map(Entry::packageName)
                        .collect(java.util.stream.Collectors.toList()), context, allowRoot);
                Set<String> games = new HashSet<>();
                if (status.gameActive && android.os.Process.myUid() < 100000) {
                    for (String name : Module.run(Module.Command.GAME_GET, null).split("\\R"))
                        if (!name.isEmpty()) games.add(name);
                    if (games.isEmpty() || !status.gameConfigured)
                        return new Effect(mode, List.of(), "游戏加速兼容状态有变化，请重连后核对。");
                }
                return classify(mode, apps, protectedApps, identities, games);
            } catch (Exception unavailable) {
                return new Effect(mode, List.of(), "无法确认当前分流策略，请检查 TUN 和保护设置。");
            }
        }

        static Effect classify(Controller.Mode mode, List<Entry> apps, List<ProtectionPolicy.App> protectedApps,
                               Map<String, LiveConnections.AppIdentity> identities, Set<String> games) {
            List<Entry> ordinary = new ArrayList<>();
            int guarded = 0, system = 0, unknown = 0;
            String target = "";
            for (Entry app : apps) {
                String name = app.packageName();
                var id = identities.get(name);
                if (!protectedApps.isEmpty() && id == null) {
                    unknown++;
                    continue;
                }
                ProtectionPolicy.App match = null;
                for (var policy : protectedApps) {
                    if (policy.uid() == id.uid()) { match = policy; break; }
                }
                if (match != null) {
                    guarded++;
                    target = match.target();
                } else if (games.contains(name)) system++;
                else ordinary.add(app);
            }
            List<String> notes = new ArrayList<>();
            if (guarded > 0) notes.add(apps.size() == 1
                ? "防泄漏优先，使用保护出口「" + SubscriptionMix.targetLabel(target) + "」，不可用时阻断。"
                : guarded + " 个应用优先执行防泄漏策略。");
            if (system > 0) notes.add((apps.size() == 1 ? "" : system + " 个应用") + "由游戏加速兼容接管，使用系统路由。");
            if (unknown > 0) notes.add(unknown + " 个应用无法核对保护身份。");
            return new Effect(mode, List.copyOf(ordinary), String.join("\n", notes));
        }
    }

    // selectionWarning: applied, but some group selections were not restored. Keep it visible.
    record QuickResult(Choice choice, RoutingStore.ApplyMethod method, Controller.Mode mode, String notice,
                       boolean selectionWarning) {
        QuickResult(Choice choice, RoutingStore.ApplyMethod method, Controller.Mode mode, String notice) {
            this(choice, method, mode, notice, false);
        }

        QuickResult(Choice choice, RoutingStore.ApplyMethod method, Controller.Mode mode) {
            this(choice, method, mode, "");
        }

        boolean canDisconnect() {
            return notice.isEmpty() && method == RoutingStore.ApplyMethod.RELOADED && mode == Controller.Mode.RULE;
        }

        boolean autoDismiss() {
            return !selectionWarning && notice.isEmpty()
                && (method == RoutingStore.ApplyMethod.SAVED || method != null && mode == Controller.Mode.RULE);
        }

        String feedback() {
            String saved = "已保存 · " + choice.label() + "\n";
            if (method == RoutingStore.ApplyMethod.SAVED) return saved + "TUN 未运行，下次启动并使用规则模式时生效。";
            if (!notice.isEmpty()) return saved + notice;
            if (mode == null) return saved + "无法确认当前模式，请检查 TUN 和代理模式。";
            if (mode != Controller.Mode.RULE) return saved + "当前为" + mode.label + "模式，应用分流未生效。切换到规则模式后，新连接才会使用此规则。";
            return saved + (method == RoutingStore.ApplyMethod.RESTARTED
                ? "规则模式 · TUN 已重建，重连后使用此规则。"
                : "规则模式 · 仅对新连接生效，旧连接可能仍走原出口。");
        }
    }

    // Pin both the package and the active profile while the user searches the overlay.
    record QuickRule(ForegroundApp.App app, RoutingStore.State state, List<Choice> choices) {
        static QuickRule open(ForegroundApp.App app, RoutingStore.State state) throws IOException {
            return new QuickRule(app, state, AppRouting.choices(state.selectableRoutingTargets()));
        }

        Choice current() {
            return new Choice(state.applications().getOrDefault(app.packageName(), ""));
        }

        Map<String, Choice> edit(Choice choice) throws IOException {
            if (!choices.contains(choice)) throw new IOException("请选择可用的分流出口。");
            return Map.of(app.packageName(), choice);
        }

        RoutingStore.ApplyMethod save(Context context, Choice choice, boolean allowRestart) throws Exception {
            return new RoutingStore(context).saveAppRouting(new RoutingStore.SavedProfile(state, -1), edit(choice), allowRestart);
        }
    }

    /** Cache inventory only: every open still reads the current subscription and personal policies. */
    static final class Loader {
        /** Installed apps and outlets never touch the routing file, so they are read beside RoutingStore.WORKER. */
        static final ExecutorService READER = Executors.newSingleThreadExecutor();
        /** Lists the package change sequence cannot vouch for expire instead. */
        static final long UNCHECKED_LIFETIME_MS = 60_000;

        /**
         * packages: the system package change sequence read before this list, or -1 when unknown.
         * restricted: the vendor app list permission was not granted, so the list may be partial.
         */
        record Inventory(List<Entry> entries, boolean root, boolean empty, boolean allowRoot,
                         long created, int generation, int packages, boolean restricted) {
            // No change is reported for packages this App cannot see (a Root list), or for a grant
            // that widens a restricted or empty list.
            boolean checked() { return !root && !empty && !restricted && packages >= 0; }
        }
        private volatile Inventory cached;
        private volatile int generation;

        void invalidate() { generation++; }

        Screen load(Context context, boolean allowRoot, Module.Status status, RoutingStore.State state) throws Exception {
            return screen(state, inventory(context, allowRoot), status, allowRoot);
        }

        /** Lists installed apps on READER, reusing the last list while no package has changed. */
        CompletableFuture<Inventory> read(Context context, boolean allowRoot) {
            Context app = context.getApplicationContext();
            return CompletableFuture.supplyAsync(() -> {
                try { return inventory(app, allowRoot); }
                catch (Exception error) { throw new CompletionException(error); }
            }, READER);
        }

        /** Whether this list is still the one the next read would return, without listing apps again. */
        boolean current(Context context, Inventory inventory) {
            return inventory != null && inventory == cached
                && reusable(inventory, generation, inventory.allowRoot(), SystemClock.elapsedRealtime(),
                    inventory.checked() && packagesChanged(context, inventory.packages()));
        }

        /** Only a checked list survives leaving the App; the others may have changed with no signal. */
        boolean keptOnReturn(Context context) {
            Inventory inventory = cached;
            return inventory != null && inventory.checked() && current(context, inventory);
        }

        /** Refreshing a Root, restricted or empty list in the background means a Root query or a partial read nobody asked for. */
        boolean warmable() {
            Inventory inventory = cached;
            return inventory == null || inventory.checked();
        }

        static boolean reusable(Inventory inventory, int generation, boolean allowRoot, long now, boolean packagesChanged) {
            if (inventory == null || inventory.generation() != generation || inventory.allowRoot() != allowRoot) return false;
            if (!inventory.checked()) return now - inventory.created() < UNCHECKED_LIFETIME_MS;
            return !packagesChanged;
        }

        static Screen screen(RoutingStore.State state, Inventory inventory, Module.Status status, boolean allowRoot) throws IOException {
            Map<String, Entry> entries = new TreeMap<>();
            for (Entry app : inventory.entries()) {
                entries.put(app.packageName(), new Entry(app.label(), app.packageName(),
                    state.applications().getOrDefault(app.packageName(), ""), true, app.system(), app.launchable()));
            }
            for (Map.Entry<String, String> rule : state.applications().entrySet()) {
                entries.putIfAbsent(rule.getKey(), new Entry(rule.getKey(), rule.getKey(), rule.getValue(), false,
                    false, false));
            }
            List<Entry> applications = new ArrayList<>(entries.values());
            Collator collator = Collator.getInstance();
            applications.sort(Comparator.comparing((Entry app) -> !app.assigned())
                .thenComparing(Entry::label, collator).thenComparing(Entry::packageName));
            return new Screen(state, applications, state.selectableRoutingTargets(), status,
                inventory.root(), inventory.empty(), allowRoot);
        }

        List<Entry> installedApps(Context context, boolean allowRoot) throws Exception {
            return inventory(context, allowRoot).entries();
        }

        // Also called on RoutingStore.WORKER for scoped profiles; a second caller reuses the first list.
        private synchronized Inventory inventory(Context context, boolean allowRoot) throws Exception {
            int current = generation;
            Inventory inventory = cached;
            if (!reusable(inventory, current, allowRoot, SystemClock.elapsedRealtime(),
                    inventory != null && inventory.checked() && packagesChanged(context, inventory.packages()))) {
                inventory = readInventory(context, allowRoot, current);
                cached = inventory;
            }
            return inventory;
        }

        private static int packageSequence(PackageManager manager) {
            try {
                ChangedPackages changes = manager.getChangedPackages(0);
                return changes == null ? 0 : changes.getSequenceNumber();
            } catch (RuntimeException unavailable) { return -1; }
        }

        private static boolean packagesChanged(Context context, int sequence) {
            try { return context.getPackageManager().getChangedPackages(sequence) != null; }
            catch (RuntimeException unavailable) { return true; }
        }

        private Inventory readInventory(Context context, boolean allowRoot, int current) throws Exception {
            PackageManager manager = context.getPackageManager();
            // Read before the list, so a package changed during the read invalidates it.
            int packages = packageSequence(manager);
            boolean restricted = InstalledAppsAccess.needsRequest(context);
            List<Entry> entries = new ArrayList<>();
            Set<String> launchers = new HashSet<>();
            try {
                for (ResolveInfo info : manager.queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
                    if (info.activityInfo != null) launchers.add(info.activityInfo.packageName);
                }
            } catch (SecurityException ignored) { }
            List<ApplicationInfo> installed;
            try { installed = manager.getInstalledApplications(0); }
            catch (SecurityException denied) { installed = new ArrayList<>(); }
            for (ApplicationInfo app : installed) {
                if (app.packageName.equals(context.getPackageName())) continue;
                String label = app.packageName;
                try { label = manager.getApplicationLabel(app).toString(); }
                catch (RuntimeException ignored) { }
                entries.add(new Entry(label, app.packageName, "", true,
                    (app.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0,
                    launchers.contains(app.packageName)));
            }
            boolean empty = entries.isEmpty();
            boolean root = allowRoot && empty;
            if (root) {
                JSONArray apps = rootQuery(context, java.util.Collections.emptyList());
                for (int i = 0; i < apps.length(); i++) {
                    JSONObject app = apps.getJSONObject(i);
                    String name = app.getString("package");
                    if (!name.equals(context.getPackageName())) entries.add(new Entry(app.getString("label"), name,
                        "", true, app.optBoolean("system"), app.optBoolean("launchable")));
                }
                if (entries.isEmpty()) throw new IOException("系统和 Root 查询均未返回可选应用，请检查应用列表访问限制。");
            }
            return new Inventory(java.util.Collections.unmodifiableList(entries), root, empty, allowRoot,
                SystemClock.elapsedRealtime(), current, packages, restricted);
        }
    }

    /** Empty packages requests metadata; otherwise only these packages' icons are encoded. */
    static JSONArray rootQuery(Context context, List<String> packages) throws Exception {
        return rootQuery(context, packages, false);
    }

    static JSONArray rootUids(Context context) throws Exception {
        return rootQuery(context, Collections.emptyList(), true);
    }

    private static JSONArray rootQuery(Context context, List<String> packages, boolean uidsOnly) throws Exception {
        String apk = context.getApplicationInfo().sourceDir;
        String command = "CLASSPATH='" + apk.replace("'", "'\\''")
            + "' /system/bin/app_process /system/bin io.minclash.app.RootApps "
            + android.os.Process.myUid() / 100000;
        if (uidsOnly) command += " uids";
        else if (!packages.isEmpty()) {
            command += " icons";
            for (String name : packages) {
                if (!name.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")) throw new IOException("无效的应用包名。");
                command += " " + name;
            }
        }
        String output = Module.runRoot(command, Module.Command.API, null, 30);
        int start = output.lastIndexOf(RootApps.MARKER);
        if (start < 0) throw new IOException("Root 读取未成功，请检查 MinClash 的 Root 授权。");
        return new JSONArray(output.substring(start + RootApps.MARKER.length()).trim());
    }

    private AppRouting() {}
}
