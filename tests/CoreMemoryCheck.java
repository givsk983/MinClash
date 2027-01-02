package io.minclash.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** M25: the core memory figure adds swapped pages to VmRSS so it does not drop when the system swaps the core out. */
public final class CoreMemoryCheck {
    public static void main(String[] args) throws Exception {
        Controller.CoreMemory memory = Controller.CoreMemory.parse("33188 10240");
        require(memory != null && memory.resident() == 33188L * 1024 && memory.swapped() == 10240L * 1024, "resident and swapped KiB converted to bytes");
        require(memory.total() == (33188L + 10240L) * 1024, "figure is resident plus swapped");
        require(Controller.CoreMemory.parse("31840 0").total() == 31840L * 1024, "no swap keeps the resident figure");
        for (String invalid : new String[] {null, "", "0 0", "0 512", "33188", "33188 ", " 33188 0", "33188 0 1", "-1 0", "abc 0", "1234567890123456 0"}) {
            require(Controller.CoreMemory.parse(invalid) == null, "rejected: " + invalid);
        }

        require("33188 10240".equals(awk("Name:\tmeow\nVmHWM:\t   35680 kB\nVmRSS:\t   33188 kB\nRssAnon:\t   15840 kB\nVmSwap:\t   10240 kB\nThreads:\t11\n")), "status with swap");
        require("33188 0".equals(awk("VmRSS:\t   33188 kB\nVmSwap:\t       0 kB\n")), "status without swapped pages");
        require("33188 0".equals(awk("VmRSS:\t   33188 kB\n")), "kernel without a VmSwap line");
        require(awk("Name:\tmeow\nVmSwap:\t   10240 kB\n").isEmpty(), "missing VmRSS prints nothing");
        require(!awk("VmRSSX:\t 1 kB\nVmHWM:\t 2 kB\n").matches(".*[0-9].*"), "only the exact VmRSS: field counts");
        System.out.println("CoreMemoryCheck passed");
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
