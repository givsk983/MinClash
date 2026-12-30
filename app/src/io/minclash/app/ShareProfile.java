package io.minclash.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** The copy used by hotspot clients. Changing it never changes the profile that the phone uses. */
final class ShareProfile {
    static final String SOCKET = "/data/adb/minclash/share/control.sock";
    /** Every change of the copy and its record runs here, one after another. */
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    static final long MAX_AGE_MS = TimeUnit.HOURS.toMillis(12);
    private static final String COPY = "copy", AUTO = "auto";

    /** SUBSCRIPTION and LOCAL come from the profile page. FILE was read only for the clients. */
    enum Kind { SUBSCRIPTION, LOCAL, FILE }

    /** An entry of the profile page. The identity is an address or a local ID. */
    record Choice(Kind kind, String identity, String name, boolean phone) {
        boolean same(Copy copy) { return copy != null && kind == copy.kind() && identity.equals(copy.identity()); }
    }

    /**
     * What the clients got: when it last changed, when it last matched the server, digests of the saved
     * profile and of the installed bytes, and why the last automatic update failed.
     */
    record Copy(Kind kind, String identity, String name, long time, long checked, String library, String installed,
                String failure, long failedAt) {
        boolean subscription() { return kind == Kind.SUBSCRIPTION; }

        /** Also true after the clock was set back. */
        boolean due(long now) { return subscription() && (now < checked || now - checked >= MAX_AGE_MS); }

        /** An older saved profile must not replace a newer download, so only a change since the last look counts. */
        boolean follows(String current) { return subscription() && !current.equals(library); }

        /** Still the copy that a download was started for. */
        boolean same(Copy other) {
            return other != null && kind == other.kind && identity.equals(other.identity) && installed.equals(other.installed);
        }

        Copy failed(String reason, long now) {
            return new Copy(kind, identity, name, time, checked, library, installed, reason, now);
        }

        String encode() throws Exception {
            return new JSONObject().put("kind", kind.name()).put("identity", identity).put("name", name).put("time", time)
                .put("checked", checked).put("library", library).put("installed", installed)
                .put("failure", failure).put("failedAt", failedAt).toString();
        }

        /** Null for anything unreadable. The page then offers to choose again. */
        static Copy decode(String text) {
            try {
                JSONObject saved = new JSONObject(text);
                return new Copy(Kind.valueOf(saved.getString("kind")), saved.getString("identity"), saved.getString("name"),
                    saved.getLong("time"), saved.getLong("checked"), saved.getString("library"), saved.getString("installed"),
                    saved.getString("failure"), saved.getLong("failedAt"));
            } catch (Exception unreadable) { return null; }
        }
    }

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences("share", Context.MODE_PRIVATE); }
    private static SharedPreferences appPrefs(Context context) { return context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE); }

    static List<Choice> choices(Context context) throws Exception {
        SubscriptionCatalog.View view = new SubscriptionCatalog(appPrefs(context), new RoutingStore(context)).view();
        String active = view.subscriptions().activeAddress();
        List<Choice> result = new ArrayList<>();
        for (var entry : view.subscriptions().entries())
            result.add(new Choice(Kind.SUBSCRIPTION, entry.address(), entry.name(), entry.address().equals(active)));
        for (var local : view.locals()) result.add(new Choice(Kind.LOCAL, local.id(), local.name(), local.active()));
        result.sort((a, b) -> Boolean.compare(b.phone(), a.phone()));
        return result;
    }

    /** Null when the module holds a profile that this App did not put there. */
    static Copy current(Context context) { return Copy.decode(prefs(context).getString(COPY, "")); }

    static boolean automatic(Context context) { return prefs(context).getBoolean(AUTO, true); }

    static void setAutomatic(Context context, boolean on) throws Exception {
        prefs(context).edit().putBoolean(AUTO, on).apply();
        if (!ShareUpdateJob.schedule(context) && on) {
            prefs(context).edit().putBoolean(AUTO, false).apply();
            throw new IOException("Android 无法安排自动更新，请稍后重新开启。");
        }
    }

    static void copy(Context context, Choice choice) throws Exception {
        RoutingStore.State saved = saved(context, choice.kind(), choice.identity());
        if (saved == null && choice.kind() == Kind.SUBSCRIPTION) {
            // Listed but never used by the phone. The clients can have it without the phone switching to it.
            try (DownloadRequest request = new DownloadRequest()) {
                saved = new RoutingStore.State(Subscription.download(choice.identity(), request).source(), Map.of(), choice.identity());
            }
            install(context, choice.kind(), choice.identity(), choice.name(), saved, "", System.currentTimeMillis());
            return;
        }
        if (saved == null) throw new IOException("「" + choice.name() + "」还没有保存内容，请先在配置页更新或导入它。");
        long checked = choice.kind() == Kind.SUBSCRIPTION ? libraryChecked(context, choice.identity()) : 0;
        install(context, choice.kind(), choice.identity(), choice.name(), saved, digest(saved), checked);
        ShareUpdateJob.check(context);
    }

    /** Only the clients get this file. It is not added to the saved profiles. */
    static String importFile(Context context, Uri uri) throws Exception {
        String name = ProfilePreviewLoader.localFileName(context, uri);
        RoutingStore.State state = fileState(ProfilePreviewLoader.readLocal(context, uri), name);
        install(context, Kind.FILE, "", name, state, "", 0);
        return name;
    }

    static RoutingStore.State fileState(byte[] content, String name) throws IOException {
        return new RoutingStore.State(Profile.prepareLocalYaml(content).source(), Map.of(), "", List.of(), Set.of(), "share-file", name);
    }

    /** False when the server still has what the clients already use. */
    static boolean updateNow(Context context) throws Exception {
        Copy copy = current(context);
        if (copy == null || !copy.subscription()) throw new IOException("当前配置不是订阅，无法更新。");
        requireListed(context, copy);
        try (DownloadRequest request = new DownloadRequest()) {
            return install(context, copy, Subscription.download(copy.identity(), request).source());
        }
    }

    /** Installs a finished download, unless something else was chosen in the meantime. */
    static void installAutomatic(Context context, Copy expected, byte[] source) throws Exception {
        if (!expected.same(current(context)) || !automatic(context)) return;
        requireListed(context, expected);
        install(context, expected, source);
    }

    /** Passes on what the phone has just saved for the same subscription. */
    static void follow(Context context) throws Exception {
        Copy copy = current(context);
        if (copy == null || !copy.subscription() || !automatic(context) || !Module.status().share.profile()) return;
        RoutingStore.State saved = saved(context, copy.kind(), copy.identity());
        if (saved == null || !copy.follows(digest(saved))) return;
        install(context, copy.kind(), copy.identity(), copy.name(), saved, digest(saved),
            Math.max(copy.checked(), libraryChecked(context, copy.identity())));
    }

    static void recordFailure(Context context, Copy expected, String reason) throws Exception {
        Copy copy = current(context);
        if (expected.same(copy)) save(context, copy.failed(reason, System.currentTimeMillis()));
    }

    private static boolean install(Context context, Copy copy, byte[] source) throws Exception {
        RoutingStore.State saved = saved(context, copy.kind(), copy.identity());
        RoutingStore.State next = saved == null ? new RoutingStore.State(source, Map.of(), copy.identity())
            : saved.withSource(source, copy.identity());
        return install(context, copy.kind(), copy.identity(), copy.name(), next, saved == null ? "" : digest(saved),
            System.currentTimeMillis());
    }

    private static boolean install(Context context, Kind kind, String identity, String name, RoutingStore.State state,
                                   String library, long checked) throws Exception {
        Module.Status status = Module.status();
        byte[] rendered = RoutingStore.renderShare(state, status);
        String installed = hex(sha256().digest(rendered));
        Copy old = current(context);
        // The clients lose the network while the core restarts, so equal content is left alone.
        boolean changed = old == null || !old.installed().equals(installed) || !status.share.profile() || status.share.broken();
        if (changed) Module.run(Module.Command.SHARE_IMPORT, rendered);
        save(context, new Copy(kind, identity, name, changed || !old.identity().equals(identity) || old.kind() != kind ? System.currentTimeMillis() : old.time(),
            checked, library, installed, "", 0));
        ShareUpdateJob.schedule(context);
        return changed;
    }

    private static void save(Context context, Copy copy) throws Exception {
        prefs(context).edit().putString(COPY, copy.encode()).apply();
    }

    private static RoutingStore.State saved(Context context, Kind kind, String identity) throws Exception {
        RoutingStore.SavedProfile saved = new RoutingStore(context).savedProfile(identity, kind == Kind.SUBSCRIPTION);
        return saved == null || saved.state().source().length == 0 ? null : saved.state();
    }

    static void requireListed(Context context, Copy copy) throws Exception {
        if (new SubscriptionCatalog(appPrefs(context), new RoutingStore(context)).load().entries().stream()
            .noneMatch(entry -> entry.address().equals(copy.identity())))
            throw new Removed();
    }

    static final class Removed extends IOException {
        Removed() { super("这个订阅已从配置页删除，无法继续更新。热点设备仍使用现有内容。"); }
    }

    private static long libraryChecked(Context context, String address) {
        return Math.min(System.currentTimeMillis(), SubscriptionUpdateStatus.load(appPrefs(context), address).lastSuccess());
    }

    /** Only downloaded content. Rules edited on the phone do not disturb the clients. */
    static String digest(RoutingStore.State state) {
        MessageDigest digest = sha256();
        digest.update(state.source());
        for (SubscriptionMix.Part part : state.mix()) {
            digest.update(part.id().getBytes(StandardCharsets.UTF_8));
            digest.update(part.source());
        }
        return hex(digest.digest());
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static String hex(byte[] digest) {
        StringBuilder text = new StringBuilder();
        for (byte value : digest) text.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return text.toString();
    }

    static List<Controller.Group> groups() throws Exception {
        List<Controller.Group> groups = Controller.selectable(Controller.parseGroups(new JSONObject(request("GET", "/group", ""))));
        Controller.Group primary = Controller.primaryGroup(Controller.Mode.RULE, groups);
        groups.removeIf(group -> ProxyGroupSection.isGlobal(group.name()));
        if (primary != null && groups.remove(primary)) groups.add(0, primary);
        return groups;
    }

    static void select(String group, String node) throws Exception {
        request("PUT", "/proxies/" + Uri.encode(group), new JSONObject().put("name", node).toString());
    }

    // The phone's action lock does not guard this core.
    private static String request(String method, String path, String body) throws Exception {
        return ControlResponse.body(Module.runRoot(Module.RUNTIME_DIR + "exec $RUNDIR/bin/socket-request " + SOCKET,
            Module.Command.API, Controller.packet(method, path, body), 10), false);
    }

    private ShareProfile() {}
}
