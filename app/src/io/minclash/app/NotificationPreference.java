package io.minclash.app;

import java.io.File;
import java.io.InputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardCopyOption;

/** One UI writer, uncached readers in both processes. Publish only a fully synced value. */
final class NotificationPreference {
    // Independent of Root operations and downloads. One queue orders reads after saves.
    static final java.util.concurrent.ExecutorService IO = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final Object LOCK = new Object();
    private final File file;

    NotificationPreference(File directory) { this(directory, "notification-control"); }

    private NotificationPreference(File directory, String name) { file = new File(directory, name); }

    static NotificationPreference groupPicker(File directory) {
        return new NotificationPreference(directory, "notification-group-picker");
    }

    boolean enabled(boolean legacy) throws IOException {
        synchronized (LOCK) {
            // NIO readers allow the writer to replace the published file on Windows too.
            try (InputStream input = Files.newInputStream(file.toPath())) {
                int value = input.read();
                if ((value != '0' && value != '1') || input.read() != -1) {
                    throw new IOException("Invalid notification preference");
                }
                return value == '1';
            } catch (NoSuchFileException | FileNotFoundException missing) {
                if (file.exists()) throw missing;
                return legacy;
            }
        }
    }

    void setEnabled(boolean enabled) throws IOException {
        synchronized (LOCK) {
            File pending = new File(file.getPath() + ".tmp");
            try {
                try (FileOutputStream output = new FileOutputStream(pending)) {
                    output.write(enabled ? '1' : '0');
                    output.getFD().sync();
                }
                Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending.toPath());
            }
        }
    }
}
