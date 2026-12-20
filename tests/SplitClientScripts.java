package io.minclash.app;

import java.nio.file.Files;
import java.nio.file.Path;

/** Export the exact client scripts for the private Android test namespace. */
public final class SplitClientScripts {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.writeString(dir.resolve("resolve.sh"), Module.RUNTIME_DIR +
            "printf '%s\\n' \"$RUNDIR\"; grep '^revision=' \"$ACTIVE_PROP\"\n");
        Files.writeString(dir.resolve("live.sh"), LiveProfile.NATIVE_DISPATCH + LiveProfile.SCRIPT);
        Files.writeString(dir.resolve("fallback.sh"), LiveProfile.SCRIPT);
    }
}
