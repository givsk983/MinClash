package io.minclash.app;

/** A cached stopped sample must not end controls during a brief TUN restart. */
final class NotificationLifetime {
    private static final long STOP_GRACE = 30000;
    private static final long RESTORE_GRACE = 180000;
    private static final long CONTENT_UPDATE_INTERVAL = 9000;
    private static final long RANKING_REFRESH_INTERVAL = 60000;
    private long inactiveSince = -1;
    private long restoreUntil;
    private long lastPosted;
    private long lastRankingRefresh;
    private boolean placeholder = true;

    void restoring(long now) { restoreUntil = now + RESTORE_GRACE; }

    void posted(long now) { lastPosted = now; }
    void refreshedRanking(long now) { lastRankingRefresh = now; }

    /** A read replaced the startup placeholder. */
    void showedRead() { placeholder = false; }

    /**
     * A refresh requested during a read can concern a change that read missed, so the read is
     * redone before it is shown. Only the startup placeholder says less than such a read: show
     * the read meanwhile. The App's start asks for a refresh during the first read, which
     * otherwise delayed the first status by a whole read (A16).
     */
    boolean showsBeforeReread() { return placeholder; }

    boolean canUpdate(boolean immediate, String displayedNode, String sampledNode, long now) {
        return immediate || !displayedNode.equals(sampledNode) || now - lastPosted >= CONTENT_UPDATE_INTERVAL;
    }

    record AppOutletSample(String packageName, String node, long time) {
        // A save can precede the first new connection. Retry on the next normal poll
        // even if an old connection was still visible, then resume the usual cache.
        boolean shouldRecheck(boolean refresh, AppOutletSample previous) {
            if (refresh) return true;
            return node.isEmpty() && (previous == null || !packageName.equals(previous.packageName())
                || !previous.node().isEmpty());
        }
    }

    boolean shouldRefreshRanking(boolean interactive, long now) {
        return interactive && now - lastRankingRefresh >= RANKING_REFRESH_INTERVAL;
    }

    boolean shouldStop(boolean inactive, long now) {
        if (!inactive) {
            inactiveSince = -1;
            return false;
        }
        if (inactiveSince < 0) inactiveSince = now;
        return now - inactiveSince >= STOP_GRACE && now >= restoreUntil;
    }
}
