package io.minclash.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** M25: the core memory figure adds swapped pages to VmRSS so it does not drop when the system swaps the core out. */
public final class CoreMemoryCheck {
    private static final long MIB = 1024L * 1024;

    public static void main(String[] args) throws Exception {
        parse();
        awk();
        cache();
        System.out.println("PASS: core memory parsing, status awk, and swap cache refresh, session change and fallback.");
    }

    private static void parse() {
        Controller.CoreMemory memory = Controller.CoreMemory.parse("33188 10240");
        require(memory != null && memory.resident() == 33188L * 1024 && memory.swapped() == 10240L * 1024, "resident and swapped KiB converted to bytes");
        require(memory.total() == (33188L + 10240L) * 1024, "figure is resident plus swapped");
        require(Controller.CoreMemory.parse("31840 0").total() == 31840L * 1024, "no swap keeps the resident figure");
        Controller.CoreMemory largest = Controller.CoreMemory.parse("999999999999999 999999999999999");
        require(largest != null && largest.total() == 2 * 999999999999999L * 1024, "largest accepted values do not overflow");
        for (String invalid : new String[] {null, "", "0 0", "0 512", "33188", "33188 ", " 33188 0", "33188 0 1", "-1 0", "abc 0",
                "1234567890123456 0", "33188 -1", "33188 abc", "33188 1234567890123456", "33188\t0", "33188 0\n1 0"}) {
            require(Controller.CoreMemory.parse(invalid) == null, "rejected: " + invalid);
        }
    }

    private static void awk() throws Exception {
        require("33188 10240".equals(awk("Name:\tmeow\nVmHWM:\t   35680 kB\nVmRSS:\t   33188 kB\nRssAnon:\t   15840 kB\nVmSwap:\t   10240 kB\nThreads:\t11\n")), "status with swap");
        require("33188 0".equals(awk("VmRSS:\t   33188 kB\nVmSwap:\t       0 kB\n")), "status without swapped pages");
        require("33188 0".equals(awk("VmRSS:\t   33188 kB\n")), "kernel without a VmSwap line");
        require("33188 1048576".equals(awk("VmRSS:\t   33188 kB\nVmSwap:\t 1048576 kB\n")), "large swap printed as a plain integer");
        require("33188 0".equals(awk("VmRSS:\t   33188 kB\nVmSwapX:\t 4096 kB\nSwapPss:\t 2048 kB\n")), "only the exact VmSwap: field counts");
        require(awk("Name:\tmeow\nVmSwap:\t   10240 kB\n").isEmpty(), "missing VmRSS prints nothing");
        require(!awk("VmRSSX:\t 1 kB\nVmHWM:\t 2 kB\n").matches(".*[0-9].*"), "only the exact VmRSS: field counts");
        require(Controller.CoreMemory.parse(awk("VmRSS:\t 0 kB\nVmSwap:\t 0 kB\n")) == null, "zero resident rejected after awk");
        require(Controller.CoreMemory.parse(awk("VmRSS:\t 33188 kB\nVmSwap:\t abc kB\n")) == null, "malformed swap is rejected, not read as zero");
    }

    private static void cache() {
        int[] reads = {0};
        long[] swapped = {10 * MIB};
        boolean[] fail = {false};
        TrafficMonitor.SwapCache cache = new TrafficMonitor.SwapCache(30_000, () -> {
            reads[0]++;
            if (fail[0]) throw new java.io.IOException("root unavailable");
            return new Controller.CoreMemory(1, swapped[0]);
        });
        require(cache.add(30 * MIB, "a", 1_000) == 40 * MIB && reads[0] == 1, "first sample reads swap at once");
        swapped[0] = 2 * MIB;
        require(cache.add(31 * MIB, "a", 30_999) == 41 * MIB && reads[0] == 1, "cached swap reused inside the window");
        require(cache.add(31 * MIB, "a", 31_000) == 33 * MIB && reads[0] == 2, "swap re-read once the window passes");
        swapped[0] = 4 * MIB;
        require(cache.add(25 * MIB, "b", 31_500) == 29 * MIB && reads[0] == 3, "new core session re-reads at once");
        fail[0] = true;
        require(cache.add(25 * MIB, "b", 61_500) == 25 * MIB && reads[0] == 4, "failed read drops the earlier swap and shows the resident figure");
        require(cache.add(26 * MIB, "b", 62_000) == 26 * MIB && reads[0] == 4, "failure is not retried inside the window");
        fail[0] = false;
        swapped[0] = 5 * MIB;
        require(cache.add(26 * MIB, "b", 91_500) == 31 * MIB && reads[0] == 5, "recovers on the next window");

        Controller.CoreMemory[] next = {new Controller.CoreMemory(1, 6 * MIB)};
        TrafficMonitor.SwapCache missing = new TrafficMonitor.SwapCache(30_000, () -> next[0]);
        require(missing.add(30 * MIB, "a", 0) == 36 * MIB, "swap read before the core becomes unreadable");
        next[0] = null;
        require(missing.add(30 * MIB, "a", 30_000) == 30 * MIB, "unreadable core drops the earlier swap");
        TrafficMonitor.SwapCache huge = new TrafficMonitor.SwapCache(30_000, () -> new Controller.CoreMemory(1, Long.MAX_VALUE - 5));
        require(huge.add(10, "a", 0) == 10, "overflowing sum keeps the resident figure");
    }

    private static String awk(String status) throws Exception {
        Path file = Files.createTempFile("minclash-status", ".txt");
        try {
            Files.writeString(file, status, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("sh", "-c", Controller.MEMORY_AWK + " \"$1\"", "sh", file.toString())
                .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            require(process.waitFor() == 0, "awk exited cleanly: " + output);
            return output;
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
