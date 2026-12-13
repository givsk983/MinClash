package io.minclash.app;

import java.util.Objects;

/** State of the default network only. A late loss for the old network is irrelevant. */
final class NetworkChanges<N, P> {
    private N current;
    private P properties;

    boolean available(N network) {
        if (Objects.equals(current, network)) return false;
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
        current = null;
        properties = null;
        return true;
    }
}
