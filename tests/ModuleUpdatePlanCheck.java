package io.minclash.app;

import java.util.Set;
import static io.minclash.app.ModuleUpdatePlan.*;
import static io.minclash.app.ModuleUpdatePlan.Action.*;
import static io.minclash.app.ModuleUpdatePlan.Kind.*;
import static io.minclash.app.ModuleUpdatePlan.Phase.*;

public final class ModuleUpdatePlanCheck {
    static final Component boot = new Component("boot", 45, Set.of("hold"));
    static final Component a = new Component("a", 44, Set.of("tun"));
    static final Component b = new Component("b", 45, Set.of("tun"));
    static final Component newer = new Component("new", 46, Set.of());
    static class Device {
        Kind kind = SPLIT;
        Phase phase = STABLE;
        int api = 1;
        Component installed = boot, pending, selected = a, previous;
        boolean enabled = true, removing, running = true, compatible = true, backup = true, rollback, defer;
        String failed;
        Target target = new Target(boot, b, 1, Set.of("hold"), Set.of("tun"));
        void expect(Action action, String flags) {
            var result = decide(new Snapshot(kind, enabled, removing, installed, pending, api, selected,
                    running ? selected : null, compatible, backup, phase, failed, previous), target, rollback, defer);
            if (result.action() != action || result.reason().isBlank() || result.manager() != flags.contains("M")
                    || result.reboot() != flags.contains("B") || result.reconnect() != flags.contains("R"))
                throw new AssertionError(action + " " + flags + " got " + result);
        }
    }
    public static void main(String[] args) {
        for (String name : new String[]{"0.0.1", "0.0.2"}) {
            if (Component.legacyRevision(name, 0, true) != 1 || Component.legacyRevision(name, 0, false) != 0
                    || Component.legacyRevision(name, 3, true) != 3) throw new AssertionError(name);
        }
        Device d = new Device();
        d.expect(RUNTIME, "R");
        d.defer = true; d.expect(RUNTIME, "");
        d.running = false; d.expect(RUNTIME, "");
        d.phase = PREPARED; d.expect(WAIT, "");
        d.phase = SWITCHING; d.pending = boot; d.expect(WAIT, "");
        d.phase = VERIFYING; d.expect(WAIT, "");
        d.phase = STABLE; d.expect(WAIT_REBOOT, "B");
        d.enabled = false; d.expect(BLOCKED, "");
        d.enabled = true; d.removing = true; d.expect(BLOCKED, "");
        d.removing = false; d.pending = a; d.expect(REPLACE_PENDING, "MB");
        d.pending = newer; d.expect(BLOCKED, "");
        d.pending = new Component("", 0, Set.of()); d.expect(BLOCKED, "");
        d.pending = b; d.expect(BLOCKED, "");
        d.kind = NONE; d.installed = d.selected = d.pending = null; d.expect(INSTALL, "MB");
        d.kind = Kind.UNKNOWN; d.expect(BLOCKED, "");
        d = new Device();
        d.kind = LEGACY; d.installed = a; d.expect(MIGRATE, "MB");
        d.backup = false; d.expect(KEEP_LEGACY, "");
        d.compatible = false; d.backup = true; d.expect(KEEP_LEGACY, "");
        d.kind = SKROOT; d.compatible = true; d.expect(STANDALONE, "R");
        d.pending = boot; d.expect(BLOCKED, "");
        d = new Device();
        d.api = 0; d.expect(BOOTSTRAP, "MB");
        d.api = 1; d.installed = b; d.expect(BOOTSTRAP, "MB");
        d.installed = boot; d.selected = null; d.expect(REPAIR, "");
        d.selected = newer; d.expect(BLOCKED, "");
        d.selected = new Component("same-version", 45, Set.of()); d.expect(RUNTIME, "R");
        d.selected = new Component("cosmetic", 45, Set.of("tun")); d.expect(CURRENT, "");
        d.selected = b; d.expect(CURRENT, "");
        d.rollback = true; d.expect(BLOCKED, "");
        d.previous = a; d.expect(ROLLBACK, "R");
        d = new Device();
        d.phase = ROLLED_BACK; d.failed = "b"; d.expect(WAIT, "");
        d.failed = "other"; d.expect(RUNTIME, "R");
        System.out.println("PASS: module update actions and interruption flags");
    }
}
