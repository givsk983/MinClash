package io.minclash.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** The App's runtime lookup waits briefly for a short update.lock holder, then reports busy (M23). */
public final class RuntimeLockCheck {
    private record Result(int code, String output, long millis) {}

    public static void main(String[] args) throws Exception {
        if (!onPath("flock")) {
            System.out.println("SKIP RuntimeLockCheck: flock is unavailable on this host");
            return;
        }
        Path root = Files.createTempDirectory("minclash-lock");
        try {
            Path mod = root.resolve("modules/minclash");
            Path data = root.resolve("minclash");
            Path runtime = data.resolve("runtime/versions/" + "a".repeat(64));
            Files.createDirectories(mod);
            Files.createDirectories(runtime);
            Files.writeString(mod.resolve("module.prop"), "layout=split-v1\n");
            Files.writeString(mod.resolve("split-production"), "");
            Files.writeString(mod.resolve("control.sh"), "[ \"$1\" = runtime-dir ] && echo '" + runtime + "'\n");
            Path lock = data.resolve("runtime/update.lock");
            Files.writeString(lock, "");
            String script = (Module.RUNTIME_DIR + "echo \"RUNDIR=$RUNDIR\"\n")
                .replace("/data/adb/modules_update/minclash", root.resolve("update").toString())
                .replace("/data/adb/modules/minclash", mod.toString())
                .replace("/data/adb/minclash", data.toString())
                .replace("/system/bin/sh", "sh");

            Result free = run(script);
            require(free.code == 0 && free.output.contains("RUNDIR=" + runtime), "free lock resolves: " + free);

            Process brief = hold(lock, 1);
            Result waited = run(script);
            brief.waitFor(5, TimeUnit.SECONDS);
            require(waited.code == 0 && waited.output.contains("RUNDIR=" + runtime) && waited.millis >= 400,
                "a brief exclusive holder is waited out: " + waited);

            Process update = hold(lock, 6);
            Result busy = run(script);
            update.destroy();
            update.waitFor(5, TimeUnit.SECONDS);
            require(busy.code != 0 && busy.output.strip().equals("MINCLASH_BUSY")
                && busy.millis >= 1500 && busy.millis < 5000, "a long holder reports busy: " + busy);
            require(Module.commandFailure(Module.Command.API, busy.output).getMessage().equals("另一项模块操作仍在进行，请稍后重试。"),
                "busy API command names no TUN start");
        } finally {
            try (Stream<Path> paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
            }
        }
        System.out.println("PASS runtime lookup waits for short update.lock holders and reports busy");
    }

    private static Process hold(Path lock, int seconds) throws Exception {
        Process holder = new ProcessBuilder("flock", "-x", "-o", lock.toString(), "sleep", Integer.toString(seconds))
            .redirectErrorStream(true).start();
        // flock takes the lock before it starts sleep.
        Thread.sleep(300);
        require(holder.isAlive(), "lock holder started");
        return holder;
    }

    private static Result run(String script) throws Exception {
        long started = System.nanoTime();
        Process process = new ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start();
        process.getOutputStream().close();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("runtime lookup hung");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.exitValue(), output, (System.nanoTime() - started) / 1_000_000);
    }

    private static boolean onPath(String name) throws IOException, InterruptedException {
        Process which = new ProcessBuilder("sh", "-c", "command -v " + name).redirectErrorStream(true).start();
        return which.waitFor(5, TimeUnit.SECONDS) && which.exitValue() == 0;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
