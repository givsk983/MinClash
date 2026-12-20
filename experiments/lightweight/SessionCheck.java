package io.minclash.app;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONObject;

/** No App process or storage access. The bootstrap bounds execution time. */
public final class SessionCheck {
    private static final String DATA = "/data/adb/minclash/";
    private static String request(String method, String path, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String header = method + " " + path + " HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n"
            + "Content-Type: application/json\r\nContent-Length: " + bytes.length + "\r\n\r\n";
        try (LocalSocket socket = new LocalSocket()) {
            socket.connect(new LocalSocketAddress(DATA + "control.sock", LocalSocketAddress.Namespace.FILESYSTEM));
            socket.setSoTimeout(2500);
            socket.getOutputStream().write(header.getBytes(StandardCharsets.US_ASCII));
            if (bytes.length != 0) socket.getOutputStream().write(bytes);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = socket.getInputStream().read(buffer)) != -1) {
                if (out.size() + n > 4194304) throw new IOException();
                out.write(buffer, 0, n);
            }
            return ControlResponse.body(out.toString("UTF-8"), false);
        }
    }

    static JSONObject selections(JSONObject groups, JSONObject saved) throws Exception {
        JSONObject result = new JSONObject();
        for (Iterator<String> keys = groups.keys(); keys.hasNext();) {
            JSONObject group = groups.getJSONObject(keys.next());
            if (!"Selector".equals(group.optString("type")) || group.optBoolean("hidden")) continue;
            String name = group.getString("name"), now = group.optString("now");
            String target = saved == null ? now : saved.optString(name, "");
            if (target.isEmpty() || saved != null && target.equals(now)) continue;
            JSONArray all = group.optJSONArray("all");
            if (all == null) continue;
            for (int i = 0; i < all.length(); i++) {
                if (target.equals(all.getString(i))) { result.put(name, target); break; }
            }
        }
        return result;
    }

    static boolean protectedSession(JSONObject status) throws Exception {
        JSONObject policy = status.getJSONObject("policy");
        JSONArray apps = policy.optJSONArray("apps");
        boolean required = policy.getBoolean("strictDns") || apps != null && apps.length() > 0;
        return !required || status.getBoolean("firewall") && status.getBoolean("binding")
            && status.getBoolean("corePolicy") && !status.getBoolean("privateDNSConflict");
    }

    private static JSONObject groups() throws Exception {
        return new JSONObject(request("GET", "/group", "")).getJSONObject("proxies");
    }

    private static String read(Path path) throws Exception {
        if (Files.isSymbolicLink(path) || Files.size(path) > 1048576) throw new IOException();
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).trim();
    }

    public static void main(String[] args) {
        try {
            execute(args);
        } catch (Exception | LinkageError failure) {
            // Never log a controller response, group name or configuration.
            System.err.println("SessionCheck: " + failure.getClass().getSimpleName());
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (frame.getClassName().startsWith("io.minclash.")) System.err.println(frame);
            }
            System.exit(1);
        }
    }

    private static void execute(String[] args) throws Exception {
        if ("capture".equals(args[0])) {
            System.out.println(selections(groups(), null));
            return;
        }
        if ("policy".equals(args[0])) {
            String line = new java.io.BufferedReader(new java.io.InputStreamReader(System.in, "UTF-8")).readLine();
            if (!protectedSession(new JSONObject(line))) throw new IOException();
            return;
        }
        if (!"verify".equals(args[0]) || !args[1].matches("[0-9a-f]{64}")) throw new IOException();
        Path mode = java.nio.file.Paths.get(DATA + "mode");
        if (Files.exists(mode) && !read(mode).equalsIgnoreCase(
                new JSONObject(request("GET", "/configs", "")).getString("mode"))) throw new IOException();
        Path record = java.nio.file.Paths.get(DATA + "runtime/choices-" + args[1]);
        if (!Files.exists(record)) return;
        JSONObject previous = new JSONObject(read(record));
        JSONObject changes = selections(groups(), previous);
        for (Iterator<String> keys = changes.keys(); keys.hasNext();) {
            String group = keys.next();
            request("PUT", "/proxies/" + Uri.encode(group), new JSONObject().put("name", changes.getString(group)).toString());
        }
        if (changes.length() > 0 && selections(groups(), previous).length() > 0) throw new IOException();
    }
}
