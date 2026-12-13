package io.minclash.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/** Lifecycle-bound, coalesced network updates; the Root supervisor recovers independently. */
final class NetworkObserver implements AutoCloseable {
    private final ConnectivityManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private boolean registered;
    private final NetworkChanges<Network, LinkProperties> changes = new NetworkChanges<>();
    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            if (changes.available(network)) dispatch();
        }
        @Override public void onLost(Network network) {
            if (changes.lost(network)) dispatch();
        }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            if (changes.properties(network, properties)) dispatch();
        }
    };

    NetworkObserver(Context context, Runnable changed) {
        manager = context.getSystemService(ConnectivityManager.class);
        this.changed = changed;
        try {
            // Both callers already sample on start. Do not mistake Android's initial
            // callback for a handoff and launch another burst of Root status probes.
            Network current = manager.getActiveNetwork();
            if (current != null) changes.properties(current, manager.getLinkProperties(current));
        } catch (SecurityException | IllegalArgumentException ignored) { }
        try {
            manager.registerDefaultNetworkCallback(callback, main);
            registered = true;
        } catch (SecurityException | IllegalArgumentException error) {
            Log.w("MinClash", "Network callbacks unavailable; retaining status polling", error);
        }
    }

    private void dispatch() {
        main.removeCallbacks(changed);
        if (registered) main.post(changed);
    }

    @Override public void close() {
        main.removeCallbacks(changed);
        if (!registered) return;
        registered = false;
        try { manager.unregisterNetworkCallback(callback); }
        catch (IllegalArgumentException ignored) { }
    }
}
