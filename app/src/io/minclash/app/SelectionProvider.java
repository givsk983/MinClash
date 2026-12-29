package io.minclash.app;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Only the UI process edits MainActivity preferences. Never acquire the
 * routing lock here: the caller already owns it, possibly in another process. */
public final class SelectionProvider extends ContentProvider {
    private static Uri uri(Context context) {
        return Uri.parse("content://" + context.getPackageName() + ".selections");
    }

    static boolean remote(Context context) {
        return !context.getPackageName().equals(Application.getProcessName());
    }

    static void remember(Context context, String primary, String group, String option) throws Exception {
        if (!remote(context)) {
            SelectorMemory.save(context, primary, group, option);
            return;
        }
        Bundle data = new Bundle();
        data.putString("primary", primary);
        data.putString("option", option);
        request(context, "remember", group, data);
    }

    static void pending(Context context) throws IOException {
        if (remote(context)) request(context, "pending", null, null);
        else SelectorMemory.markPending(context);
    }

    static boolean recoverBackup(Context context) throws IOException {
        return request(context, "recover", null, null).getBoolean("value");
    }

    static boolean flag(Context context, String key) {
        if (!remote(context)) return context.getSharedPreferences("MainActivity", 0).getBoolean(key, false);
        try { return request(context, "flag", key, null).getBoolean("value"); }
        catch (IOException | RuntimeException unavailable) { return false; }
    }

    private static Bundle request(Context context, String method, String arg, Bundle data) throws IOException {
        Bundle reply = context.getContentResolver().call(uri(context), method, arg, data);
        if (reply == null || !reply.getBoolean("ok")) throw new IOException("无法同步节点设置，请重试。");
        return reply;
    }

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle data) {
        Context context = getContext();
        Bundle result = new Bundle();
        try {
            switch (method) {
                case "remember" -> SelectorMemory.save(context, data.getString("primary"), arg, data.getString("option"));
                case "pending" -> SelectorMemory.markPending(context);
                case "recover" -> result.putBoolean("value", new BackupStore(context).recoverPending());
                case "flag" -> {
                    if (!ExperimentalFeatures.KEY.equals(arg) && !MainActivity.ROOT_INVENTORY.equals(arg)) return result;
                    result.putBoolean("value", context.getSharedPreferences("MainActivity", 0).getBoolean(arg, false));
                }
                default -> { return result; }
            }
            result.putBoolean("ok", true);
        } catch (Exception failure) { result.putBoolean("ok", false); }
        return result;
    }

    // A mixed subscription can have more saved selectors than one Binder transaction.
    static String choices(Context context) throws IOException {
        if (!remote(context)) return SelectorMemory.choices(context);
        try (InputStream input = context.getContentResolver().openInputStream(uri(context));
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            if (input == null) throw new IOException("无法读取节点设置。");
            byte[] buf = new byte[8192];
            for (int n; (n = input.read(buf)) != -1;) bytes.write(buf, 0, n);
            return bytes.toString("UTF-8");
        }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException();
        return openPipeHelper(uri, "application/json", null, SelectorMemory.choices(getContext()),
            (fd, path, mime, options, json) -> {
                try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
                    out.write(json.getBytes(StandardCharsets.UTF_8));
                } catch (IOException disconnected) { /* caller closed the pipe */ }
            });
    }

    @Override public String getType(Uri uri) { return "application/json"; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
