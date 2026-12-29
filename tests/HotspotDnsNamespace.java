package io.minclash.app;

import android.system.Os;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

// Run only via unshare -n on a root test device. No netd Binder calls.
public final class HotspotDnsNamespace {
    static final String IP = "127.42.0.54", PORT = "53456";
    static final byte[] QUERY = {18,52,1,0,0,1,0,0,0,0,0,0,1,'h',4,'t','e','s','t',0,0,1,0,1};

    static Process dns(boolean personal) throws Exception {
        var args = new java.util.ArrayList<>(java.util.Arrays.asList(
            "/system/bin/dnsmasq", "-d", "-C", "/dev/null", "-R", "-h",
            "-A", "/h.test/192.0.2." + (personal ? 2 : 1)));
        if (personal) java.util.Collections.addAll(args, "-z", "-a", IP, "-p", PORT);
        return new ProcessBuilder(args).redirectErrorStream(true).start();
    }

    static void check(String address, int port, int expected) throws Exception {
        var dst = new InetSocketAddress(address, port);
        try (var udp = new DatagramSocket()) {
            udp.setSoTimeout(1500);
            udp.connect(dst);
            udp.send(new DatagramPacket(QUERY, QUERY.length, dst));
            var reply = new DatagramPacket(new byte[512], 512);
            udp.receive(reply);
            verify(reply.getData(), reply.getLength(), expected);
        }
        try (var tcp = new Socket()) {
            tcp.connect(dst, 1500);
            tcp.setSoTimeout(1500);
            var out = new DataOutputStream(tcp.getOutputStream());
            out.writeShort(QUERY.length);
            out.write(QUERY);
            var in = new DataInputStream(tcp.getInputStream());
            byte[] reply = new byte[in.readUnsignedShort()];
            in.readFully(reply);
            verify(reply, reply.length, expected);
        }
    }

    static void verify(byte[] reply, int len, int expected) {
        if (len != QUERY.length + 16 || reply[0]!=18 || reply[1]!=52 || reply[7]!=1 ||
                reply[len-4]!=(byte)192 || reply[len-3]!=0 || reply[len-2]!=2 || reply[len-1]!=expected)
            throw new AssertionError("wrong DNS answer for path " + expected);
    }

    static void loseNat() throws Exception {
        for (String proto : new String[]{"udp","tcp"}) {
            if (ResolverNetwork.iptables(new String[]{"/system/bin/iptables","-w","2","-t","nat",
                    "-D","OUTPUT","-o","lo","-d",IP+"/32","-p",proto,"--dport","53",
                    "-j","DNAT","--to-destination",IP+":"+PORT})!=0)
                throw new AssertionError("cannot simulate missing NAT");
        }
        var dst = new InetSocketAddress(IP, 53);
        try (var udp = new DatagramSocket()) {
            udp.setSoTimeout(1500);
            udp.connect(dst);
            udp.send(new DatagramPacket(QUERY, QUERY.length, dst));
            udp.receive(new DatagramPacket(new byte[512], 512));
            throw new AssertionError("UDP leaked");
        } catch (IOException e) {
            if (!(e instanceof PortUnreachableException) && !permissionDenied(e)) throw e;
        }
        try (var tcp = new Socket()) {
            tcp.connect(dst, 1500);
            throw new AssertionError("TCP leaked");
        } catch (IOException e) {
            if (!(e instanceof ConnectException) && !permissionDenied(e)) throw e;
        }
        check("127.0.0.1", 53, 1);
        System.out.println("PASS missing NAT rejects private UDP/TCP, ordinary DNS intact");
    }

    static boolean permissionDenied(IOException e) {
        return e.getCause() instanceof android.system.ErrnoException errno &&
                errno.errno == android.system.OsConstants.EPERM;
    }

    static void withDns(boolean personal, ResolverNetwork.Session body) throws Exception {
        Process child = dns(personal);
        try {
            for (int i=0; ; i++) {
                if (!child.isAlive()) throw new AssertionError("dnsmasq startup failed");
                try {
                    check(personal ? IP : "127.0.0.1", personal ? Integer.parseInt(PORT) : 53, personal ? 2 : 1);
                    break;
                } catch (IOException pending) {
                    if (i>=5) throw pending;
                    Thread.sleep(30);
                }
            }
            body.run();
        } finally {
            child.destroyForcibly().waitFor();
        }
    }

    public static void main(String[] args) throws Exception {
        String ns = Os.readlink("/proc/self/ns/net");
        if (args.length!=2 || !args[0].startsWith("net:[") || ns.equals(args[0]) ||
                ns.equals(Os.readlink("/proc/1/ns/net")) || !args[1].matches("/data/local/tmp/h06[.][a-zA-Z0-9]+"))
            throw new SecurityException("requires a fresh network namespace");
        var dir = Paths.get(args[1]);
        try (var udp = new DatagramSocket(53, InetAddress.getByName(IP));
             var tcp = new ServerSocket(53, 5, InetAddress.getByName(IP))) {
            Process old = dns(false);
            try {
                if (!old.waitFor(2, TimeUnit.SECONDS) || old.exitValue()==0 ||
                        !new String(readError(old)).contains("Address already in use"))
                    throw new AssertionError("expected old listener collision");
            } finally { old.destroyForcibly(); }
        }
        System.out.println("PASS old loopback :53 blocks wildcard dnsmasq");
        var mapping = new ResolverNetwork.Mapping(dir, ResolverNetwork::iptables);
        ResolverNetwork.Session both = () -> {
            check(IP, 53, 2);
            check("127.0.0.1", 53, 1);
        };
        withDns(true, () -> mapping.serve(IP, PORT, () -> withDns(false, () -> {
            both.run();
            loseNat();
        })));
        withDns(false, () -> {
            withDns(true, () -> mapping.serve(IP, PORT, both));
            check(IP, 53, 1);
        });
        if (Files.exists(dir.resolve("system-dns.nat"))) throw new AssertionError("journal remains");
        System.out.println("PASS both startup orders, private and ordinary UDP/TCP answers, cleanup");
    }

    static byte[] readError(Process child) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var stream = child.getInputStream();
        for (int b; (b=stream.read())!=-1;) bytes.write(b);
        return bytes.toByteArray();
    }
}
