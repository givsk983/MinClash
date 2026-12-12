package io.minclash.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Render through the same entry point used when the app applies a profile. */
public final class RenderProfile {
    public static void main(String[] args) throws Exception {
        byte[] source = Profile.normalize(Files.readAllBytes(Path.of(args[0])));
        Files.write(Path.of(args[1]), RoutingStore.render(new RoutingStore.State(source, Map.of())));
    }
}
