package io.minclash.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Keeps the subscription of the hotspot clients current. The phone's own profiles are only read. */
public final class ShareUpdateJob extends JobService {
    // CHECK is one download soon, for a copy that is already old or after a failure.
    private static final int DAILY = 105, FOLLOW = 106, CHECK = 107;
    private static final String RETRIED = "retried";
    private static final long RETRY_DELAY_MS = TimeUnit.MINUTES.toMillis(15);

    private record Run(JobParameters params, DownloadRequest request) {}
    private final Map<Integer, Run> runs = new ConcurrentHashMap<>();

    private static JobInfo.Builder job(Context context, int id) {
        return new JobInfo.Builder(id, new ComponentName(context, ShareUpdateJob.class));
    }

    private static boolean wanted(Context context) {
        ShareProfile.Copy copy = ShareProfile.current(context);
        return copy != null && copy.subscription() && ShareProfile.automatic(context);
    }

    static boolean schedule(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (!wanted(context)) {
            scheduler.cancel(DAILY);
            scheduler.cancel(CHECK);
            return true;
        }
        return scheduler.getPendingJob(DAILY) != null
            || scheduler.schedule(job(context, DAILY).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(TimeUnit.DAYS.toMillis(1)).setPersisted(true).build()) == JobScheduler.RESULT_SUCCESS;
    }

    /** The phone has saved new content. A job keeps the process alive until the clients have it too. */
    static void follow(Context context) {
        if (wanted(context)) context.getSystemService(JobScheduler.class)
            .schedule(job(context, FOLLOW).setOverrideDeadline(0).build());
    }

    /** Sharing was switched on, or a copy was chosen, that may be old. */
    static void check(Context context) {
        if (wanted(context) && ShareProfile.current(context).due(System.currentTimeMillis())) check(context, 0, false);
    }

    private static void check(Context context, long delay, boolean retried) {
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(RETRIED, retried);
        context.getSystemService(JobScheduler.class).schedule(job(context, CHECK)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(delay).setExtras(extras).build());
    }

    @Override public boolean onStartJob(JobParameters params) {
        Run run = new Run(params, new DownloadRequest());
        runs.put(params.getJobId(), run);
        if (params.getJobId() == FOLLOW) ShareProfile.WORKER.execute(() -> follow(run));
        else BackgroundWork.DOWNLOADS.execute(() -> update(run));
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        Run run = runs.remove(params.getJobId());
        if (run != null) run.request().cancel();
        return params.getJobId() != DAILY && wanted(this);
    }

    @Override public void onDestroy() {
        for (Run run : runs.values()) run.request().cancel();
        runs.clear();
        super.onDestroy();
    }

    private void finish(Run run) {
        run.request().close();
        if (runs.remove(run.params().getJobId(), run)) jobFinished(run.params(), false);
    }

    private void follow(Run run) {
        Context context = getApplicationContext();
        ShareProfile.Copy copy = ShareProfile.current(context);
        try { ShareProfile.follow(context); }
        catch (Exception error) { record(context, copy, error); }
        finally { finish(run); }
    }

    private void update(Run run) {
        Context context = getApplicationContext();
        ShareProfile.Copy copy = ShareProfile.current(context);
        boolean retry = false;
        try {
            // While sharing is off nobody needs the content. Switching it on asks again.
            if (!wanted(context) || !copy.due(System.currentTimeMillis()) || !Module.status().sharing()) return;
            ShareProfile.requireListed(context, copy);
            byte[] source = Subscription.download(copy.identity(), run.request(), SubscriptionRequests.Origin.AUTO).source();
            ShareProfile.WORKER.submit(() -> {
                ShareProfile.installAutomatic(context, copy, source);
                return null;
            }).get();
        } catch (DownloadRequest.Cancelled stopped) {
            // Android stopped the job and runs it again.
        } catch (Exception error) {
            Exception cause = error instanceof java.util.concurrent.ExecutionException && error.getCause() instanceof Exception inner ? inner : error;
            ShareProfile.WORKER.execute(() -> record(context, copy, cause));
            retry = retryable(cause) && !run.params().getExtras().getBoolean(RETRIED);
        } finally { finish(run); }
        // Scheduling the same ID earlier would stop this very run.
        if (retry) check(context, RETRY_DELAY_MS, true);
    }

    private static void record(Context context, ShareProfile.Copy copy, Exception error) {
        try { ShareProfile.recordFailure(context, copy, reason(error)); }
        catch (Exception unavailable) { android.util.Log.w("MinClash", "Share update result was not saved", unavailable); }
    }

    static boolean retryable(Exception error) {
        return error instanceof Subscription.NetworkFailure || error instanceof DownloadRequest.Expired
            || error instanceof Subscription.HttpFailure http && http.retryable;
    }

    /** Short and free of addresses. */
    static String reason(Exception error) {
        if (error instanceof ShareProfile.Removed) return "订阅已从配置页删除";
        if (retryable(error) || error instanceof Subscription.HttpFailure || error instanceof Subscription.SecureRequired
            || error instanceof Subscription.TlsFailure || error instanceof Subscription.ConfigFailure
            || error instanceof Profile.TooLarge) return SubscriptionUpdateStatus.downloadFailure(error);
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof RustCompatibility.Conflict || cause instanceof Module.ProfileFailure
                || cause instanceof Profile.MissingRoutingTarget || cause instanceof Profile.ProxyDnsConflict)
                return SubscriptionUpdateStatus.applyFailure(error);
        }
        return error instanceof IOException ? "新内容未能通过检查或保存" : "暂时无法更新";
    }
}
