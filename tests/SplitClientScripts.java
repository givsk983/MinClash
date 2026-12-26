package io.minclash.app;

import java.nio.file.Files;
import java.nio.file.Path;

/** Export the exact client scripts for the private Android test namespace. */
public final class SplitClientScripts {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.writeString(dir.resolve("CHECK_STAGE.sh"), BundledModule.CHECK_STAGE);
        Files.writeString(dir.resolve("MANAGER_STATUS.sh"), Module.MANAGER_STATUS);
        Files.writeString(dir.resolve("resolve.sh"), Module.RUNTIME_DIR +
            "printf '%s\\n' \"$RUNDIR\"; grep '^revision=' \"$ACTIVE_PROP\"\n");
        SplitStatus initial = SplitStatus.parse("layout=split-v1\nbootstrapApi=1\nsplit_live=1\n"
            + "update_phase=prepared\ncandidate_revision=47\ntransaction_id=" + "a".repeat(64)
            + "\ncandidate_id=" + "b".repeat(64) + "\nbootstrap_id=" + "c".repeat(64), false);
        Files.writeString(dir.resolve("first-policy.sh"), Module.firstPolicyScript(initial));
        Files.writeString(dir.resolve("live.sh"), LiveProfile.NATIVE_DISPATCH + LiveProfile.SCRIPT);
        Files.writeString(dir.resolve("fallback.sh"), LiveProfile.SCRIPT);
    }
}
