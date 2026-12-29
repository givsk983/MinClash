package io.minclash.app;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.Looper;

/** Read-only app_process comparison with the actual launcher resolver on a test phone. */
public final class AndroidLauncherCheck {
    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Object instance = thread.getMethod("systemMain").invoke(null);
        Context system = (Context) thread.getMethod("getSystemContext").invoke(instance);
        Context context = new ContextWrapper(system) {
            @Override public String getPackageName() { return "io.minclash.app"; }
        };
        var packages = context.getPackageManager();
        packages.getPackageInfo(context.getPackageName(), 0);
        var launch = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(context.getPackageName());
        boolean missing = packages.queryIntentActivities(launch, 0).isEmpty();
        if (missing != (LauncherIcon.selected(context) == null)) throw new AssertionError();
        if (LauncherIcon.current(context) == null) throw new AssertionError();
        System.out.println("PASS: picker matches Android launcher availability, missing=" + missing);
    }
}
