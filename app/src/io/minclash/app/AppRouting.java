package io.minclash.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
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
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

final class AppRouting {
    record Entry(String label, String packageName, String target, boolean installed, boolean system,
                 boolean launchable, boolean bypassed) {
        Entry(String label, String packageName, String target, boolean installed, boolean system, boolean launchable) {
            this(label, packageName, target, installed, system, launchable, false);
        }
        boolean assigned() { return bypassed || !target.isEmpty(); }
        boolean userFacing() { return !system || launchable || assigned(); }
    }

    record Screen(RoutingStore.State state, List<Entry> applications, List<String> targets,
                  Module.Status status, boolean rootInventory, boolean systemInventoryEmpty, boolean allowRoot) {}

    record Choice(String target, boolean bypassed) {
        String label() {
            return bypassed ? "绕过 TUN（游戏直连）" : target.isEmpty() ? "跟随订阅规则"
                : target.equals("DIRECT") ? "直连" : "代理组：" + SubscriptionMix.targetLabel(target);
        }
    }

    static List<Choice> choices(List<String> targets, boolean includeBypass) {
        List<Choice> result = new ArrayList<>();
        result.add(new Choice("", false));
        if (targets.contains("DIRECT")) result.add(new Choice("DIRECT", false));
        if (includeBypass) result.add(new Choice("", true));
        for (String target : new java.util.LinkedHashSet<>(targets)) {
            if (!target.isEmpty() && !target.equals("DIRECT")) result.add(new Choice(target, false));
        }
        return List.copyOf(result);
    }

    /** In-memory session shared across inventory reloads and Activity recreation. */
    static final class Draft {
        private final boolean active;
        private final String subscription, localId;
        private final Map<String, String> applications;
        private final Set<String> bypassed;
        final Map<String, Choice> edits = new TreeMap<>();
        boolean reapply;
        String filter = AppCategories.APPS;
        String query = "";

        Draft(RoutingStore.SavedProfile original) {
            active = original.active();
            RoutingStore.State state = original.state();
            subscription = state.subscription();
            localId = state.localId();
            applications = state.applications();
            bypassed = state.bypassedApps();
        }

        boolean dirty() { return reapply || !edits.isEmpty(); }

        private Choice original(String name) {
            return new Choice(applications.getOrDefault(name, ""), bypassed.contains(name));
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
                false, false, false, bypassed.contains(name)));
            return result;
        }

        boolean compatible(RoutingStore.SavedProfile current, List<String> targets) {
            RoutingStore.State now = current.state();
            if (active != current.active()
                || !java.util.Objects.equals(subscription, now.subscription())
                || !java.util.Objects.equals(localId, now.localId())) return false;
            for (var entry : edits.entrySet()) {
                String name = entry.getKey(), target = entry.getValue().target();
                if (!original(name).equals(new Choice(now.applications().getOrDefault(name, ""), now.bypassedApps().contains(name)))
                        || !target.isEmpty() && !targets.contains(target)) return false;
            }
            return true;
        }
    }

    // Pin both the package and the active profile while the user searches the overlay.
    record QuickRule(ForegroundApp.App app, RoutingStore.State state, List<Choice> choices) {
        static QuickRule open(ForegroundApp.App app, RoutingStore.State state) throws IOException {
            if (state.bypassedApps().contains(app.packageName())) {
                throw new IOException("此应用已绕过 TUN，请先在「分流规则」中取消绕过。");
            }
            return new QuickRule(app, state, AppRouting.choices(state.selectableRoutingTargets(), false));
        }

        Choice current() {
            return new Choice(state.applications().getOrDefault(app.packageName(), ""), false);
        }

        Map<String, Choice> edit(Choice choice) throws IOException {
            if (!choices.contains(choice)) throw new IOException("请选择可用的分流出口。");
            return Map.of(app.packageName(), choice);
        }

        RoutingStore.ApplyMethod save(Context context, Choice choice) throws Exception {
            return new RoutingStore(context).saveAppRouting(new RoutingStore.SavedProfile(state, -1), edit(choice), false);
        }
    }

    /** Cache inventory only: every open still reads the current subscription and personal policies. */
    static final class Loader {
        private record Inventory(List<Entry> entries, boolean root, boolean empty, boolean allowRoot,
                                 long created, int generation) {}
        private Inventory cached;
        private volatile int generation;

        void invalidate() { generation++; }

        Screen load(Context context, boolean allowRoot, Module.Status status) throws Exception {
            RoutingStore.State state = new RoutingStore(context).load();
            return load(context, allowRoot, status == null ? Module.status() : status, state);
        }

        Screen load(Context context, boolean allowRoot, Module.Status status, RoutingStore.State state) throws Exception {
            Inventory inventory = inventory(context, allowRoot);
            Map<String, Entry> entries = new TreeMap<>();
            for (Entry app : inventory.entries()) {
                entries.put(app.packageName(), new Entry(app.label(), app.packageName(),
                    state.applications().getOrDefault(app.packageName(), ""), true, app.system(), app.launchable(), state.bypassedApps().contains(app.packageName())));
            }
            for (Map.Entry<String, String> rule : state.applications().entrySet()) {
                entries.putIfAbsent(rule.getKey(), new Entry(rule.getKey(), rule.getKey(), rule.getValue(), false,
                    false, false));
            }
            for (String name : state.bypassedApps()) {
                entries.putIfAbsent(name, new Entry(name, name, "", false, false, false, true));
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

        private Inventory inventory(Context context, boolean allowRoot) throws Exception {
            int current = generation;
            Inventory inventory = cached;
            if (inventory == null || inventory.generation() != current || inventory.allowRoot() != allowRoot
                || SystemClock.elapsedRealtime() - inventory.created() >= 60000) {
                inventory = readInventory(context, allowRoot, current);
                cached = inventory;
            }
            return inventory;
        }

        private Inventory readInventory(Context context, boolean allowRoot, int current) throws Exception {
            PackageManager manager = context.getPackageManager();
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
            return new Inventory(java.util.Collections.unmodifiableList(entries), root, empty, allowRoot, SystemClock.elapsedRealtime(), current);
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
