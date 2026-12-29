package io.minclash.app;

import android.os.IBinder;
import android.os.Process;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.TreeSet;

/**
 * Root resolver helper for the Android netd parcel API. One virtual netId, no interface, routes or default
 * network changes. The supervisor owns stdin. EOF removes all state created here.
 */
public final class ResolverNetwork {
    private final int id;
    private final Object netd;
    private final Object dns;
    private final TreeSet<Integer> active = new TreeSet<>();
    private boolean network, cache;
    private final IBinder netBinder;

    private static Class<?> api(String type) throws ClassNotFoundException {
        try { return Class.forName("android.net.connectivity.android.net." + type); }
        catch (ClassNotFoundException missing) { return Class.forName("android.net." + type); }
    }

    private static Object service(String name, String type) throws Exception {
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
            .getMethod("getService", String.class).invoke(null, name);
        if (binder == null) throw new IllegalStateException("missing " + name);
        return api(type + "$Stub")
            .getMethod("asInterface", IBinder.class).invoke(null,binder);
    }

    private static Object call(Object object, String name, Object... args) throws Exception {
        for (Method m : object.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                return m.invoke(object,args);
            }
        }
        throw new NoSuchMethodException(name);
    }

    private ResolverNetwork(int id) throws Exception {
        this.id = id;
        netd = service("netd", "INetd");
        dns = service("dnsresolver", "IDnsResolver");
        netBinder = (IBinder)call(netd,"asBinder");
    }

    private static Object builder(String type) throws Exception {
        return api(type + "$Builder").getConstructor().newInstance();
    }

    private static void set(Object obj, String field, Object value) throws Exception {
        obj.getClass().getField(field).set(obj,value);
    }

    private void open(String server) throws Exception {
        Object config = builder("NativeNetworkConfig");
        call(config,"setNetId",id);
        call(config,"setNetworkType",1); // NativeNetworkType.VIRTUAL
        call(config,"setSecure",true);
        call(config,"setVpnType",1);
        call(netd,"networkCreate",call(config,"build"));
        network = true;
        call(dns,"createNetworkCache",id);
        cache = true;
        Object params = api("ResolverParamsParcel").getConstructor().newInstance();
        set(params,"netId",id);
        set(params,"servers",new String[]{server});
        set(params,"domains",new String[0]);
        set(params,"tlsName","");
        set(params,"tlsServers",new String[0]);
        set(params,"sampleValiditySeconds",1800);
        set(params,"successThreshold",25);
        set(params,"minSamples",8);
        set(params,"maxSamples",64);
        set(params,"baseTimeoutMsec",5500);
        set(params,"retryCount",1);
        set(params,"transportTypes",new int[]{4});
        call(dns,"setResolverConfiguration",params);
    }

    private void change(int uid, boolean add) throws Exception {
        if (uid < 10000 || uid >= 20000) throw new IllegalArgumentException("test app UID required");
        Object range = builder("UidRangeParcel");
        call(range,"setStart",uid);
        call(range,"setStop",uid);
        Object item = call(range,"build");
        Object ranges = Array.newInstance(item.getClass(),1);
        Array.set(ranges,0,item);
        Object config = builder("netd.aidl.NativeUidRangeConfig");
        call(config,"setNetId",id);
        call(config,"setUidRanges",ranges);
        call(netd,add ? "networkAddUidRangesParcel" : "networkRemoveUidRangesParcel",call(config,"build"));
        if (add) active.add(uid); else active.remove(uid);
    }

    private void close() throws Exception {
        Exception failure = null;
        for (int uid : new TreeSet<>(active)) {
            try { change(uid,false); }
            catch (Exception e) { if (failure == null) failure = e; }
        }
        try { if (network) call(netd,"networkDestroy",id); }
        catch (Exception e) { if (failure == null) failure = e; }
        try { if (cache) call(dns,"destroyNetworkCache",id); }
        catch (Exception e) { if (failure == null) failure = e; }
        if (failure != null) throw failure;
    }


    private void sync(String request) throws Exception {
        // Only user 0 is represented by packages.list. Never guess a secondary
        // user's UID or bind a shared UID from an ordinary package-name rule.
        var names = new HashSet<String>();
        var included = new TreeSet<Integer>();
        var excluded = new HashSet<Integer>();
        for (String item : request.split(" ")) {
            if (item.startsWith("+")) included.add(Integer.valueOf(item.substring(1)));
            else if (item.startsWith("-")) excluded.add(Integer.valueOf(item.substring(1)));
            else if (!item.isEmpty()) names.add(item);
        }
        boolean conflict;
        try (var reader = new BufferedReader(new java.io.FileReader("/data/system/packages.list"))) {
            conflict = resolve(reader, names, included, excluded);
        }
        for (int uid : new TreeSet<>(active)) if (!included.contains(uid)) change(uid,false);
        for (int uid : included) if (!active.contains(uid)) change(uid,true);
        System.out.println(conflict ? "error uid" : "ready "+active.size());
    }

    static boolean resolve(BufferedReader reader, HashSet<String> names,
                           TreeSet<Integer> included, HashSet<Integer> excluded) throws Exception {
        var packages = new HashMap<Integer,HashSet<String>>();
        for (String line; (line=reader.readLine())!=null;) {
            var fields=line.trim().split("\\s+",3);
            if (fields.length < 2) continue;
            try {
                int uid=Integer.parseInt(fields[1]);
                packages.computeIfAbsent(uid, ignored -> new HashSet<>()).add(fields[0]);
            } catch (NumberFormatException malformed) { continue; }
        }
        boolean conflict = included.removeIf(uid -> uid < 10000 || uid >= 20000
            || !packages.containsKey(uid) || excluded.contains(uid));
        for (var entry : packages.entrySet()) {
            int uid = entry.getKey();
            boolean requested = false;
            for (String name : entry.getValue()) requested |= names.remove(name);
            if (!requested || excluded.contains(uid) || included.contains(uid)) continue;
            if (entry.getValue().size() != 1 || uid < 10000 || uid >= 20000) conflict = true;
            else included.add(uid);
        }
        return conflict || !names.isEmpty();
    }

    public static void main(String[] args) throws Exception {
        if (Process.myUid()!=0 || args.length!=1 || !args[0].startsWith("127."))
            throw new SecurityException();
        var input=new BufferedReader(new InputStreamReader(System.in));
        String request=input.readLine();
        if (request==null) return;
        // Creation is exclusive. Only tear down the network after successful
        // creation, never adopt another service's network on collision.
        var session=new ResolverNetwork(60000+new java.security.SecureRandom().nextInt(5000));
        try {
            session.open(args[0]);
            session.netBinder.linkToDeath(() -> System.exit(2),0);
            do {
                session.sync(request);
            } while ((request=input.readLine())!=null);
        } finally {
            if (session.netBinder.isBinderAlive()) session.close();
        }
    }
}
