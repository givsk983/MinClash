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
