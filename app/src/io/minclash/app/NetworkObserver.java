package io.minclash.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/** Lifecycle-bound, coalesced network updates; the Root supervisor recovers independently. */
final class NetworkObserver implements AutoCloseable {
    private final ConnectivityManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private final Runnable handoff;
    private volatile boolean registered;
    NetworkChanges.Route route() { return registered ? changes.route() : null; }
    private final NetworkChanges<Network, LinkProperties> changes = new NetworkChanges<>();
    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            if (registered && changes.available(network)) {
                // Android follows availability with capabilities. Do not query
                // synchronous network state while processing a handoff.
                if (handoff != null) handoff.run();
                dispatch();
            }
        }
        @Override public void onLost(Network network) {
            if (registered && changes.lost(network)) {
                if (handoff != null) handoff.run();
                dispatch();
            }
        }
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
            if (registered && handoff != null && changes.transport(network, classify(caps))) handoff.run();
        }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            if (registered && changes.current(network) && changes.properties(network, properties)) dispatch();
        }
    };

    private static NetworkChanges.Transport classify(NetworkCapabilities caps) {
        if (caps == null) return NetworkChanges.Transport.UNKNOWN;
        return NetworkChanges.Transport.classify(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN), caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR), caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    NetworkObserver(Context context, Runnable changed) { this(context, changed, null); }

    NetworkObserver(Context context, Runnable changed, Runnable handoff) {
        this.handoff = handoff;
        manager = context.getSystemService(ConnectivityManager.class);
        this.changed = changed;
        try {
            // Both callers already sample on start. Do not mistake Android's initial
            // callback for a handoff and launch another burst of Root status probes.
            Network current = manager.getActiveNetwork();
            if (current != null) {
                changes.properties(current, manager.getLinkProperties(current));
                if (handoff != null) changes.transport(current, classify(manager.getNetworkCapabilities(current)));
            }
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
