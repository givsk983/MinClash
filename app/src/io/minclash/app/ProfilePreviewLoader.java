package io.minclash.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

/** Builds previews off the UI thread without retaining the Activity across configuration changes. */
final class ProfilePreviewLoader {
    private ProfilePreviewLoader() {}

    static BackgroundWork.ProfilePreview subscription(Context context, SharedPreferences prefs,
            SubscriptionCatalog.Entry entry, boolean adding, boolean preferSaved, DownloadRequest request) throws Exception {
        try (request) {
            if (preferSaved) {
                BackgroundWork.ProfilePreview saved = RoutingStore.WORKER.submit(() -> RoutingMutations.run(context, () -> {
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
                    return buildProfilePreview(context, routing, entry, target.source(), false, target, target,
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
                return RoutingStore.WORKER.submit(() -> RoutingMutations.run(context, () -> {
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
                    BackgroundWork.ProfilePreview preview = buildProfilePreview(context, routing, named, downloaded.source(), adding, target, target, "");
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
                        : cause instanceof RustCompatibility.Conflict conflict ? conflict.getMessage()
                        : "无法生成配置预览，请检查订阅与当前配置";
                    SubscriptionUpdateStatus.complete(prefs, entry.address(), attempt, reason);
                }
                throw cause;
            }
        }
    }

    static byte[] readLocal(Context context, Uri uri) throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("无法打开所选文件。");
            return Profile.readLimited(input);
        }
    }

    static BackgroundWork.ProfilePreview local(Context context, Uri uri, String profileId) throws Exception {
        byte[] source = uri == null ? null : readLocal(context, uri);
        String fileName = profileId == null ? localFileName(context, uri) : "";
        return RoutingStore.WORKER.submit(() -> RoutingMutations.run(context, () -> {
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
            return buildProfilePreview(context, routing, new SubscriptionCatalog.Entry(rules.localName(), ""), yaml, target == null, target, rules, adjustment);
        })).get();
    }

    private static BackgroundWork.ProfilePreview buildProfilePreview(Context context, RoutingStore routing, SubscriptionCatalog.Entry entry,
            byte[] source, boolean adding, RoutingStore.State target, RoutingStore.State rules, String yamlAdjustment) throws Exception {
        return buildProfilePreview(context, routing, entry, source, adding, target, rules, yamlAdjustment, false);
    }

    private static BackgroundWork.ProfilePreview buildProfilePreview(Context context, RoutingStore routing, SubscriptionCatalog.Entry entry,
            byte[] source, boolean adding, RoutingStore.State target, RoutingStore.State rules,
            String profileNotice, boolean cachedSubscription) throws Exception {
        Module.Status current = Module.status();
        RoutingStore.State active = routing.loadIfAvailable(current);
        List<Controller.Group> selections = current.running() ? null : Collections.emptyList();
        if (current.running() && current.control) {
            try { selections = Controller.groups().values(); }
            catch (Exception unavailable) { selections = null; }
        }
        SubscriptionPreview changes = SubscriptionPreview.compare(entry, source, RoutingStore.generation(context), adding,
            active, rules, selections, current.dnsBackend());
        RoutingStore.State copyFrom = target == null && active != null && (!active.applications().isEmpty() || !active.rules().isEmpty())
            ? active : null;
        return new BackgroundWork.ProfilePreview(changes, copyFrom, routing.missingProtectionTargets(current, changes.rules().sourceWithPrivateNodes()),
            profileNotice, cachedSubscription);
    }

    static String localFileName(Context context, Uri file) {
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
}
