package io.minclash.app;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class SelectionRestoreJobCheck {
    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    // Simulated clock: sleeping advances time, so the 30 s wait runs instantly.
    private static boolean run(boolean[] pending, int readyAfterMs, int failRestores, AtomicInteger restores, AtomicLong clock) {
        AtomicInteger failures = new AtomicInteger(failRestores);
        return SelectionRestoreJob.await(() -> pending[0], () -> clock.get() >= readyAfterMs, () -> {
            restores.incrementAndGet();
            if (failures.getAndDecrement() > 0) throw new java.io.IOException("controller starting");
            pending[0] = false;
            return null;
        }, () -> false, clock::get, SelectionRestoreJob.WAIT_MS, clock::addAndGet);
    }

    public static void main(String[] args) {
        var restores = new AtomicInteger();
        var clock = new AtomicLong();
        require(run(new boolean[]{false}, 0, 0, restores, clock) && restores.get() == 0, "nothing pending: no controller call");
        boolean[] pending = {true};
        require(run(pending, 4_000, 0, restores, clock) && !pending[0] && restores.get() == 1 && clock.get() == 4_000,
            "restore as soon as the controller is ready");
        restores.set(0); clock.set(0); pending[0] = true;
        require(run(pending, 0, 2, restores, clock) && restores.get() == 3 && clock.get() == 2_000, "retry a starting controller");
        restores.set(0); clock.set(0); pending[0] = true;
        require(!run(pending, 60_000, 0, restores, clock) && pending[0] && restores.get() == 0
            && clock.get() == SelectionRestoreJob.WAIT_MS, "bounded wait keeps the pending mark for the App");
        boolean[] stopped = {true};
        require(!SelectionRestoreJob.await(() -> true, () -> true, () -> null, () -> stopped[0], () -> 0, 1, ms -> {}),
            "a stopped job does nothing");
        System.out.println("PASS: selection restore waits for control, retries, stays bounded and leaves the mark on timeout.");
    }
}
