package io.minclash.app;

import java.util.Objects;

/** State of the default network only. A late loss for the old network is irrelevant. */
final class NetworkChanges<N, P> {
    enum Transport {
        WIFI, MOBILE, ETHERNET, UNKNOWN;

        static Transport classify(boolean internet, boolean vpn, boolean wifi, boolean mobile, boolean ethernet) {
            if (!internet || vpn || (wifi ? 1 : 0) + (mobile ? 1 : 0) + (ethernet ? 1 : 0) != 1) return UNKNOWN;
            return wifi ? WIFI : mobile ? MOBILE : ETHERNET;
        }
    }

    record Route(long generation, Transport transport) {}
    private volatile Route route = new Route(0, Transport.UNKNOWN);
    Route route() { return route; }

    boolean transport(N network, Transport type) {
        if (!Objects.equals(current, network) || route.transport() == type) return false;
        route = new Route(route.generation() + 1, type);
        return true;
    }

    private N current;
    private P properties;

    boolean current(N network) { return Objects.equals(current, network); }

    boolean available(N network) {
        if (Objects.equals(current, network)) return false;
        route = new Route(route.generation() + 1, Transport.UNKNOWN);
        current = network;
        properties = null;
        return true;
    }

    boolean properties(N network, P value) {
        boolean changed = available(network) || !Objects.equals(properties, value);
        properties = value;
        return changed;
    }

    boolean lost(N network) {
        if (!Objects.equals(current, network)) return false;
        route = new Route(route.generation() + 1, Transport.UNKNOWN);
        current = null;
        properties = null;
        return true;
    }
}
