package io.minclash.app;

public final class RuntimeStatusCacheCheck {
    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        // usable(written, wallWritten, started, now, wallNow, invalidated)
        require(RuntimeStatusCache.usable(1000, 5000, 900, 1500, 5500, 0), "fresh snapshot is served");
        require(!RuntimeStatusCache.usable(1000, 5000, 900, 2250, 6250, 0), "expired snapshot is refetched");
        require(!RuntimeStatusCache.usable(1000, 5000, 900, 1500, 4000, 0), "wall clock moved back");
        // A change that landed while the snapshot was being read must win.
        require(!RuntimeStatusCache.usable(1000, 5000, 900, 1100, 5100, 950), "change during the read");
        require(!RuntimeStatusCache.usable(1000, 5000, 900, 1100, 5100, 900), "change in the same millisecond");
        require(!RuntimeStatusCache.usable(1000, 5000, 900, 1100, 5100, 1050), "change after the snapshot");
        require(RuntimeStatusCache.usable(1000, 5000, 950, 1100, 5100, 900), "read started after the change");
        require(!RuntimeStatusCache.usable(1000, 5000, 900, 1100, 5100, Long.MAX_VALUE), "unreadable marker");
        require(!RuntimeStatusCache.usable(1000, 5000, 1200, 1100, 5100, 0), "corrupt start stamp");
        System.out.println("PASS: status cache rejects expired snapshots and any read that overlaps a change.");
    }
}
