package io.minclash.app;

import android.content.Context;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.concurrent.locks.ReentrantLock;

/** A short-lived display snapshot shared by the overview, tile, and notification process. */
final class RuntimeStatusCache {
    static final long FRESH_MS = 1250;
    private static final long MAX_SIZE = 16384;
    private static final ReentrantLock LOCAL = new ReentrantLock();
    private static boolean notificationSupported;

    static Module.Status read(Context context) throws Exception {
        return read(context, false);
    }

    static Module.Status notification(Context context) throws Exception {
        return read(context, true);
    }

    private static Module.Status read(Context context, boolean notification) throws Exception {
        LOCAL.lockInterruptibly();
        try { return readShared(context, notification); }
        finally { LOCAL.unlock(); }
    }

    /**
     * Always reads the module, never a snapshot, and stores the result for the other readers.
     * Skipping the store let the notification serve an older starting snapshot after the
     * overview had already shown the connection (A16).
     */
    static Module.Status refresh(Context context) throws Exception {
        LOCAL.lockInterruptibly();
        try {
            boolean fetch = false;
            try (RandomAccessFile file = new RandomAccessFile(path(context), "rw");
                 FileLock lock = file.getChannel().tryLock()) {
                if (lock != null) {
                    fetch = true;
                    return fresh(context, file, false);
                }
            } catch (IOException error) { if (fetch) throw error; }
            // Another process holds the cache. Its read may have begun before this one,
            // so it must neither be stored nor served once this newer read returns.
            Module.Status status = fresh(context, null, false);
            invalidate(context);
            return status;
        } finally { LOCAL.unlock(); }
    }

    private static Module.Status readShared(Context context, boolean notification) throws Exception {
        boolean fetch = false;
        try (RandomAccessFile file = new RandomAccessFile(path(context), "rw");
             FileLock lock = file.getChannel().tryLock()) {
            if (lock != null) {
                Module.Status status = cached(file, invalidated(context));
                if (status != null) {
                    if (!notification) return status;
                    notificationSupported = status.runtime.notificationRecovery();
                    if (!notificationSupported) return status;
                    if (status.runtime.notificationHeartbeat()) {
                        try {
                            Module.run(Module.Command.NOTIFICATION_HEARTBEAT, null);
                            return status;
                        } catch (Exception ignored) { }
                    }
                }
                fetch = true;
                return fresh(context, file, notification);
            }
        } catch (IOException error) { if (fetch) throw error; }
        return fresh(context, null, notification);
    }

    // A snapshot is usable while fresh and only if its read began after the last change.
    // Every process shares elapsedRealtime, so the marker works across processes.
    static boolean usable(long written, long wallWritten, long started, long now, long wallNow, long invalidated) {
        long elapsed = now - written;
        long wall = wallNow - wallWritten;
        return elapsed >= 0 && elapsed < FRESH_MS && wall >= 0 && wall < FRESH_MS
            && started <= written && started > invalidated;
    }

    private static Module.Status cached(RandomAccessFile file, long invalidated) {
        try {
            if (file.length() < Long.BYTES * 3 || file.length() > MAX_SIZE) return null;
            long written = file.readLong();
            long wallWritten = file.readLong();
            long started = file.readLong();
            if (!usable(written, wallWritten, started, SystemClock.elapsedRealtime(), System.currentTimeMillis(), invalidated)) {
                return null;
            }
            return Module.parseStatus(file.readUTF());
        } catch (IOException ignored) {
            return null;
        }
    }

    private static Module.Status fresh(Context context, RandomAccessFile file, boolean notification) throws Exception {
        long started = SystemClock.elapsedRealtime();
        String output = Module.run(notification && notificationSupported
            ? Module.Command.STATUS_NOTIFICATION : Module.Command.STATUS, null);
        Module.Status status = Module.parseStatus(output);
        if (notification) notificationSupported = status.runtime.notificationRecovery();
        // A change during this read may have been missed: return it, but never cache it.
        if (file != null && started > invalidated(context)) {
            try {
                file.seek(0);
                file.setLength(0);
                file.writeLong(SystemClock.elapsedRealtime());
                file.writeLong(System.currentTimeMillis());
                file.writeLong(started);
                file.writeUTF(output);
            } catch (IOException ignored) { }
        }
        return status;
    }

    /** Whether a change was recorded at or after this elapsedRealtime. Unreadable means yes. */
    static boolean changedSince(Context context, long elapsed) {
        return invalidated(context) >= elapsed;
    }

    // Unreadable means unknown: treat every snapshot as stale.
    private static long invalidated(Context context) {
        File marker = marker(context);
        if (!marker.exists()) return 0;
        try (RandomAccessFile file = new RandomAccessFile(marker, "r")) {
            return file.length() == Long.BYTES ? file.readLong() : Long.MAX_VALUE;
        } catch (IOException | RuntimeException unreadable) {
            return Long.MAX_VALUE;
        }
    }

    static void invalidate(Context context) {
        // Always record the change, even while another read holds the cache lock.
        try (RandomAccessFile file = new RandomAccessFile(marker(context), "rw")) {
            file.seek(0);
            file.writeLong(SystemClock.elapsedRealtime());
            file.setLength(Long.BYTES);
        } catch (IOException | RuntimeException ignored) { }
        if (!LOCAL.tryLock()) return;
        try (RandomAccessFile file = new RandomAccessFile(path(context), "rw");
             FileLock lock = file.getChannel().tryLock()) {
            if (lock != null) file.setLength(0);
        } catch (IOException | RuntimeException ignored) { }
        finally { LOCAL.unlock(); }
    }

    private static File path(Context context) { return new File(context.getCacheDir(), "runtime-status"); }
    private static File marker(Context context) { return new File(context.getCacheDir(), "runtime-status-changed"); }
    private RuntimeStatusCache() {}
}
