package io.minclash.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** The copy used by hotspot clients. It never follows the profile it came from. */
final class ShareProfile {
    static final String SOCKET = "/data/adb/minclash/share/control.sock";

    /** An entry of the profile page. The identity is an address or a local ID. */
    record Choice(boolean subscription, String identity, String name, boolean phone) {
        boolean same(Copy copy) { return copy != null && subscription == copy.subscription() && identity.equals(copy.identity()); }
    }
    record Copy(boolean subscription, String identity, String name, long time) {}

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences("share", Context.MODE_PRIVATE); }

    static List<Choice> choices(Context context) throws Exception {
        SubscriptionCatalog.View view = new SubscriptionCatalog(
            context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE), new RoutingStore(context)).view();
        String active = view.subscriptions().activeAddress();
        List<Choice> result = new ArrayList<>();
        for (var entry : view.subscriptions().entries())
            result.add(new Choice(true, entry.address(), entry.name(), entry.address().equals(active)));
        for (var local : view.locals()) result.add(new Choice(false, local.id(), local.name(), local.active()));
        result.sort((a, b) -> Boolean.compare(b.phone(), a.phone()));
        return result;
    }

    /** Null when the module holds a profile that this App did not copy. */
    static Copy current(Context context) {
        SharedPreferences saved = prefs(context);
        String identity = saved.getString("identity", "");
        return identity.isEmpty() ? null : new Copy(saved.getBoolean("subscription", false), identity,
            saved.getString("name", ""), saved.getLong("time", 0));
    }

    static void copy(Context context, Choice choice) throws Exception {
        RoutingStore.SavedProfile saved = new RoutingStore(context).savedProfile(choice.identity(), choice.subscription());
        if (saved == null || saved.state().source().length == 0)
            throw new IOException("「" + choice.name() + "」还没有保存内容，请先在配置页更新或导入它。");
        Module.run(Module.Command.SHARE_IMPORT, RoutingStore.renderShare(saved.state(), Module.status()));
        prefs(context).edit().putBoolean("subscription", choice.subscription()).putString("identity", choice.identity())
            .putString("name", choice.name()).putLong("time", System.currentTimeMillis()).apply();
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
