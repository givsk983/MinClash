package io.minclash.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;

/** Explicit actions for the isolated Android system. No manager installation commands. */
final class SplitActions {
    static final String LAST = "split.lastTask";
    enum Action {
        UPDATE("准备内置运行组件", "校验完成后，当前连接保持不变。下次启动时验证新组件。"),
        RETRY("重试上次失败的组件", "重新校验内置组件，下次启动时再次验证。"),
        APPLY("立即应用候选组件", "TUN 将短暂中断。若验证失败，将尝试恢复上一版本。"),
        CANCEL("取消已准备的更新", "保留当前版本，不再试用候选组件。"),
        ROLLBACK("准备回退", "校验上一版本并准备在下次启动时使用。"),
        RESTORE("修复运行状态", "检查恢复副本并清理异常会话，可能会停止 TUN。"),
        QUERY("重试查询任务", "");
        final String title, detail;
        Action(String title, String detail) { this.title = title; this.detail = detail; }
    }

    static final int QUERY_LIMIT = 3;
    record Controls(Action primary, List<Action> more, boolean hasTask) {}
    enum AutoApply { WAIT, APPLY, STOP }

    // Shared by recreated activities. Never replay permission to interrupt TUN after process death.
    static final AutoApplyRequest AUTO_APPLY = new AutoApplyRequest();

    static final class AutoApplyRequest {
        private String transaction = "";
        private long deadline;
        private String expired = "";

        synchronized void submitted(String id, boolean requested, RuntimeTaskStatus receipt, long now) {
            expired = "";
            transaction = requested && id.equals(receipt.transaction()) && (receipt.status().equals("running")
                || receipt.status().equals("done") && receipt.phase().equals("prepared")) ? id : "";
            deadline = now + 60_000L;
        }

        synchronized String current(String last, long now) {
            if (!transaction.equals(last)) transaction = "";
            if (!transaction.isEmpty() && now > deadline) {
                expired = transaction;
                transaction = "";
            }
            return transaction;
        }

        synchronized boolean takeTimeout(String last) {
            boolean notify = !expired.isEmpty() && expired.equals(last);
            expired = "";
            return notify;
        }

        synchronized boolean consume(String id) {
            if (transaction.isEmpty() || !transaction.equals(id)) return false;
            transaction = "";
            return true;
        }
    }

    static boolean canApplyLive(Module.Status status) {
        return status != null && status.split != null && status.split.core()
            && status.state.equals("running") && !status.hotspotEnabled;
    }

    static boolean shouldChain(Action action, boolean requested, Module.Status current) {
        return requested && action == Action.UPDATE && canApplyLive(current);
    }

    static AutoApply nextAutoApply(String expectedTransaction, RuntimeTaskStatus receipt,
                                   Module.Status status, BundledModule.Info bundle) {
        if (expectedTransaction == null || expectedTransaction.isEmpty()) return AutoApply.STOP;
        if (receipt != null && !expectedTransaction.equals(receipt.transaction())) return AutoApply.STOP;
        if (receipt == null || receipt.status().equals("running")) return AutoApply.WAIT;
        if (!receipt.status().equals("done") || !receipt.phase().equals("prepared")) return AutoApply.STOP;
        if (status == null || status.split == null
                || !expectedTransaction.equals(status.split.transaction())
                || !status.split.phase().equals("prepared")) return AutoApply.STOP;
        return options(status, bundle, false).contains(Action.APPLY) ? AutoApply.APPLY : AutoApply.STOP;
    }

    static Controls controls(Module.Status status, BundledModule.Info bundle, boolean receipt,
                             boolean pending, int failures) {
        var actions = options(status, bundle, receipt);
        boolean hasTask = actions.remove(Action.QUERY);
        boolean retryQuery = hasTask && failures >= QUERY_LIMIT;
        if (pending) return new Controls(retryQuery ? Action.QUERY : null, List.of(), hasTask);
        for (Action action : List.of(Action.RESTORE, Action.RETRY, Action.UPDATE, Action.APPLY)) {
            if (actions.remove(action)) {
                if (retryQuery) actions.add(Action.QUERY);
                return new Controls(action, actions, hasTask);
            }
        }
        return new Controls(retryQuery ? Action.QUERY : null, actions, hasTask);
    }

    static boolean needsMigration(Module.Status status, BundledModule.Info bundle) {
        if (status == null || status.split == null || !bundle.valid() || !bundle.split() || bundle.splitTest()) return false;
        var split = status.split;
        return split.testBootstrap() || !split.production() && (split.lab() || status.version.endsWith("-test"));
    }

    static boolean compatible(Module.Status status, BundledModule.Info bundle) {
        return status != null && status.split != null && status.split.lab() && bundle.split()
            && !needsMigration(status, bundle) && bundle.splitTest() != status.split.production();
    }

    static List<Action> options(Module.Status status, BundledModule.Info bundle, boolean receipt) {
        var list = new ArrayList<Action>();
        if (!compatible(status, bundle)) return list;
        SplitStatus s = status.split;
        if (receipt) list.add(Action.QUERY);
        if (!status.pendingVersion.isEmpty() || status.appManaged || !s.transaction().matches("[0-9a-f]{64}")
                || s.api() != 1 || status.revision <= 0) return list;
        if (s.phase().equals("repair")) {
            if (!s.selectedId().isEmpty()) list.add(Action.RESTORE);
            else if (s.failedId().equals(bundle.runtimeId())) list.add(Action.RETRY);
            return list;
        }
        if (!status.enabled || s.repair() || s.firstUse() || s.selectedId().isEmpty()) return list;
        if (s.phase().equals("prepared")) {
            if (canApplyLive(status)) list.add(Action.APPLY);
            list.add(Action.CANCEL);
            return list;
        }
        if (!s.writable() || s.core() && s.running() != s.selected()) return list;
        var installed = new ModuleUpdatePlan.Component(s.production() ? s.bootstrapId() : "split-v1", status.revision, Set.of());
        Set<String> needs = bundle.splitTest() ? Set.of() : Set.of("multi-subscription", "wifi-handoff", "private-system-dns");
        var selected = new ModuleUpdatePlan.Component(s.selectedId(), s.selected(),
            s.mixed() && s.wifiHandoff() && s.privateDns() ? needs : Set.of());
        var previous = new ModuleUpdatePlan.Component(s.previousId(), s.previous(), Set.of());
        var target = new ModuleUpdatePlan.Target(installed,
            new ModuleUpdatePlan.Component(bundle.runtimeId(), bundle.runtimeRevision(), needs), 1, Set.of(), needs);
        // The worker rechecks both manifests and the current policy before publishing.
        var snapshot = new ModuleUpdatePlan.Snapshot(ModuleUpdatePlan.Kind.SPLIT, true, false, installed,
            null, s.api(), selected, s.core() ? selected : null, true, true, ModuleUpdatePlan.Phase.STABLE,
            s.failedId(), previous);
        var plan = ModuleUpdatePlan.decide(snapshot, target, false, true);
        if (!s.selectedId().equals(bundle.runtimeId())) {
            if (plan.action() == ModuleUpdatePlan.Action.RUNTIME || bundle.splitTest() && plan.action() == ModuleUpdatePlan.Action.CURRENT)
                list.add(Action.UPDATE); // Same-revision lab builds are manual only.
            if (plan.action() == ModuleUpdatePlan.Action.WAIT && s.failedId().equals(bundle.runtimeId()))
                list.add(Action.RETRY);
        }
        if (ModuleUpdatePlan.decide(snapshot, target, true, true).action() == ModuleUpdatePlan.Action.ROLLBACK)
            list.add(Action.ROLLBACK);
        return list;
    }

    private static final String ROOT = """
        set -eu
        umask 077
        cd /data/adb/minclash
        mod=/data/adb/modules/minclash
        { [ -f "$mod/split-only-test" ] || [ -f "$mod/split-production" ]; } && [ ! -L "$mod" ] || exit 1
        . "$mod/bootstrap/paths.sh"
        [ "${live:-${lab:-0}}" = 1 ] && [ ! -L "$rt" ] || exit 1
        """;
    private static final String TASK = ROOT + "exec /system/bin/sh \"$mod/bootstrap/task.sh\" ";

    private static byte[] bounded(java.io.InputStream input, int max) throws IOException {
        byte[] data = new byte[max + 1];
        int used = 0;
        while (used <= max) {
            int count = input.read(data, used, data.length - used);
            if (count < 0) return java.util.Arrays.copyOf(data, used);
            used += count;
        }
        throw new IOException("内置组件清单过大。");
    }

    private static String upload(Context context, String id, BundledModule.Info bundle) throws Exception {
        File archive = File.createTempFile("split-", ".zip", context.getCacheDir());
        try {
            try (var out = new FileOutputStream(archive)) { BundledModule.copy(context, out); }
            try (var in = context.getAssets().open("minclash-module.sha256")) {
                String expected = new String(bounded(in, 128), java.nio.charset.StandardCharsets.US_ASCII).trim();
                if (!Module.profileDigest(java.nio.file.Files.readAllBytes(archive.toPath())).equals(expected))
                    throw new IOException("内置模块校验失败。");
            }
            byte[] payload = BundledModule.runtimePayload(archive, bundle.runtimeId());
            byte[] manifest;
            try (var zip = new ZipFile(archive); var in = zip.getInputStream(zip.getEntry("bootstrap/b.sha256"))) {
                manifest = bounded(in, 16384);
                if (manifest.length == 0 || manifest.length > 16384) throw new IOException("运行组件清单无效。");
            }
            String inbox = ROOT + "dir=$rt/inbox/" + id + "\n[ ! -L \"$rt/inbox\" ] && [ ! -L \"$dir\" ] || exit 1\n";
            Module.runRoot(inbox + "mkdir -p \"$rt/inbox\"; mkdir \"$dir\"; cat > \"$dir/c.sha256\"", null, manifest, 20);
            Module.runRoot(inbox + "cat > \"$dir/runtime.zip\"", null, payload, 120);
            return " " + bundle.runtimeId() + " " + Module.profileDigest(manifest);
        } finally { archive.delete(); }
    }

    static synchronized RuntimeTaskStatus run(Context context, SharedPreferences prefs, Action action,
                                 SplitStatus expected, BundledModule.Info bundle, boolean chainApply) throws Exception {
        String last = prefs.getString(LAST, "");
        if (action == Action.QUERY) {
            if (!last.matches("[0-9a-f]{64}")) throw new IOException("没有可查询的任务。");
            return RuntimeTaskStatus.parse(last, Module.runRoot(TASK + "reconcile " + last, null, null, 15));
        }
        if (!last.isEmpty() && prefs.getBoolean("split.pending", false)) {
            RuntimeTaskStatus prior = query(last);
            if (prior.status().equals("running")) return prior;
        }
        Module.Status current = Module.status();
        if (!expected.equals(current.split) || !options(current, bundle, false).contains(action))
            throw new IOException("运行状态已变化，请刷新后重新选择。");
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        String id = Module.profileDigest(nonce);
        String args = action.name().toLowerCase(java.util.Locale.ROOT) + " " + expected.transaction();
        if (action == Action.UPDATE || action == Action.RETRY) args += upload(context, id, bundle);
        if (!prefs.edit().putString(LAST, id).putBoolean("split.pending", true).commit()) throw new IOException("无法保存任务编号。");
        RuntimeTaskStatus receipt;
        try {
            receipt = RuntimeTaskStatus.parse(id, Module.runRoot(TASK + "submit " + id + " " + args, null, null, 20));
        } catch (IOException lost) {
            receipt = query(id);
        }
        AUTO_APPLY.submitted(id, shouldChain(action, chainApply, current), receipt, android.os.SystemClock.elapsedRealtime());
        return receipt;
    }

    static RuntimeTaskStatus query(String id) throws Exception {
        if (!id.matches("[0-9a-f]{64}")) throw new IOException("没有可查询的任务。");
        return RuntimeTaskStatus.parse(id, Module.runRoot(TASK + "query " + id, null, null, 15));
    }
}
