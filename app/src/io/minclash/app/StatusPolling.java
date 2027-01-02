package io.minclash.app;

/** How often the visible App rereads the module status. Each read is a Root round trip. */
final class StatusPolling {
    /** Pause between reads after a start from the App, while the supervisor is still starting (A16). */
    static final long STARTUP_DELAY_MS = 300;
    /** From the tap. A start that takes longer is read once a second instead. */
    static final long STARTUP_FAST_MS = 8_000;
    static final long STARTUP_SLOW_DELAY_MS = 1000;
    /** From the tap. After this, starting uses the normal pace again. */
    static final long STARTUP_WINDOW_MS = 20_000;

    /**
     * How old the shown status may be to stand in for the read before a start or stop.
     * The overview rereads every 8 s, plus the read itself, and a cached snapshot counts as
     * up to 1.25 s older. 10 s missed a tap just before the next read on the test phone.
     */
    static final long REUSE_MS = 12_000;

    static boolean reusable(boolean shown, long readAt, long now) {
        return shown && readAt != Long.MIN_VALUE && now >= readAt && now - readAt < REUSE_MS;
    }

    static boolean followsStartup(Module.Phase phase, long now, long startupUntil) {
        return phase == Module.Phase.STARTING && now < startupUntil;
    }

    static long delay(Module.Phase phase, long now, long startupUntil, boolean fast, boolean overview) {
        if (followsStartup(phase, now, startupUntil)) {
            long elapsed = STARTUP_WINDOW_MS - (startupUntil - now);
            return elapsed < STARTUP_FAST_MS ? STARTUP_DELAY_MS : STARTUP_SLOW_DELAY_MS;
        }
        if (fast) return 1000;
        return switch (phase) {
            case STARTING, RETRYING, DEGRADED -> 4000;
            default -> overview ? 8000 : 20_000;
        };
    }

    private StatusPolling() {}
}
