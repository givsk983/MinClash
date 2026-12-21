package io.minclash.dnslab;

import android.os.IBinder;
import android.os.Process;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.TreeSet;

/**
 * Root-only Android 14 experiment. One virtual netId, no interface, routes or default
 * network changes. The supervisor owns stdin. EOF removes all state created here.
 */
public final class ResolverNetwork {
    private final int id;
    private final Object netd;
    private final Object dns;
    private final TreeSet<Integer> active = new TreeSet<>();
    private boolean network, cache;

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
        call(config,"setNetworkType",1);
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
        set(params,"baseTimeoutMsec",3000);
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
        try {
            for (int uid : new TreeSet<>(active)) change(uid,false);
        } finally {
            // Keep DNS configured until the UID association is gone.
            if (network) call(netd,"networkDestroy",id);
            if (cache) call(dns,"destroyNetworkCache",id);
        }
    }

    private static void describe(Class<?> c) {
        for (Method method : c.getMethods())
            if (method.getName().matches("network.*|.*Cache|set.*|.*Resolver.*")) System.out.println(method);
    }

    public static void main(String[] args) {
        try { execute(args); }
        catch (Throwable error) { error.printStackTrace(System.out); System.exit(1); }
    }
    private static int fixtureUid(String suffix) throws Exception {
        var lines = java.nio.file.Files.readAllLines(java.nio.file.Paths.get("/data/system/packages.list"));
        String pkg = "io.minclash.dnslab." + suffix;
        int uid = -1;
        for (String line : lines) if (line.startsWith(pkg+" ")) uid = Integer.parseInt(line.split(" ")[1]);
        int matches = 0;
        for (String line : lines) if (line.split(" ")[1].equals(Integer.toString(uid))) matches++;
        if (uid < 10000 || uid >= 20000 || matches != 1) throw new SecurityException("missing or shared test UID");
        return uid;
    }

    private static int respond(byte[] data,int n,int answer,int ttl) {
        int pos=12;
        if (n < 22 || data[5]!=1 || data[12]<4 || data[12]>48) return 0;
        pos += 1+data[pos];
        if (pos+10>n || !new String(data,13,3).equals("mc-") || data[pos]!=4
            || !new String(data,pos+1,4).equals("test") || data[pos+5]!=0) return 0;
        int kind=data[pos+7]&255;
        if (answer!=99) System.out.println("UPSTREAM "+answer+" "+new String(data,13,data[12])+" "+kind);
        data[2]=(byte)0x81;
        data[3]=(byte)(answer==0 ? 0x82 : 0x80);
        java.util.Arrays.fill(data,6,12,(byte)0);
        int size = pos+10;
        if (answer!=0 && kind==1) {
            data[7]=1;
            byte[] record = {(byte)192,12,0,1,0,1,0,0,0,(byte)ttl,0,4,(byte)192,0,2,(byte)answer};
            System.arraycopy(record,0,data,size,record.length);
            size+=record.length;
        }
        return size;
    }
    // Probe accepts only a single synthetic .test question and reconstructs the
    // validated A result with zero TTL. Other record types return no data.
    static int relay(byte[] data,int length) throws Exception {
        byte[] question=data.clone();
        if (respond(question,length,99,0)==0) return 0;
        try (var udp = new java.net.DatagramSocket()) {
            udp.connect(java.net.InetAddress.getByName("127.0.0.54"),53);
            udp.setSoTimeout(1500);
            udp.send(new java.net.DatagramPacket(data,length));
            byte[] buf=new byte[4096];
            var response=new java.net.DatagramPacket(buf,buf.length);
            udp.receive(response);
            int n=response.getLength();
            if(n<12 || buf[0]!=data[0] || buf[1]!=data[1]) return 0;
            int ip=0;
            if ((buf[3]&15)==0 && buf[7]==1 && buf[n-4]==(byte)192 && buf[n-3]==0 && buf[n-2]==2
                && (buf[n-1]==11 || buf[n-1]==12)) ip=buf[n-1];
            if (data[data[12]+20]==28 && (buf[3]&15)==0) ip=99;
            return respond(data,length,ip,0);
        } catch(java.net.SocketTimeoutException e) { return respond(data,length,0,0); }
    }
    private static volatile int exit = 11;
    private static java.net.DatagramSocket fixture(String address, int fixed) throws Exception {
        var socket = new java.net.DatagramSocket(53,java.net.InetAddress.getByName(address));
        Thread thread = new Thread(() -> {
            try {
                while (!socket.isClosed()) {
                    byte[] data = new byte[1500];
                    var packet = new java.net.DatagramPacket(data,data.length);
                    socket.receive(packet);
                    int size=fixed==-1 ? relay(data,packet.getLength()) :
                        respond(data,packet.getLength(),fixed==0 ? exit : fixed,fixed==0 ? 0 : 90);
                    if (size==0) continue;
                    packet.setLength(size);
                    socket.send(packet);
                }
            } catch (Exception e) { if (!socket.isClosed()) e.printStackTrace(System.out); }
        });
        thread.setDaemon(true);
        thread.start();
        return socket;
    }

    // A closed test proxy. Only the lab DNS endpoint is accepted. No external dial.
    static java.net.ServerSocket socks(int answer) throws Exception {
        var listener = new java.net.ServerSocket(15440+answer,8,java.net.InetAddress.getByName("127.0.0.1"));
        var thread = new Thread(() -> {
            while (!listener.isClosed()) {
                try (var sock=listener.accept()) {
                    sock.setSoTimeout(3000);
                    var in=new java.io.DataInputStream(sock.getInputStream());
                    var out=new java.io.DataOutputStream(sock.getOutputStream());
                    if (in.readUnsignedByte()!=5) continue;
                    in.readFully(new byte[in.readUnsignedByte()]);
                    out.write(new byte[]{5,0});
                    if(in.readUnsignedByte()!=5 || in.readUnsignedByte()!=1 || in.readUnsignedByte()!=0) continue;
                    int kind=in.readUnsignedByte();
                    byte[] ip=new byte[kind==1?4:kind==3?in.readUnsignedByte():16];
                    in.readFully(ip);
                    if (!(kind==1 && Arrays.equals(ip,new byte[]{127,0,0,59}) ||
                          kind==3 && new String(ip).equals("127.0.0.59")) || in.readUnsignedShort()!=53) {
                        System.out.println("Rejected SOCKS destination type="+kind);
                        continue;
                    }
                    out.write(new byte[]{5,0,0,1,127,0,0,1,0,0});
                    int n=in.readUnsignedShort();
                    if (n>1500 || n<22) continue;
                    byte[] data=new byte[1600];
                    in.readFully(data,0,n);
                    int size=respond(data,n,answer,0);
                    if (size==0) continue;
                    out.writeShort(size);
                    out.write(data,0,size);
                } catch(Exception e) { if(!listener.isClosed()) System.out.println(e); }
            }
        });
        thread.setDaemon(true);
        thread.start();
        return listener;
    }

    static void select(String node) throws Exception {
        request("PUT /proxies/Private",node);
        // Only the dedicated test core. Never flush the running phone resolver.
        request("POST /cache/dns/flush",node);
    }

    static void request(String method,String node) throws Exception {
        try (var socket=new android.net.LocalSocket()) {
            socket.connect(new android.net.LocalSocketAddress("/data/local/tmp/mc-dnslab-64520/ctl",
                android.net.LocalSocketAddress.Namespace.FILESYSTEM));
            socket.setSoTimeout(3000);
            String body="{\"name\":\""+node+"\"}";
            socket.getOutputStream().write((method+" HTTP/1.0\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: "+body.length()+"\r\n\r\n"+body).getBytes());
            String result=new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine();
            if(result==null || !result.contains(" 20")) throw new IllegalStateException(result);
        }
    }

    private static void phone(boolean proxy) throws Exception {
        int a=fixtureUid("a"), b=fixtureUid("b");
        if (a==b) throw new SecurityException();
        ResolverNetwork ordinary=new ResolverNetwork(64521), personal=new ResolverNetwork(64520);
        try (var proxyA=proxy ? socks(11) : null; var proxyB=proxy ? socks(12) : null;
             var first=fixture("127.0.0.56",proxy ? -1 : 0); var second=fixture("127.0.0.55",10)) {
            try {
                if (proxy) select("labA");
                ordinary.open("127.0.0.55");
                personal.open("127.0.0.56");
                ordinary.change(b,true);
                ordinary.change(a,true);
                System.out.println("READY "+a+" "+b);
                var input = new BufferedReader(new InputStreamReader(System.in));
                for (String cmd; (cmd=input.readLine())!=null;) {
                    if (cmd.equals("quit")) break;
                    if (cmd.equals("split")) {
                        ordinary.change(a,false);
                        personal.change(a,true);
                    } else if (cmd.equals("join")) {
                        personal.change(a,false);
                        ordinary.change(a,true);
                    } else if (cmd.equals("switch")) exit=12;
                    else if (cmd.equals("fail")) exit=0;
                    else if (cmd.equals("recover")) exit=11;
                    else throw new IllegalArgumentException();
                    if (proxy) select(exit==0 ? "REJECT" : exit==11 ? "labA" : "labB");
                    System.out.println("OK "+cmd);
                }
            } finally {
                try { personal.close(); } finally { ordinary.close(); }
                System.out.println("CLOSED");
            }
        }
    }

    private static void execute(String[] args) throws Exception {
        if (Process.myUid()==0 && args.length==1 && (args[0].equals("fixtures") || args[0].equals("proxy"))) { phone(args[0].equals("proxy")); return; }
        if (Process.myUid() != 0 || (args.length > 0 && !android.os.Build.HARDWARE.startsWith("ranchu")))
            throw new SecurityException("root emulator only");
        ResolverNetwork control = new ResolverNetwork(64520);
        if (args.length == 0) {
            describe(control.netd.getClass());
            describe(control.dns.getClass());
            for (String name : Arrays.asList("NativeNetworkConfig","UidRangeParcel","netd.aidl.NativeUidRangeConfig","ResolverParamsParcel")) {
                Class<?> type = api(name);
                System.out.println(Arrays.toString(type.getFields()));
                for (Class<?> nested : type.getClasses()) describe(nested);
            }
            return;
        }
        if (!args[0].equals("127.0.0.54") && !args[0].equals("192.0.2.53"))
            throw new IllegalArgumentException("test DNS only");
        try {
            control.open(args[0]);
            System.out.println("READY");
            BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
            for (String line; (line = input.readLine()) != null; ) {
                if (line.equals("quit")) break;
                if (line.equals("flush")) call(control.dns,"flushNetworkCache",control.id);
                else if (line.startsWith("+") || line.startsWith("-"))
                    control.change(Integer.parseInt(line.substring(1)),line.startsWith("+"));
                else throw new IllegalArgumentException("unexpected command");
                System.out.println("OK " + line);
            }
        } finally {
            control.close();
        }
        System.out.println("CLOSED");
    }
}
