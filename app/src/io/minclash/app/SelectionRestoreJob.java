package io.minclash.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.SystemClock;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * After a start from the tile or at boot, restore saved group selections as soon as the
 * core accepts control. Wait at most 30 seconds; past that the pending mark stays and the
 * App restores the selections the next time it opens.
 */
public final class SelectionRestoreJob extends JobService {
    private static final int JOB_ID = 104;
    static final long WAIT_MS = 30_000;
    static final long STEP_MS = 1_000;
    private volatile boolean stopped;

    interface Sleeper { void sleep(long millis) throws InterruptedException; }

    static void schedule(Context context) {
        if (!SelectorMemory.pending(context)) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        // Replaces a waiting run, so a newer start gets its own full wait.
        scheduler.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(context, SelectionRestoreJob.class))
            .setOverrideDeadline(0).build());
    }

    /** Return true once nothing is pending; false at the deadline or when stopped. */
    static boolean await(BooleanSupplier pending, Callable<Boolean> ready, Callable<Void> restore,
                         BooleanSupplier stopped, LongSupplier clock, long deadline, Sleeper sleeper) {
        while (!stopped.getAsBoolean()) {
            if (!pending.getAsBoolean()) return true;
            try {
                if (ready.call()) {
                    restore.call();
                    if (!pending.getAsBoolean()) return true;
                }
            } catch (Exception notYet) {
                // The controller may still be starting. Try again until the deadline.
            }
            long left = deadline - clock.getAsLong();
            if (left <= 0) return false;
            try { sleeper.sleep(Math.min(STEP_MS, left)); }
            catch (InterruptedException interrupted) { return false; }
        }
        return false;
    }

    @Override public boolean onStartJob(JobParameters params) {
        stopped = false;
        Context context = getApplicationContext();
        long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
        new Thread(() -> {
            await(() -> SelectorMemory.pending(context), () -> {
                    Module.Status status = RuntimeStatusCache.read(context);
                    return status.running() && status.control;
                }, () -> { SelectorMemory.restorePending(context); return null; },
                () -> stopped, SystemClock::elapsedRealtime, deadline, Thread::sleep);
            jobFinished(params, false);
        }, "minclash-selections").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        stopped = true;
        return false;
    }
}
