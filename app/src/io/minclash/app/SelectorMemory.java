package io.minclash.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.util.*;
import org.json.JSONObject;

/** Keep selector choices by source even when a subscription changes roles. */
final class SelectorMemory {
    static final String KEY = "subscription_selections";
    static final String PENDING = "restore_subscription_selections";

    static Map<String,String> parse(String json) throws Exception {
        JSONObject values = new JSONObject(json);
        if (values.length() > 20000) throw new IOException("代理组选择过多");
        Map<String,String> result = new TreeMap<>();
        for (Iterator<String> it=values.keys(); it.hasNext();) {
            String group=it.next();
            Object value=values.get(group);
            if (SubscriptionMix.scope(group).isEmpty() || group.length()>4116 ||
                !(value instanceof String name) || name.isEmpty() || name.length()>4096 ||
                !SubscriptionMix.scope(name).isEmpty()) throw new IOException("代理组选择无效");
            result.put(group,name);
        }
        return result;
    }

    static void remember(Map<String,String> choices, String primary, String group, String option) {
        if (primary == null || primary.isEmpty() || ProxyGroupSection.isGlobal(group)) return;
        String scope = SubscriptionMix.scope(group);
        if (!SubscriptionMix.scope(option).isEmpty() && !SubscriptionMix.scope(option).equals(scope)) return;
        String key = scope.isEmpty() ? SubscriptionMix.id(primary)+"::"+group : group;
        if (option == null || option.isEmpty()) choices.remove(key);
        else choices.put(key,SubscriptionMix.original(option));
    }

    static List<Controller.Group> selections(Map<String,String> choices, RoutingStore.State state) {
        List<Controller.Group> result = new ArrayList<>();
        if (state.subscription()==null || state.subscription().isEmpty()) return result;
        String main = SubscriptionMix.id(state.subscription());
        Set<String> ids = new HashSet<>();
        for (var part : state.mix()) ids.add(part.id());
        choices.forEach((group,option) -> {
            String id = SubscriptionMix.scope(group);
            if (main.equals(id)) group = SubscriptionMix.original(group);
            else if (!ids.contains(id)) return;
            else if (NodeList.testable(option)) option = id+"::"+option;
            result.add(new Controller.Group(group,option,List.of(),false,true,false));
        });
        return result;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE);
    }
    static void select(Context context, String group, String option) throws Exception {
        String primary = new RoutingStore(context).savedSubscription("");
        Controller.select(group,option);
        SelectionProvider.remember(context, primary, group, option);
    }

    static String choices(Context context) {
        return prefs(context).getString(KEY,"{}");
    }

    static boolean pending(Context context) {
        return prefs(context).getBoolean(PENDING,false);
    }

    static void markPending(Context context) {
        prefs(context).edit().putBoolean(PENDING,true).apply();
    }

    static synchronized void save(Context context, String primary, String group, String option) throws Exception {
        SharedPreferences prefs = prefs(context);
        Map<String,String> choices = parse(prefs.getString(KEY,"{}"));
        remember(choices,primary,group,option);
        prefs.edit().putString(KEY,new JSONObject(choices).toString()).apply();
    }

    static void restorePending(Context context) throws Exception {
        SharedPreferences prefs = prefs(context);
        if (!prefs.getBoolean(PENDING,false)) return;
        RoutingMutations.run(context,()->{
            RoutingStore.State state = new RoutingStore(context).read();
            if (state != null) Controller.restoreSelections(selections(parse(prefs.getString(KEY,"{}")),state));
            prefs.edit().remove(PENDING).apply();
            return null;
        });
    }
}
