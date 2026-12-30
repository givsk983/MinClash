package io.minclash.app;

import android.content.Context;
import android.os.SystemClock;
import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Private subscription source and personal policies, independent of the generated core config. */
final class RoutingStore {
    static final String LEGACY_LOCAL_ID = "legacy-local";
    private static final String LEGACY_LOCAL_NAME = "本地配置";
    private static final String INACTIVE_PROFILES = "inactiveProfiles";
    private static final String TUN_SETTINGS = "tunSettings";

    // Serialize configuration changes across Activities and scheduled subscription updates.
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final String ROUTING_FILE = "app-routing.json";
    private static int generation;
    private static long lastWrite;

    // The notification process can commit an app rule while an Activity holds a cached
    // list or a subscription preview. Include the shared file in the invalidation check.
    static synchronized int generation(Context context) {
        long modified = new File(context.getFilesDir(), ROUTING_FILE).lastModified();
        if (modified != lastWrite) {
            lastWrite = modified;
            generation++;
        }
        return generation;
    }

    private static synchronized void changed() { generation++; }

    // The profile is applied; only group selections failed. Keep how it was applied.
    static final class SelectionRestoreFailure extends IOException {
        final ApplyMethod method;

        SelectionRestoreFailure(Exception cause, ApplyMethod method) {
            super(method == ApplyMethod.RELOADED
                ? "配置已应用，但部分节点选择未能恢复。请检查代理组。"
                : "配置已保存，TUN 已恢复，但部分节点选择未能恢复。请检查代理组。", cause);
            this.method = method;
        }
    }

    record State(byte[] source, Map<String, String> applications, String subscription, List<PersonalRules.Rule> rules,
                 Set<String> bypassedApps, String localId, String localName, String proxyDnsTarget, String privateNodes,
                 boolean privateNodesEnabled, DnsSettings dnsSettings, List<SubscriptionMix.Part> mix, boolean privateDns) {
        State(byte[] source, Map<String, String> applications, String subscription, List<PersonalRules.Rule> rules,
              Set<String> bypassedApps, String localId, String localName, String proxyDnsTarget, String privateNodes,
              boolean privateNodesEnabled, DnsSettings dnsSettings, List<SubscriptionMix.Part> mix) {
            this(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget,
                 privateNodes, privateNodesEnabled, dnsSettings, mix, false);
        }
        State withPrivateDns(boolean on) {
            return new State(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget,
                privateNodes, privateNodesEnabled, dnsSettings, mix, on);
        }
        State(byte[] source, Map<String, String> applications, String subscription, List<PersonalRules.Rule> rules,
                 Set<String> bypassedApps, String localId, String localName, String proxyDnsTarget, String privateNodes,
                 boolean privateNodesEnabled, DnsSettings dnsSettings) {
            this(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget,
                 privateNodes, privateNodesEnabled, dnsSettings, List.of());
        }
        State withMix(List<SubscriptionMix.Part> parts) {
            return new State(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget,
                privateNodes, privateNodesEnabled, dnsSettings, parts, privateDns);
        }
        State(byte[] source, Map<String, String> applications, String subscription, List<PersonalRules.Rule> rules,
              Set<String> bypassedApps, String localId, String localName, String proxyDnsTarget, String privateNodes,
              boolean privateNodesEnabled) {
            this(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget,
                privateNodes, privateNodesEnabled, DnsSettings.DEFAULT);
        }
        State(byte[] source, Map<String, String> applications, String subscription, List<PersonalRules.Rule> rules,
              Set<String> bypassedApps, String localId, String localName, String proxyDnsTarget) {
            this(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget, "", false);
        }
        State(byte[] source, Map<String, String> applications, String subscription, List<PersonalRules.Rule> rules,
              Set<String> bypassedApps, String localId, String localName) {
            this(source, applications, subscription, rules, bypassedApps, localId, localName, "");
        }
        State(byte[] source, Map<String, String> applications, String subscription, List<PersonalRules.Rule> rules,
              Set<String> bypassedApps) {
            this(source, applications, subscription, rules, bypassedApps, null, null);
        }
        State(byte[] source, Map<String, String> applications, String subscription, List<PersonalRules.Rule> rules) {
            this(source, applications, subscription, rules, Collections.emptySet());
        }
        State(byte[] source, Map<String, String> applications, String subscription) {
            this(source, applications, subscription, Collections.emptyList());
        }
        State(byte[] source, Map<String, String> applications) { this(source, applications, null); }

        State {
            source = source.clone();
            mix = List.copyOf(mix);
            applications = Collections.unmodifiableMap(new TreeMap<>(applications));
            rules = Collections.unmodifiableList(new ArrayList<>(rules));
            bypassedApps = Collections.unmodifiableSet(new TreeSet<>(bypassedApps));
            Objects.requireNonNull(proxyDnsTarget);
            Objects.requireNonNull(privateNodes);
            Objects.requireNonNull(dnsSettings);
        }
        State withSource(byte[] source, String subscription) {
            boolean local = subscription == null || subscription.isEmpty();
            boolean sameSubscription = !local && Objects.equals(this.subscription, subscription);
            return new State(source, applications, subscription, rules, bypassedApps,
                local ? localId : null, local ? localName : null, proxyDnsTarget,
                sameSubscription ? privateNodes : "", sameSubscription && privateNodesEnabled, dnsSettings, sameSubscription ? mix : List.of(), sameSubscription && privateDns);
        }
        State withApplications(Map<String, String> applications) {
            return new State(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget, privateNodes, privateNodesEnabled, dnsSettings, mix, privateDns);
        }
        State withRules(List<PersonalRules.Rule> rules) {
            return new State(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget, privateNodes, privateNodesEnabled, dnsSettings, mix, privateDns);
        }
        State withBypassedApps(Set<String> packages) {
            return new State(source, applications, subscription, rules, packages, localId, localName, proxyDnsTarget, privateNodes, privateNodesEnabled, dnsSettings, mix, privateDns);
        }
        State withProxyDns(String target) {
            return new State(source, applications, subscription, rules, bypassedApps, localId, localName, target, privateNodes, privateNodesEnabled, dnsSettings, mix, privateDns);
        }
        State withPrivateNodes(String nodes) {
            return new State(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget, nodes, privateNodesEnabled, dnsSettings, mix, privateDns);
        }
        State withPrivateNodesEnabled(boolean enabled) {
            return new State(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget, privateNodes, enabled, dnsSettings, mix, privateDns);
        }
        State withDnsSettings(DnsSettings settings) {
            return new State(source, applications, subscription, rules, bypassedApps, localId, localName, proxyDnsTarget,
                privateNodes, privateNodesEnabled, settings, mix, privateDns);
        }
        byte[] sourceWithPrivateNodes() throws IOException {
            if ((!privateNodes.isEmpty() || privateNodesEnabled) && (subscription == null || subscription.isEmpty())) {
                throw new IOException("私人节点需保存到一份订阅。");
            }
            return Profile.withPrivateNodes(SubscriptionMix.combine(this), privateNodes, privateNodesEnabled);
        }
        List<String> selectableRoutingTargets() throws IOException {
            // The raw source still includes any similarly named group supplied by the subscription itself.
            return Profile.routingTargets(privateNodesEnabled ? sourceWithPrivateNodes() : SubscriptionMix.combine(this));
        }

        ProtectionTargets protectionTargets() throws IOException {
            List<String> configured = Profile.routingTargets(sourceWithPrivateNodes());
            configured.removeIf(target -> !ProtectionPolicy.safeTarget(target));
            if (privateNodesEnabled || privateNodes.isEmpty()) return new ProtectionTargets(configured, configured);

            List<String> selectable = new ArrayList<>(configured);
            selectable.remove(Profile.PRIVATE_OUTLET);
            return new ProtectionTargets(configured, selectable);
        }
    }

    record ProtectionTargets(List<String> configured, List<String> selectable) {}
    record LocalProfile(String id, String name, boolean active) {}
    record PrivateNodesSettings(boolean enabled, boolean hasNodes, boolean privateDns, int dnsApps) {}
    record SavedProfile(State state, int inactiveIndex) {
        boolean active() { return inactiveIndex < 0; }
    }

    private final AtomicFile file;
    private final ProfileApplyJournal journal;
    private final Context context;

    RoutingStore(Context context) {
        this.context = context;
        file = new AtomicFile(new File(context.getFilesDir(), ROUTING_FILE));
        journal = new ProfileApplyJournal(context.getFilesDir());
    }

    State load() throws Exception {
        State saved = read();
        return saved == null ? installedState(Module.readProfile()) : saved;
    }

    State loadIfAvailable(Module.Status status) throws Exception {
        if (status.profile) return load();
        return read();
    }

    TunSettings tunSettings() throws Exception { return tunSettings(readObject()); }

    private static TunSettings tunSettings(JSONObject saved) throws IOException {
        if (saved == null || !saved.has(TUN_SETTINGS)) return TunSettings.DEFAULT;
        JSONObject settings = saved.optJSONObject(TUN_SETTINGS);
        if (settings == null) throw new IOException("已保存的 TUN 设置无效。");
        return TunSettings.fromJson(settings);
    }

    private record TunChange(TunSettings settings, boolean reconnectAllowed, boolean nextStart) {}

    ApplyMethod setTunSettings(TunSettings expected, TunSettings settings, boolean reconnectAllowed, boolean nextStart) throws Exception {
        return RoutingMutations.run(context, () -> {
            BackupStore.requireResolved(context);
            recoverPending();
            if (!tunSettings().equals(expected)) throw new IOException("TUN 设置已变化，请重新打开设置。");
            State active = load();
            return apply(null, active, true, null, new TunChange(settings, reconnectAllowed, nextStart));
        });
    }

    ApplyMethod setProxyDns(State expected, String target) throws Exception {
        return RoutingMutations.run(context, () -> {
            RoutingMutations.recoverPending(context);
            State latest = load();
            if (!identity(latest).equals(identity(expected)) || !Arrays.equals(latest.source(), expected.source())
                || !latest.privateNodes().equals(expected.privateNodes())
                || !latest.proxyDnsTarget().equals(expected.proxyDnsTarget())) {
                throw new IOException("当前配置或 DNS 出口已变化，请重新打开 DNS 查询出口。");
            }
            return apply(latest.withProxyDns(target));
        });
    }

    ApplyMethod setDnsSettings(State expected, DnsSettings settings) throws Exception {
        return RoutingMutations.run(context, () -> {
            RoutingMutations.recoverPending(context);
            State latest = load();
            if (!identity(latest).equals(identity(expected)) || !Arrays.equals(latest.source(), expected.source())
                || !latest.dnsSettings().equals(expected.dnsSettings()) || !latest.proxyDnsTarget().equals(expected.proxyDnsTarget())) {
                throw new IOException("当前配置或 DNS 设置已变化，请重新打开 DNS 高级设置。");
            }
            return apply(latest.withDnsSettings(settings));
        });
    }

    boolean strictDnsEnabled(Module.Status status) throws Exception { return protectionPolicy(status).strictDns; }

    State withoutBypass(Module.Status status) throws Exception {
        State saved = read();
        if (saved != null && !saved.bypassedApps().isEmpty()) return saved.withBypassedApps(Set.of());
        if (!status.profile) return null;
        byte[] installed = Module.readProfile();
        if (!Profile.hasTunBypass(installed)) return null;
        return saved == null ? installedState(installed) : saved;
    }

    void importProfile(byte[] source, String subscription) throws Exception {
        RoutingMutations.run(context, () -> {
            recoverPending();
            State target = subscription.isEmpty() ? forLocalProfile(LEGACY_LOCAL_ID) : forSubscription(subscription);
            return apply(target == null ? new State(source, Collections.emptyMap(), subscription) : target.withSource(source, subscription));
        });
    }

    State forSubscription(String address) throws Exception {
        if (address.isEmpty()) return null;
        JSONObject object = readObject();
        if (object == null) return null;
        String activeAddress = object.isNull("subscription") ? legacyAddress() : object.getString("subscription");
        if (address.equals(activeAddress)) return activeState(object);
        return inactiveProfile(object, "subscription", address);
    }

    record ProfileIndex(String activeAddress, List<LocalProfile> locals, PrivateNodesSettings privateNodes) {}

    ProfileIndex profileIndex(String legacy) throws Exception {
        JSONObject saved = readObject();
        if (saved != null) return profileIndex(saved, legacy);
        LocalProfile local = localEntry(null, true);
        return new ProfileIndex(legacy, local == null ? List.of() : List.of(local), null);
    }

    // Derive all catalog metadata from one routing revision without retaining any YAML.
    static ProfileIndex profileIndex(JSONObject saved, String legacy) throws Exception {
        String address = saved.optString("subscription", legacy);
        JSONObject applications = saved.optJSONObject("applications");
        int count = 0;
        if (applications != null) for (var names = applications.keys(); names.hasNext(); )
            if (Profile.PRIVATE_OUTLET.equals(applications.optString(names.next()))) count++;
        PrivateNodesSettings nodes = address.isEmpty() ? null : new PrivateNodesSettings(
            saved.optBoolean("privateNodesEnabled"), !saved.optString("privateNodes").isEmpty(), saved.optBoolean("privateDns"), count);
        List<LocalProfile> locals = new ArrayList<>();
        if (address.isEmpty()) locals.add(localMetadata(saved, true));
        JSONArray profiles = saved.optJSONArray(INACTIVE_PROFILES);
        if (profiles != null) for (int i = 0; i < profiles.length(); i++) {
            JSONObject entry = profiles.getJSONObject(i);
            if (entry.optString("subscription").isEmpty()) locals.add(localMetadata(entry, false));
        }
        return new ProfileIndex(address, Collections.unmodifiableList(locals), nodes);
    }

    State forLocalProfile(String id) throws Exception {
        JSONObject object = readObject();
        LocalProfile active = localEntry(object, true);
        if (active != null && active.id().equals(id)) {
            return object == null ? installedState(Module.readProfile()) : activeState(object);
        }
        if (object == null) return null;
        return inactiveProfile(object, "localId", id);
    }

    private static State inactiveProfile(JSONObject saved, String key, String id) throws Exception {
        JSONArray profiles = saved.optJSONArray(INACTIVE_PROFILES);
        int index = inactiveProfileIndex(profiles, key, id);
        if (index < 0) return null;
        JSONObject entry = profiles.getJSONObject(index);
        return decodeState(entry, entry.optInt("version", 0) < 3);
    }

    private static int inactiveProfileIndex(JSONArray profiles, String key, String id) throws Exception {
        if (profiles != null) for (int index = 0; index < profiles.length(); index++) {
            if (id.equals(profiles.getJSONObject(index).optString(key))) return index;
        }
        return -1;
    }

    SavedProfile savedProfile(String id, boolean subscription) throws Exception {
        return savedProfile(readObject(), id, subscription);
    }

    private SavedProfile savedProfile(JSONObject saved, String id, boolean subscription) throws Exception {
        String address = saved == null || saved.isNull("subscription") ? legacyAddress() : saved.getString("subscription");
        String localId = saved == null ? LEGACY_LOCAL_ID : saved.optString("localId", LEGACY_LOCAL_ID);
        boolean active = subscription ? id.equals(address) : address.isEmpty() && id.equals(localId);
        if (active) {
            if (saved != null) return new SavedProfile(activeState(saved), -1);
            return Module.status().profile ? new SavedProfile(installedState(Module.readProfile()), -1) : null;
        }
        JSONArray profiles = saved == null ? null : saved.optJSONArray(INACTIVE_PROFILES);
        int index = inactiveProfileIndex(profiles, subscription ? "subscription" : "localId", id);
        if (index < 0) return null;
        JSONObject entry = profiles.getJSONObject(index);
        return new SavedProfile(decodeState(entry, entry.optInt("version", 0) < 3), index);
    }

    private SavedProfile requireSameProfile(JSONObject saved, SavedProfile expected) throws Exception {
        State original = expected.state();
        boolean subscription = !original.subscription().isEmpty();
        SavedProfile latest = savedProfile(saved, subscription ? original.subscription() : original.localId(), subscription);
        if (latest == null || latest.active() != expected.active() || !Arrays.equals(latest.state().source(), original.source())) {
            throw new IOException("这份配置已变化，请重新打开规则列表后再编辑。");
        }
        return latest;
    }

    private ApplyMethod saveInactive(JSONObject saved, SavedProfile profile, State changed) throws Exception {
        saved.getJSONArray(INACTIVE_PROFILES).put(profile.inactiveIndex(), encodeState(changed));
        byte[] bytes = saved.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > BackupArchive.MAX_BYTES) throw new IOException("已保存的配置超过 16 MiB，请删除不再使用的配置后重试。");
        restoreSnapshot(bytes);
        return ApplyMethod.SAVED;
    }

    ApplyMethod savePrivateNodes(SavedProfile expected, String input) throws Exception {
        return RoutingMutations.run(context, () -> {
            RoutingMutations.recoverPending(context);
            String address = expected.state().subscription();
            if (address == null || address.isEmpty()) throw new IOException("请选择一份订阅。");
            JSONObject saved = readObject();
            SavedProfile latest = savedProfile(saved, address, true);
            if (latest == null || !latest.state().privateNodes().equals(expected.state().privateNodes())) {
                throw new IOException("私人节点已变化，请重新打开编辑器。");
            }
            String nodes = Profile.normalizePrivateNodes(input);
            State state = latest.state();
            if (nodes.equals(state.privateNodes())) return ApplyMethod.UNCHANGED;
            if (nodes.isEmpty() && (state.privateDns() || state.applications().containsValue(Profile.PRIVATE_OUTLET)
                || state.rules().stream().anyMatch(rule -> rule.target().equals(Profile.PRIVATE_OUTLET))
                || state.proxyDnsTarget().equals(Profile.PRIVATE_OUTLET)
                || Profile.yamlRules(state.source()).stream().anyMatch(rule -> ruleTargetsPrivateOutlet(rule)))) {
                throw new IOException("「私人出口」仍有分流规则或 DNS 设置在使用，请先为它们更换出口。");
            }
            State changed = state.withPrivateNodes(nodes);
            if (latest.active()) return apply(changed);

            Module.Status status = Module.status();
            byte[] merged = render(changed, TunSettings.DEFAULT, status);
            if (status.enabled && status.validate) Module.run(Module.Command.VALIDATE, merged);
            return saveInactive(saved, latest, changed);
        });
    }

    ApplyMethod setPrivateDns(String address, boolean enabled) throws Exception {
        return RoutingMutations.run(context, () -> {
            RoutingMutations.recoverPending(context);
            State current = read();
            if (current == null || address.isEmpty() || !address.equals(current.subscription()))
                throw new IOException("当前订阅已变化，请重新打开私人节点设置。");
            return apply(current.withPrivateDns(enabled));
        });
    }

    ApplyMethod setPrivateNodesEnabled(String address, boolean enabled) throws Exception {
        return RoutingMutations.run(context, () -> {
            RoutingMutations.recoverPending(context);
            State current = read();
            if (current == null || address.isEmpty() || !address.equals(current.subscription())) {
                throw new IOException("当前订阅已变化，请重新打开私人节点设置。");
            }
            if (current.privateNodesEnabled() == enabled) return ApplyMethod.UNCHANGED;
            State changed = current.withPrivateNodesEnabled(enabled);
            if (!current.privateNodes().isEmpty()) return apply(changed);
            save(changed);
            return ApplyMethod.SAVED;
        });
    }

    private static boolean ruleTargetsPrivateOutlet(String rule) {
        return Arrays.stream(rule.split(",")).anyMatch(part -> part.trim().equals(Profile.PRIVATE_OUTLET));
    }

    ApplyMethod saveYamlRules(SavedProfile expected, List<String> rules) throws Exception {
        return RoutingMutations.run(context, () -> {
            RoutingMutations.recoverPending(context);
            JSONObject saved = readObject();
            SavedProfile latest = requireSameProfile(saved, expected);
            byte[] source = Profile.withYamlRules(latest.state().source(), rules);
            State changed = latest.state().withSource(source, latest.state().subscription());
            if (latest.active()) return apply(changed);

            Module.Status status = Module.status();
            byte[] merged = render(changed, TunSettings.DEFAULT, status);
            if (status.enabled && status.validate) Module.run(Module.Command.VALIDATE, merged);
            return saveInactive(saved, latest, changed);
        });
    }

    ApplyMethod saveAppRouting(SavedProfile expected, Map<String, AppRouting.Choice> edits, boolean recreateTun) throws Exception {
        return saveAppRouting(expected, edits, recreateTun, false);
    }

    static final class RestartRequired extends IOException {
        RestartRequired() { super("此次切换需要重连 TUN，当前连接将短暂中断。"); }
    }

    static void requireRestartApproval(boolean reconnect, boolean reload, boolean deferred, boolean allowRestart)
            throws RestartRequired {
        if (reconnect && !reload && !deferred && !allowRestart) throw new RestartRequired();
    }

    ApplyMethod saveAppRouting(SavedProfile expected, Map<String, AppRouting.Choice> edits, boolean recreateTun,
                               boolean allowRestart) throws Exception {
        return RoutingMutations.run(context, () -> {
            RoutingMutations.recoverPending(context);
            JSONObject saved = readObject();
            SavedProfile latest = requireSameProfile(saved, expected);
            State changed = mergeAppEdits(expected, latest.state(), edits);
            if (latest.active()) return apply(changed, recreateTun, allowRestart);
            render(changed, TunSettings.DEFAULT, Module.status());
            checkExperimentalAccess(changed);
            return saveInactive(saved, latest, changed);
        });
    }

    static State mergeAppEdits(SavedProfile expected, State state, Map<String, AppRouting.Choice> edits) throws IOException {
        Map<String, String> rules = new TreeMap<>(state.applications());
        Set<String> bypassed = new TreeSet<>(state.bypassedApps());
        boolean privateOutletChecked = false;
        for (var edit : edits.entrySet()) {
            String name = edit.getKey();
            AppRouting.Choice choice = edit.getValue();
            // A foreground overlay can edit the active profile while another editor is open.
            if (expected.active() && (!Objects.equals(expected.state().applications().get(name), state.applications().get(name))
                || expected.state().bypassedApps().contains(name) != state.bypassedApps().contains(name))) {
                throw new IOException("该应用的分流已变化，请重新打开后再编辑。");
            }
            if (!privateOutletChecked && Profile.PRIVATE_OUTLET.equals(choice.target())) {
                if (!state.selectableRoutingTargets().contains(choice.target())) {
                    throw new IOException("私人出口当前不可选，请重新打开应用分流。");
                }
                privateOutletChecked = true;
            }
            rules.remove(name);
            bypassed.remove(name);
            if (choice.bypassed()) bypassed.add(name);
            else if (!choice.target().isEmpty()) rules.put(name, choice.target());
        }
        return state.withApplications(rules).withBypassedApps(bypassed);
    }

    List<LocalProfile> localProfileEntries() throws Exception {
        return profileIndex(legacyAddress()).locals();
    }

    private LocalProfile localEntry(JSONObject object, boolean active) throws Exception {
        if (object == null) {
            if (!legacyAddress().isEmpty()) return null;
            try { if (Module.status().profile) return new LocalProfile(LEGACY_LOCAL_ID, LEGACY_LOCAL_NAME, true); }
            catch (IOException unavailable) { /* The subscription catalog is also usable without Root. */ }
            return null;
        }
        String address = object.isNull("subscription") && active ? legacyAddress() : object.optString("subscription");
        return address.isEmpty() ? localMetadata(object, active) : null;
    }

    private static LocalProfile localMetadata(JSONObject object, boolean active) {
        return new LocalProfile(object.optString("localId", LEGACY_LOCAL_ID),
            object.optString("localName", LEGACY_LOCAL_NAME), active);
    }

    List<State> inactiveProfiles() throws Exception {
        return Collections.unmodifiableList(inactiveProfiles(readObject()));
    }

    void deleteLocalProfile(String id) throws Exception {
        forgetProfile("local:" + id, "请切换到其他配置，再删除当前本地配置。");
    }

    void forgetSubscription(String address) throws Exception {
        if (!address.isEmpty()) forgetProfile("subscription:" + address, "请切换到其他配置，再删除当前订阅。");
    }

    private void forgetProfile(String identity, String activeMessage) throws Exception {
        RoutingMutations.run(context, () -> {
            BackupStore.requireResolved(context);
            recoverPending();
            JSONObject saved = readObject();
            if (saved == null) return null;
            State active = activeState(saved);
            if (identity(active).equals(identity)) throw new IOException(activeMessage);
            if (identity.startsWith("subscription:")) {
                String key = SubscriptionMix.id(identity.substring("subscription:".length()));
                List<State> all = new ArrayList<>(inactiveProfiles(saved));
                all.add(active);
                for (State owner : all) for (var part : owner.mix()) if (part.id().equals(key))
                    throw new IOException(part.name()+" 正参与混用，请先在主订阅调整分流并取消勾选。");
            }
            JSONArray inactive = saved.optJSONArray(INACTIVE_PROFILES);
            JSONArray remaining = withoutProfile(inactive, identity);
            if (inactive == null || remaining.length() == inactive.length()) return null;
            restoreSnapshot(encodeProfiles(active, remaining, tunSettings(saved)));
            return null;
        });
    }

    void clearInactiveBypass() throws Exception {
        RoutingMutations.run(context, () -> {
            JSONObject saved = readObject();
            JSONArray profiles = saved == null ? null : saved.optJSONArray(INACTIVE_PROFILES);
            if (profiles == null) return null;
            BackupStore.requireResolved(context);
            if (recoverPending()) {
                saved = readObject();
                profiles = saved == null ? null : saved.optJSONArray(INACTIVE_PROFILES);
            }
            boolean changed = false;
            if (profiles != null) for (int index = 0; index < profiles.length(); index++) {
                JSONObject profile = profiles.getJSONObject(index);
                JSONArray bypass = profile.optJSONArray("bypassedApps");
                if (bypass == null || bypass.length() == 0) continue;
                profile.put("bypassedApps", new JSONArray());
                changed = true;
            }
            if (changed) restoreSnapshot(saved.toString().getBytes(StandardCharsets.UTF_8));
            return null;
        });
    }

    boolean repairDns() throws Exception {
        return RoutingMutations.run(context, () -> {
            BackupStore.requireResolved(context);
            recoverPending();
            byte[] installed = Module.readProfile();
            byte[] repaired = Profile.repairDns(installed);
            if (installed == repaired) return false;
            State saved = read();
            if (saved != null && !saved.proxyDnsTarget().isEmpty()) {
                throw new Profile.ProxyDnsConflict("当前配置与已保存的 DNS 出口不一致。请在「DNS 查询出口」核对并重新应用。");
            }
            apply(repaired, null, false, null, null);
            return true;
        });
    }

    String savedSubscription(String legacyAddress) throws Exception {
        JSONObject object = readObject();
        return object == null ? legacyAddress : object.optString("subscription", legacyAddress);
    }

    private String legacyAddress() {
        return context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).getString("subscription", "");
    }

    // Local snapshot only. Unlike load(), never falls back to a Root request.
    State read() throws Exception {
        JSONObject object = readObject();
        State current = object == null ? null : activeState(object);
        if (current != null && !current.mix().isEmpty())
            SubscriptionMix.catalog(new SubscriptionCatalog(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE), this).load("",current.subscription()));
        else SubscriptionMix.publish(List.of());
        return current;
    }

    private State activeState(JSONObject object) throws Exception {
        State state = decodeState(object, object.getInt("version") < 3);
        return identify(state, state.subscription() == null ? legacyAddress() : "");
    }

    private State installedState(byte[] installed) throws IOException {
        return identify(new State(Profile.normalize(installed), Collections.emptyMap()), legacyAddress());
    }

    private static State identify(State state, String fallbackSubscription) throws IOException {
        String address = state.subscription() == null ? fallbackSubscription : state.subscription();
        if (!address.isEmpty()) {
            if (state.localId() != null || state.localName() != null) throw new IOException("配置标识无效。");
            return state.subscription() != null ? state : state.withSource(state.source(), address);
        }
        String id = state.localId();
        String name = state.localName();
        if (id == null && name == null) {
            return new State(state.source(), state.applications(), "", state.rules(), state.bypassedApps(),
                LEGACY_LOCAL_ID, LEGACY_LOCAL_NAME, state.proxyDnsTarget()).withDnsSettings(state.dnsSettings());
        }
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}") || name == null || name.trim().isEmpty() || name.length() > 128) {
            throw new IOException("本地配置名称或标识无效。");
        }
        return state.subscription() != null ? state : state.withSource(state.source(), "");
    }

    private static String identity(State state) {
        return state.subscription().isEmpty() ? "local:" + state.localId() : "subscription:" + state.subscription();
    }

    private static List<State> inactiveProfiles(JSONObject object) throws Exception {
        List<State> result = new ArrayList<>();
        JSONArray profiles = object == null ? null : object.optJSONArray(INACTIVE_PROFILES);
        if (profiles != null) for (int index = 0; index < profiles.length(); index++) {
            JSONObject entry = profiles.getJSONObject(index);
            result.add(identify(decodeState(entry, entry.optInt("version", 0) < 3), ""));
        }
        return result;
    }

    private static JSONArray withoutProfile(JSONArray inactive, String identity) throws Exception {
        JSONArray result = new JSONArray();
        if (inactive != null) for (int index = 0; index < inactive.length(); index++) {
            JSONObject entry = inactive.getJSONObject(index);
            String address = entry.getString("subscription");
            String key = address.isEmpty() ? "local:" + entry.getString("localId") : "subscription:" + address;
            if (!key.equals(identity)) result.put(entry);
        }
        return result;
    }

    private static JSONArray switchingTo(State next, State current, JSONObject saved) throws Exception {
        String target = identity(next);
        JSONArray inactive = withoutProfile(saved == null ? null : saved.optJSONArray(INACTIVE_PROFILES), target);
        if (current != null && !identity(current).equals(target)) inactive.put(encodeState(current));
        return inactive;
    }

    private static JSONArray encodeInactiveProfiles(State active, List<State> inactive) throws Exception {
        Set<String> seen = new HashSet<>();
        seen.add(identity(active));
        JSONArray result = new JSONArray();
        for (State state : inactive) {
            State profile = identify(state, "");
            if (!seen.add(identity(profile))) throw new IOException("保存的配置包含重复项。");
            result.put(encodeState(profile));
        }
        return result;
    }

    private static byte[] encodeProfiles(State active, JSONArray inactive, TunSettings tun) throws Exception {
        JSONObject object = encodeState(active);
        if (inactive.length() > 0) object.put(INACTIVE_PROFILES, inactive);
        if (!tun.equals(TunSettings.DEFAULT)) {
            object.put(TUN_SETTINGS, new JSONObject().put("stack", tun.stack()).put("mtu", tun.mtu()));
        }
        byte[] bytes = object.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > BackupArchive.MAX_BYTES) {
            throw new IOException("已保存的配置超过 16 MiB，请删除不再使用的配置后重试。");
        }
        return bytes;
    }

    static State decodeState(JSONObject object) throws Exception {
        return decodeState(object, true);
    }

    private static State decodeState(JSONObject object, boolean normalizeSource) throws Exception {
        int version = object.getInt("version");
        if (version < 1 || version > 3) throw new IOException("应用分流设置版本不受支持。");
        JSONObject rules = object.getJSONObject("applications");
        Map<String, String> applications = new TreeMap<>();
        for (Iterator<String> keys = rules.keys(); keys.hasNext();) {
            String name = keys.next();
            applications.put(name, rules.getString(name));
        }
        Set<String> bypassed = version < 3 ? Collections.emptySet() : TunBypass.parse(object.getJSONArray("bypassedApps"));
        TunBypass.validate(bypassed, applications);
        Object proxyDns = object.opt("proxyDnsTarget");
        if (proxyDns != null && !(proxyDns instanceof String)) throw new IOException("DNS 查询出口无效。");
        Object nodes = object.opt("privateNodes");
        if (nodes != null && !(nodes instanceof String)) throw new IOException("私人节点设置无效。");
        Object nodesEnabled = object.opt("privateNodesEnabled");
        if (nodesEnabled != null && !(nodesEnabled instanceof Boolean)) throw new IOException("私人节点开关无效。");
        byte[] rawSource = object.getString("source").getBytes(StandardCharsets.UTF_8);
        byte[] source = normalizeSource ? Profile.normalize(rawSource) : rawSource;
        return new State(source, applications,
            object.optString("subscription", null), PersonalRules.parse(version == 1 ? null : object.getJSONArray("personalRules")),
            bypassed, object.optString("localId", null), object.optString("localName", null), proxyDns == null ? "" : (String) proxyDns,
            nodes == null ? "" : (String) nodes, Boolean.TRUE.equals(nodesEnabled),
            DnsSettings.decode(object.has("dnsSettings") ? object.getJSONObject("dnsSettings") : null), SubscriptionMix.read(object), Boolean.TRUE.equals(object.opt("privateDns")));
    }

    private JSONObject readObject() throws Exception {
        InputStream input;
        try { input = file.openRead(); }
        catch (FileNotFoundException missing) { return null; }
        try (input) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > BackupArchive.MAX_BYTES) throw new IOException("应用分流设置过大。");
                bytes.write(buffer, 0, count);
            }
            JSONObject object = new JSONObject(bytes.toString(StandardCharsets.UTF_8.name()));
            if (object.getInt("version") < 1 || object.getInt("version") > 3) throw new IOException("应用分流设置版本不受支持。");
            return object;
        }
    }

    static JSONObject encodeState(State state) throws Exception {
        JSONObject object = new JSONObject();
        TunBypass.validate(state.bypassedApps(), state.applications());
        object.put("version", 3);
        object.put("bypassedApps", new JSONArray(state.bypassedApps()));
        object.put("personalRules", PersonalRules.json(state.rules()));
        SubscriptionMix.write(object, state.mix());
        object.put("source", new String(state.source(), StandardCharsets.UTF_8));
        object.put("applications", new JSONObject(state.applications()));
        object.put("subscription", state.subscription());
        object.put("localId", state.localId());
        object.put("localName", state.localName());
        if (!state.proxyDnsTarget().isEmpty()) object.put("proxyDnsTarget", state.proxyDnsTarget());
        if (!state.privateNodes().isEmpty()) object.put("privateNodes", state.privateNodes());
        if (state.privateDns()) object.put("privateDns", true);
        if (state.privateNodesEnabled()) object.put("privateNodesEnabled", true);
        if (!state.dnsSettings().equals(DnsSettings.DEFAULT)) object.put("dnsSettings", state.dnsSettings().json());
        return object;
    }

    private void save(State state) throws Exception {
        JSONObject object = readObject();
        State active = object == null ? null : activeState(object);
        State next = identify(state, active == null ? "" : active.subscription());
        restoreSnapshot(encodeProfiles(next, switchingTo(next, active, object), tunSettings(object)));
    }

    static final class RecoveryPending extends IOException {
        final boolean conflict;
        RecoveryPending(String message, boolean conflict, Throwable cause) {
            super(message, cause);
            this.conflict = conflict;
        }
    }

    boolean recoverPending() throws Exception {
        return RoutingMutations.run(context, () -> {
            try {
                ProfileApplyJournal.Pending pending = journal.read();
                if (pending == null) return false;
                switch (resolution(pending)) {
                    case COMMIT -> restoreSnapshot(pending.newRouting());
                    case STOP_REQUIRED -> throw new RecoveryPending(
                        "上次分流应用中断。请先停止 TUN，再重新检测环境。", false, null);
                    case CONFLICT -> throw new RecoveryPending(
                        "上次分流应用中断，检测到配置已被其他操作修改。现有配置已保留。", true, null);
                    case CLEAR -> { }
                }
                journal.clear();
                return true;
            } catch (RecoveryPending pending) {
                throw pending;
            } catch (Exception error) {
                throw new RecoveryPending("暂时无法核对上次配置变更，请稍后重新检测环境。", false, error);
            }
        });
    }

    boolean discardConflictedPending() throws Exception {
        return RoutingMutations.run(context, () -> {
            ProfileApplyJournal.Pending pending = journal.read();
            if (pending == null) return false;
            if (resolution(pending) != ProfileApplyJournal.Resolution.CONFLICT) return recoverPending();
            journal.clear();
            changed();
            return true;
        });
    }

    private ProfileApplyJournal.Resolution resolution(ProfileApplyJournal.Pending pending) throws Exception {
        return pending.resolve(LiveProfile.recoveryState(pending.liveToken()), snapshot());
    }

    byte[] snapshot() throws Exception {
        try (InputStream input = file.openRead()) { return BackupArchive.read(input); }
        catch (FileNotFoundException missing) {
            if (file.getBaseFile().exists()) throw missing;
            return null;
        }
    }

    void restoreSnapshot(byte[] bytes) throws Exception {
        if (bytes == null) {
            file.delete();
            if (snapshot() != null) throw new IOException("无法还原空的应用分流设置。");
            changed();
            return;
        }
        if (bytes.length > BackupArchive.MAX_BYTES) throw new IOException("应用分流设置过大。");
        FileOutputStream output = file.startWrite();
        try {
            output.write(bytes);
            output.getFD().sync();
        } catch (Exception error) {
            file.failWrite(output);
            throw error;
        }
        file.finishWrite(output);
        if (!Arrays.equals(bytes, snapshot())) throw new IOException("应用分流设置未成功写入。");
        changed();
    }

    enum ApplyMethod { UNCHANGED, SAVED, RELOADED, RESTARTED }

    ApplyMethod apply(State state) throws Exception {
        return apply(state, false);
    }

    ApplyMethod apply(State state, boolean recreateTun) throws Exception {
        return apply(state, recreateTun, true);
    }

    private ApplyMethod apply(State state, boolean recreateTun, boolean allowRestart) throws Exception {
        return RoutingMutations.run(context, () -> {
            BackupStore.requireResolved(context);
            recoverPending();
            return apply(null, state, recreateTun, null, null, null, allowRestart);
        });
    }

    void applyBackup(State state, List<State> inactive) throws Exception {
        apply(null, state, false, inactive, null);
    }

    static byte[] render(State state) throws IOException {
        return render(state, TunSettings.DEFAULT);
    }

    static byte[] render(State state, TunSettings tun) throws IOException {
        // Portable archive checks must still accept settings from another module.
        return Profile.renderState(state, tun, Profile.DnsBackend.MIHOMO);
    }

    static byte[] render(State state, TunSettings tun, Module.Status installed) throws IOException {
        if (!state.mix().isEmpty() && (installed.dnsBackend()!=Profile.DnsBackend.RUST
                || installed.functionalRevision()<45 || !installed.mixed))
            throw new IOException("混用需要正式 Rust 运行组件修订 45 或更高，请在「内核与模块」检查运行组件。");
        if (state.privateDns() && !installed.supportsPrivateDns())
            throw new IOException("当前运行组件不支持按应用 DNS，请在「内核与模块」更新运行组件。");
        return Profile.renderState(state, tun, installed.dnsBackend());
    }

    /** An independent copy. Rules by app only match the phone's own traffic. */
    static byte[] renderShare(State state, Module.Status installed) throws IOException {
        State clients = state.withApplications(Map.of()).withBypassedApps(Set.of()).withPrivateDns(false);
        return Profile.forShare(render(clients, TunSettings.DEFAULT, installed));
    }

    // Repair only an exact App-generated profile. Never overwrite edits made outside the App.
    static boolean needsDnsMigration(State saved, TunSettings tun, Module.Status status, byte[] installed) throws IOException {
        if (saved == null || saved.proxyDnsTarget().isEmpty()) return false;
        if (Arrays.equals(installed, render(saved, tun, status))) return false;
        for (Profile.DnsBackend other : Profile.DnsBackend.values()) {
            if (other == status.dnsBackend()) continue;
            try {
                if (Arrays.equals(installed, Profile.renderState(saved, tun, other))) return true;
            } catch (IOException incompatible) {
                // A profile valid on this module need not render on every other backend.
            }
        }
        throw new Profile.ProxyDnsConflict("已安装的配置与保存的 DNS 出口不一致。请在「DNS 查询出口」核对并重新应用，避免查询意外直连。");
    }

    boolean reconcileDns(Module.Status status) throws Exception {
        if (!status.enabled || !status.profile) return false;
        JSONObject object = readObject();
        if (object == null) return false;
        State saved = activeState(object);
        if (status.runtime.rustStandalone()) RustCompatibility.checkOverrides(saved);
        if (saved.proxyDnsTarget().isEmpty() || !needsDnsMigration(saved, tunSettings(object), status, Module.readProfile())) return false;
        if (status.phase() != Module.Phase.STOPPED) return true;
        apply(saved);
        return false;
    }

    static void checkHotspot(Module.Status status) throws Exception {
        status.checkHotspot(false);
        if (status.protection) status.checkHotspot(protectionPolicy(status).enabled());
    }

    void checkExperimentalAccess(State state) throws Exception {
        ExperimentalFeatures.checkBypass(ExperimentalFeatures.enabled(context), state.bypassedApps());
    }

    private static ProtectionPolicy protectionPolicy(Module.Status status) throws Exception {
        if (!status.requiresProtectionCheck()) return new ProtectionPolicy();
        return ProtectionPolicy.parse(new JSONObject(Module.readProtectionPolicy(status)).getJSONObject("policy"));
    }

    List<String> missingProtectionTargets(Module.Status status, byte[] source) throws Exception {
        return missingProtectionTargets(protectionPolicy(status), source);
    }

    private static List<String> missingProtectionTargets(ProtectionPolicy protection, byte[] source) throws IOException {
        if (!protection.enabled()) return List.of();
        Set<String> targets = new HashSet<>(Profile.routingTargets(source));
        Set<String> missing = new TreeSet<>();
        for (ProtectionPolicy.App app : protection.apps) {
            if (!targets.contains(app.target()) || !ProtectionPolicy.safeTarget(app.target())) missing.add(app.target());
        }
        if (protection.strictDns && (!targets.contains(protection.dnsProxy) || !ProtectionPolicy.safeTarget(protection.dnsProxy))) {
            missing.add(protection.dnsProxy);
        }
        return List.copyOf(missing);
    }

    private ApplyMethod apply(byte[] generated, State state, boolean recreateTun, List<State> backupProfiles,
                              TunChange tunChange) throws Exception {
        return apply(generated,state,recreateTun,backupProfiles,tunChange,null,true);
    }

    void updateAuxiliary(String address, byte[] source, int generation) throws Exception {
        RoutingMutations.run(context, () -> {
            BackupStore.requireResolved(context);
            recoverPending();
            if (generation != generation(context)) throw new IOException("下载期间配置已改变，请重试。");
            State current = read();
            if (current == null || address.equals(current.subscription())) throw new IOException("主订阅已改变。");
            State prior = forSubscription(address);
            State changed = prior == null ? new State(source, Map.of(), address) : prior.withSource(source,address);
            render(changed);
            List<State> inactive = new ArrayList<>(inactiveProfiles());
            inactive.removeIf(item -> address.equals(item.subscription()));
            inactive.add(changed);
            State next = refreshParts(current, inactive);
            if (next == current) {
                restoreSnapshot(encodeProfiles(current,encodeInactiveProfiles(current,inactive),tunSettings(readObject())));
                return null;
            }
            return apply(null,next,false,null,null,inactive,true);
        });
    }

    static State refreshParts(State owner, List<State> profiles) throws IOException {
        if (owner.mix().isEmpty()) return owner;
        List<SubscriptionMix.Part> parts = new ArrayList<>();
        boolean changed = false;
        for (var part : owner.mix()) {
            State latest = profiles.stream().filter(p -> p.subscription()!=null && !p.subscription().isEmpty()
                && SubscriptionMix.id(p.subscription()).equals(part.id())).findFirst()
                .orElseThrow(() -> new IOException("混用来源已失效「"+part.name()+"」，请检查分流。"));
            if (Arrays.equals(part.source(),latest.source())) parts.add(part);
            else {
                parts.add(new SubscriptionMix.Part(part.id(),part.name(),latest.source()));
                changed = true;
            }
        }
        return changed ? owner.withMix(parts) : owner;
    }

    private ApplyMethod apply(byte[] generated, State state, boolean recreateTun, List<State> backupProfiles,
                              TunChange tunChange, List<State> replacements, boolean allowRestart) throws Exception {
        boolean restoringBackup = backupProfiles != null;
        Module.Status before = Module.status();
        if (restoringBackup && before.phase() != Module.Phase.STOPPED) throw new IOException("请先停止 TUN。");
        TunSettings newTun = tunChange == null ? null : tunChange.settings();
        if (newTun != null && !TunSettings.stacksFor(before).contains(newTun.stack())) {
            throw new IOException("当前模块仅支持 mips 协议栈，请重新打开 TUN 高级设置。");
        }
        if (newTun != null && before.active() && !before.running()) {
            throw new IOException("请等待 TUN 就绪，或停止后再保存设置。");
        }
        if (tunChange != null && before.running() && !tunChange.reconnectAllowed() && !tunChange.nextStart()) {
            throw new IOException("TUN 已启动，请重新打开设置并确认重连。");
        }
        byte[] previous = before.profile ? Module.readProfile() : null;
        JSONObject object = state == null ? null : readObject();
        TunSettings oldTun = tunSettings(object);
        boolean deferred = tunChange != null && tunChange.nextStart() && before.running();
        if (newTun != null && !newTun.stack().equals(oldTun.stack())
            && !newTun.stack().equals(TunSettings.DEFAULT.stack()) && !before.running()) {
            throw new IOException("请先启动 TUN，再试用其他协议栈，以便验证并在失败时恢复。");
        }
        if (deferred && (!before.validate || previous == null)) throw new IOException("模块暂不支持运行中保存待生效的 TUN 设置。");
        if (deferred && !newTun.stack().equals(TunSettings.DEFAULT.stack())
            && !newTun.stack().equals(Controller.tunSettings().stack())) {
            throw new IOException("首次切换到其他协议栈时，请选择「保存并重连」，以便立即验证。");
        }
        TunSettings effectiveTun = newTun == null ? oldTun : newTun;
        if (state != null && !state.mix().isEmpty()) {
            List<State> sources = new ArrayList<>(restoringBackup ? backupProfiles :
                replacements != null ? replacements : inactiveProfiles(object));
            if (!restoringBackup && object != null) sources.add(activeState(object));
            state = refreshParts(state,sources);
        }
        byte[] merged = state == null ? generated : render(state, effectiveTun, before);
        if (state != null && state.privateDns()) {
            if (android.os.Build.VERSION.SDK_INT < 31 || android.os.Process.myUid() >= 100000)
                throw new IOException("系统 DNS 隔离仅支持 Android 12 以上的主用户。");
            if ("hostname".equals(android.provider.Settings.Global.getString(context.getContentResolver(), "private_dns_mode")))
                throw new IOException("Android 已指定私人 DNS 服务器，无法同时启用私人出口 DNS。");
            var manager = context.getSystemService(android.net.ConnectivityManager.class);
            if (manager != null) for (var net : manager.getAllNetworks()) {
                var caps = manager.getNetworkCapabilities(net);
                if (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN))
                    throw new IOException("当前 VPN 可能与按应用 DNS 网络冲突，请先检查 VPN 设置。");
            }
        }
        if (state != null && state.privateDns() && before.requiresProtectionCheck() && protectionPolicy(before).strictDns)
            throw new IOException("整机严格 DNS 已开启，不能同时使用私人出口 DNS。");
        if (state != null) checkExperimentalAccess(state);
        State saved = object == null ? null : activeState(object);
        State current = saved;
        if (state != null && current == null && previous != null) {
            try { current = installedState(previous); }
            catch (IOException invalid) { /* A malformed legacy config can still be replaced. */ }
        }
        if (state != null) {
            state = identify(state, current == null ? "" : current.subscription());
            boolean profileChanged = current == null || !identity(current).equals(identity(state))
                || !current.mix().equals(state.mix()) || !Arrays.equals(current.source(), state.source()) || !current.privateNodes().equals(state.privateNodes());
            if (!state.bypassedApps().isEmpty() || before.requiresProtectionCheck() && profileChanged) {
                ProtectionPolicy protection = protectionPolicy(before);
                if (profileChanged) {
                    List<String> missing = missingProtectionTargets(protection, merged);
                    if (!missing.isEmpty()) throw new IOException("新配置缺少防泄漏保护需要的代理组「"
                        + String.join("」、「", missing) + "」。请重新预览配置并选择可用的保护出口。");
                }
                if (!state.bypassedApps().isEmpty()) TunBypass.checkCurrent(context, state.bypassedApps(), protection);
            }
        }
        boolean unchanged = !recreateTun && before.enabled && Arrays.equals(merged, previous);
        if (unchanged) {
            if (state == null) return ApplyMethod.UNCHANGED;
            if (!restoringBackup && replacements == null && current == saved) {
                save(state);
                return ApplyMethod.UNCHANGED;
            }
        }
        byte[] nextRouting = state == null ? null : encodeProfiles(state, restoringBackup ? encodeInactiveProfiles(state, backupProfiles)
            : replacements != null ? encodeInactiveProfiles(state,replacements) : switchingTo(state, current, object), effectiveTun);
        if (unchanged) {
            restoreSnapshot(nextRouting);
            return ApplyMethod.UNCHANGED;
        }
        boolean reconnect = before.installed() && !before.state.equals("stopped");
        List<Controller.Group> selections = !deferred && before.state.equals("running") && before.control
            ? Controller.groups().values() : Collections.emptyList();
        boolean switching = saved != null && state != null && !identity(saved).equals(identity(state));
        List<Controller.Group> nextSelections = switching ? new ArrayList<>() : new ArrayList<>(selections);
        if (state != null && (switching || !state.mix().isEmpty())) {
            var remembered = SelectorMemory.selections(SelectorMemory.parse(SelectionProvider.choices(context)),state);
            Set<String> live = new HashSet<>();
            for (var group : nextSelections) live.add(group.name());
            for (var group : remembered) if (!live.contains(group.name())) nextSelections.add(group);
        }
        boolean reload = canReload(before, saved, state, previous, recreateTun, oldTun);
        // A failed restart here would leave TUN down until reboot. Hot reload keeps the session.
        // Refuse before asking the user to approve a restart.
        if (reconnect && !reload && !deferred) before.requireRestartable();
        requireRestartApproval(reconnect, reload, deferred, allowRestart);
        ProfileApplyJournal.Pending pending = state == null || restoringBackup ? null : new ProfileApplyJournal.Pending(
            ProfileApplyJournal.digest(previous), ProfileApplyJournal.digest(merged), ProfileApplyJournal.digest(snapshot()),
            nextRouting, java.util.UUID.randomUUID().toString().replace("-", ""));
        try {
            if (pending != null) {
                journal.write(pending);
                LiveProfile.authorize(pending.liveToken());
            }
            ApplyMethod method;
            if (deferred) {
                Module.run(Module.Command.VALIDATE, merged);
                LiveProfile.stageForNextStart(merged, previous, pending.liveToken());
                restoreSnapshot(pending.newRouting());
                method = ApplyMethod.SAVED;
            } else {
                method = applyPrepared(before, nextRouting, merged, previous, reconnect, selections, nextSelections, reload, pending, newTun, oldTun);
            }
            if (pending != null) journal.clear();
            if (!reconnect && !nextSelections.isEmpty())
                SelectionProvider.pending(context);
            return method;
        } catch (Exception error) {
            if (pending != null) {
                try {
                    if (error instanceof LiveProfile.UnchangedFailure || error instanceof Module.ProfileUnchanged) journal.clear();
                    else recoverPending();
                } catch (Exception unresolved) { error.addSuppressed(unresolved); }
            }
            throw error;
        }
    }

    private static void checkResolverNetwork(byte[] merged) throws Exception {
        if (!new String(merged, StandardCharsets.UTF_8).contains("minclash-private-apps:")) return;
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            var split = Module.status().split;
            if (split == null || !split.privateDns()) break;
            if (split.resolverState().matches("ready [0-9]+")) return;
            if (split.resolverState().startsWith("error ")) throw new IOException(split.resolverSummary());
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new IOException("未能确认独立 DNS 网络已启动，本次配置无法应用。");
    }

    private ApplyMethod applyPrepared(Module.Status before, byte[] nextRouting, byte[] merged, byte[] previous, boolean reconnect,
                                      List<Controller.Group> selections, List<Controller.Group> nextSelections, boolean reload, ProfileApplyJournal.Pending pending,
                                      TunSettings verifyTun, TunSettings savedTun) throws Exception {
        String token = pending == null ? "" : pending.liveToken();
        if (reload) {
            JSONObject runtime = Controller.runtimeSettings();
            byte[] live = Profile.forLiveReload(keepRuntimeTun(merged, runtime, savedTun),
                runtime.getString("mode").toLowerCase(java.util.Locale.ROOT),
                runtime.optString("find-process-mode").equalsIgnoreCase("always"));
            byte[] packet = LiveProfile.packet(merged, live, previous, token);
            applyLive(new LiveChange() {
                public void reload() throws Exception { LiveProfile.apply(packet); }
                public void verify() throws Exception {
                    if (!Module.status().running()) throw new IOException("TUN 未就绪。");
                    Controller.mode();
                    checkResolverNetwork(merged);
                }
                public void commit() throws Exception { restoreSnapshot(pending.newRouting()); }
                public void restoreSelections() throws Exception { Controller.restoreSelections(nextSelections); }
                public void rollback() throws Exception {
                    requireSafeRollback(pending);
                    before.requireRestartable();
                    Module.run(Module.Command.STOP, null);
                    Module.run(Module.Command.IMPORT, previous);
                    restart(before.control);
                    Controller.restoreSelections(selections);
                }
            });
            return ApplyMethod.RELOADED;
        }
        boolean staged = reconnect && before.replaceProfile && previous != null;
        if (!staged) {
            if (reconnect && before.validate) Module.run(Module.Command.VALIDATE, merged);
            if (reconnect) profileCommand(Module.Command.STOP, null, token);
        }
        boolean imported = false;
        try {
            if (staged) profileCommand(Module.Command.REPLACE_PROFILE, Module.replacementPacket(merged, previous), token);
            else profileCommand(Module.Command.IMPORT, merged, token);
            imported = true;
            if (reconnect) {
                restart(before.control);
                checkResolverNetwork(merged);
                if (verifyTun != null && !verifyTun.equals(Controller.tunSettings())) {
                    throw new IOException("内核报告的协议栈或 MTU 与所选值不一致。");
                }
            }
            if (pending != null) restoreSnapshot(pending.newRouting());
            else if (nextRouting != null) restoreSnapshot(nextRouting);
        } catch (Exception error) {
            if (staged && !imported) {
                if (error instanceof Module.ProfileFailure || error instanceof Module.ProfileUnchanged) throw error;
                // A lost Root reply can leave the candidate committed or the original
                // config stopped. A preflight failure with TUN still running needs no rollback.
                if (pending != null) requireSafeRollback(pending);
                Module.Status current = Module.status();
                byte[] installed = current.profile ? Module.readProfile() : null;
                imported = Arrays.equals(installed, merged);
                if (!imported && (!Arrays.equals(installed, previous) || current.active())) throw error;
            }
            try {
                if ((imported || reconnect) && pending != null) requireSafeRollback(pending);
                if (imported && reconnect) Module.run(Module.Command.STOP, null);
                if (imported && previous != null) Module.run(Module.Command.IMPORT, previous);
                if (reconnect && previous != null) {
                    restart(before.control);
                    Controller.restoreSelections(selections);
                }
            } catch (Exception recovery) {
                throw new IOException("应用配置失败，恢复也未完成，请检查内核日志。\n" + error.getMessage()
                    + "\n" + recovery.getMessage(), error);
            }
            if (imported && reconnect && previous != null) {
                throw new IOException("应用新配置失败，已恢复原配置和连接。\n" + error.getMessage(), error);
            }
            throw error;
        }
        if (reconnect) {
            try { Controller.restoreSelections(nextSelections); }
            catch (Exception error) {
                throw new SelectionRestoreFailure(error, ApplyMethod.RESTARTED);
            }
        }
        return reconnect ? ApplyMethod.RESTARTED : ApplyMethod.SAVED;
    }

    static byte[] keepRuntimeTun(byte[] merged, JSONObject runtime, TunSettings savedTun) throws IOException {
        if (runtime.optJSONObject("tun") == null && savedTun.equals(TunSettings.DEFAULT)) return merged;
        TunSettings liveTun = Controller.tunSettings(runtime);
        return liveTun.equals(savedTun) ? merged : Profile.withTunSettings(merged, liveTun);
    }

    private static void profileCommand(Module.Command command, byte[] payload, String token) throws Exception {
        if (token.isEmpty()) Module.run(command, payload);
        else LiveProfile.cold(command, payload, token);
    }

    private static void requireSafeRollback(ProfileApplyJournal.Pending pending) throws Exception {
        String installed = LiveProfile.recoveryState(pending.liveToken()).profile();
        if (!installed.equals(pending.oldProfile()) && !installed.equals(pending.newProfile())) {
            throw new RecoveryPending("模块配置已变化，保留当前配置。", true, null);
        }
    }

    static boolean canReload(Module.Status status, State saved, State changed, byte[] installed) throws Exception {
        return canReload(status, saved, changed, installed, false);
    }

    static boolean canReload(Module.Status status, State saved, State changed, byte[] installed, boolean recreateTun) throws Exception {
        return canReload(status, saved, changed, installed, recreateTun, TunSettings.DEFAULT);
    }

    private static boolean canReload(Module.Status status, State saved, State changed, byte[] installed, boolean recreateTun,
                                     TunSettings tun) throws Exception {
        return !recreateTun && status.running() && status.control && status.validate && status.runtime.reported()
            && saved != null && changed != null && installed != null
            && saved.bypassedApps().equals(changed.bypassedApps())
            && saved.proxyDnsTarget().equals(changed.proxyDnsTarget())
            && saved.dnsSettings().equals(changed.dnsSettings())
            && saved.privateDns() == changed.privateDns() && saved.privateNodes().equals(changed.privateNodes()) && saved.privateNodesEnabled() == changed.privateNodesEnabled()
            && Objects.equals(saved.subscription(), changed.subscription()) && Objects.equals(saved.localId(), changed.localId())
            && Arrays.equals(saved.source(), changed.source())
            && Arrays.equals(installed, render(saved, tun, status));
    }

    interface LiveChange {
        void reload() throws Exception;
        void verify() throws Exception;
        void commit() throws Exception;
        void restoreSelections() throws Exception;
        void rollback() throws Exception;
    }

    static void applyLive(LiveChange change) throws Exception {
        Exception selectionError = null;
        try {
            change.reload();
            change.verify();
            try { change.restoreSelections(); }
            catch (Exception error) { selectionError = error; }
            change.commit();
        } catch (LiveProfile.UnchangedFailure unchanged) {
            throw unchanged;
        } catch (Exception error) {
            try { change.rollback(); }
            catch (Exception recovery) {
                throw new IOException("快速应用失败，恢复也未完成，请检查 TUN 状态与内核日志。", recovery);
            }
            throw new IOException("快速应用失败，已恢复原配置和连接。", error);
        }
        if (selectionError != null) throw new SelectionRestoreFailure(selectionError, ApplyMethod.RELOADED);
    }

    static void reconnect(Module.Status before) throws Exception {
        before.requireRestartable();
        List<Controller.Group> selections = before.control ? Controller.groups().values() : Collections.emptyList();
        Module.run(Module.Command.STOP, null);
        restart(before.control);
        Controller.restoreSelections(selections);
    }

    static void restart(boolean control) throws Exception {
        Module.run(Module.Command.START, null);
        long deadline = SystemClock.elapsedRealtime() + 45_000;
        Exception last = null;
        do {
            Module.Status current = Module.status();
            if (current.running()) {
                if (!control) return;
                try {
                    Controller.mode();
                    return;
                } catch (Exception error) {
                    last = error;
                }
            } else if (current.state.equals("retrying") || current.state.equals("stopped")
                || current.state.equals("orphaned") || !current.enabled) {
                break;
            }
            Thread.sleep(300);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new IOException("TUN 或内核控制接口未就绪。", last);
    }
}
