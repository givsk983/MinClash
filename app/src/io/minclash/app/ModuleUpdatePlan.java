package io.minclash.app;

import java.util.Set;

/** Snapshot only. The caller verifies identities and compatibility before planning. */
record ModuleUpdatePlan(Action action, String reason, boolean manager, boolean reboot, boolean reconnect) {
    enum Kind { UNKNOWN, NONE, LEGACY, SPLIT, SKROOT }
    enum Phase { UNKNOWN, STABLE, PREPARED, SWITCHING, VERIFYING, ROLLED_BACK, BROKEN }
    enum Action { BLOCKED, WAIT, WAIT_REBOOT, REPLACE_PENDING, INSTALL, KEEP_LEGACY,
        MIGRATE, BOOTSTRAP, STANDALONE, RUNTIME, REPAIR, ROLLBACK, CURRENT }

    record Component(String identity, int revision, Set<String> capabilities) {
        Component { capabilities = Set.copyOf(capabilities); }
        static int legacyRevision(String version, int revision, boolean control) {
            if (revision > 0) return revision;
            return control && ("0.0.1".equals(version) || "0.0.2".equals(version)) ? 1 : 0;
        }
        boolean known() { return identity != null && !identity.trim().isEmpty() && revision > 0; }
    }

    record Target(Component module, Component runtime, int requiredApi,
                  Set<String> bootNeeds, Set<String> runtimeNeeds) {
        Target {
            bootNeeds = Set.copyOf(bootNeeds);
            runtimeNeeds = Set.copyOf(runtimeNeeds);
        }
    }

    // pending is read from the manager. previous is a verified, compatible rollback copy.
    record Snapshot(Kind kind, boolean enabled, boolean removing, Component installed,
                    Component pending, int api, Component selected, Component running,
                    boolean compatible, boolean recoverable, Phase phase,
                    String failedIdentity, Component previous) {}

    private static ModuleUpdatePlan plain(Action action, String reason) {
        return new ModuleUpdatePlan(action, reason, false, false, false);
    }

    private static ModuleUpdatePlan install(Action action, String reason) {
        return new ModuleUpdatePlan(action, reason, true, true, false);
    }

    static ModuleUpdatePlan transaction(Phase phase) {
        return switch (phase) {
            case PREPARED -> plain(Action.WAIT, "已准备，等待下次启动验证");
            case SWITCHING -> plain(Action.WAIT, "正在切换运行组件");
            case VERIFYING -> plain(Action.WAIT, "正在验证运行组件");
            case UNKNOWN -> plain(Action.BLOCKED, "无法确认更新状态");
            default -> null;
        };
    }

    static ModuleUpdatePlan decide(Snapshot s, Target t, boolean rollback, boolean defer) {
        if (s.kind == null || s.phase == null || s.kind == Kind.UNKNOWN || !t.module.known()
                || !t.runtime.capabilities.containsAll(t.runtimeNeeds)
                || s.kind != Kind.SKROOT && !t.module.capabilities.containsAll(t.bootNeeds)
                || !t.runtime.known() || s.kind != Kind.NONE && (s.installed == null || !s.installed.known())
                || s.kind == Kind.NONE && (s.installed != null || s.running != null || s.selected != null))
            return plain(Action.BLOCKED, "无法确认安装状态");
        if (s.removing) return plain(Action.BLOCKED, "请先在管理器中取消删除");
        if (!s.enabled && s.kind != Kind.NONE) return plain(Action.BLOCKED, "请先在管理器中启用模块");
        ModuleUpdatePlan transaction = transaction(s.phase);
        if (transaction != null) return transaction;

        Component active = s.running != null ? s.running : s.selected;
        if (s.kind == Kind.LEGACY || s.kind == Kind.SKROOT) active = s.installed;
        boolean downgrade = active != null && active.revision > t.runtime.revision;
        boolean olderModule = s.installed != null && s.installed.revision > t.module.revision;
        if (s.pending != null) {
            if (s.kind == Kind.SKROOT || !s.pending.known() || olderModule || downgrade)
                return plain(Action.BLOCKED, "待生效模块存在冲突");
            if (s.pending.equals(t.module))
                return new ModuleUpdatePlan(Action.WAIT_REBOOT, "已准备好，等下次重启即可", false, true, false);
            if (s.pending.revision < t.module.revision && s.compatible && (s.kind == Kind.NONE || s.recoverable))
                return install(Action.REPLACE_PENDING, "可更新待生效模块");
            return plain(Action.BLOCKED, "保留未确认或较新的待生效模块");
        }
        boolean reconnect = s.running != null && !defer;
        if (rollback) {
            if (s.kind != Kind.SPLIT || s.previous == null || !s.previous.known() || !s.compatible
                    || active != null && (!active.known() || active.identity.equals(s.previous.identity)))
                return plain(Action.BLOCKED, "没有兼容的回退版本");
            return new ModuleUpdatePlan(Action.ROLLBACK, "恢复上一可用版本", false, false, reconnect);
        }
        if (!s.compatible) return plain(s.kind == Kind.LEGACY ? Action.KEEP_LEGACY : Action.BLOCKED,
                "请检查已保存配置、分流和内核兼容性");
        if (s.kind == Kind.NONE) return install(Action.INSTALL, "首次安装");
        if (s.kind == Kind.LEGACY) {
            if (!s.recoverable || olderModule || downgrade || t.requiredApi <= 0)
                return plain(Action.KEEP_LEGACY, "继续使用原模块");
            return install(Action.MIGRATE, "可选择升级为轻量模块");
        }
        if (s.kind == Kind.SPLIT && (s.api < t.requiredApi || !s.installed.capabilities.containsAll(t.bootNeeds)))
            return olderModule || downgrade ? plain(Action.BLOCKED, "需要兼容的新版引导包")
                    : install(Action.BOOTSTRAP, "缺少必要的开机能力");
        if (downgrade) return plain(Action.BLOCKED, "保留较新的运行组件");
        if (s.phase == Phase.BROKEN || active == null || !active.known() ||
                s.kind == Kind.SPLIT && (s.selected == null || !s.selected.equals(active)))
            return plain(Action.REPAIR, "请检查运行组件与进程来源");
        if (t.runtime.identity.equals(s.failedIdentity)) return plain(Action.WAIT, "上次更新失败，等待手动处理");
        if (active.revision == t.runtime.revision && active.capabilities.containsAll(t.runtimeNeeds))
            return plain(Action.CURRENT, "已满足功能要求");
        if (s.kind == Kind.SKROOT)
            return new ModuleUpdatePlan(Action.STANDALONE, "更新独立安装", false, false, s.running != null);
        if (!s.recoverable) return plain(Action.BLOCKED, "请先验证恢复副本");
        return new ModuleUpdatePlan(Action.RUNTIME, "更新运行组件", false, false, reconnect);
    }
}
