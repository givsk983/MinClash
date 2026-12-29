package io.minclash.app;

import java.io.BufferedReader;
import java.io.StringReader;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

public final class ResolverNetworkCheck {
    static void check(String name, Set<Integer> explicit, Set<Integer> excluded,
                      boolean conflict, Set<Integer> expected) throws Exception {
        String rows = "\nmalformed\nbad not-a-number\napp.one 10001 ignored\n"
            + "app.two 10001 ignored\napp.three\t10002 ignored\n";
        var result = new TreeSet<>(explicit);
        var names = new HashSet<String>();
        if (!name.isEmpty()) names.add(name);
        if (ResolverNetwork.resolve(new BufferedReader(new StringReader(rows)), names,
                result, new HashSet<>(excluded)) != conflict || !result.equals(expected))
            throw new AssertionError(name + " " + result);
    }

    static final class Rules implements ResolverNetwork.Firewall {
        final Set<String> installed = new HashSet<>();
        String fail = "";
        boolean active;

        public int run(String[] command) {
            String table = command[4], op = command[5], proto = command[12], key = table+proto;
            if (!Set.of("tcp","udp").contains(proto) || !Set.of("filter","nat").contains(table)
                    || !String.join(" ",command).equals(
                    "/system/bin/iptables -w 2 -t "+table+" "+op+" OUTPUT -o lo -d 127.2.3.4/32 -p "
                    +proto+" --dport 53 -j "+(table.equals("nat") ? "DNAT --to-destination 127.2.3.4:50001"
                        : "REJECT --reject-with icmp-port-unreachable")))
                throw new AssertionError("scope");
            if (fail.equals(op+key)) return 4;
            switch (op) {
                case "-C": return installed.contains(key) ? 0 : 1;
                case "-I":
                    if (!fail.equals("drop"+key) && !installed.add(key)) throw new AssertionError();
                    return 0;
                case "-D":
                    if (active || !installed.remove(key)) throw new AssertionError("unsafe delete");
                    return 0;
                default: throw new AssertionError(op);
            }
        }
    }

    static void mapping() throws Exception {
        var dir = Files.createTempDirectory("resolver-check");
        var journal = dir.resolve("system-dns.nat");
        var rules = new Rules();
        var mapping = new ResolverNetwork.Mapping(dir, rules);
        String ip = "127.2.3.4", port = "50001";
        ResolverNetwork.Session unexpected = () -> { throw new AssertionError("premature registration"); };
        for (String fault : new String[]{"-Cfilterudp", "-Ifiltertcp", "-Inatudp", "-Inattcp",
                "dropfilterudp", "dropnattcp", "collision"}) {
            rules.fail = fault;
            if (fault.equals("collision")) rules.installed.add("nattcp");
            try { mapping.serve(ip, port, unexpected); throw new AssertionError(fault); }
            catch (IOException expected) {}
            if (fault.equals("collision") && !rules.installed.remove("nattcp")) throw new AssertionError();
            if (!rules.installed.isEmpty() || Files.exists(journal)) throw new AssertionError(fault);
        }
        rules.fail = "";
        mapping.serve(ip, port, () -> {
            if (!rules.installed.equals(Set.of("filterudp","filtertcp","natudp","nattcp")) || !Files.exists(journal))
                throw new AssertionError();
            rules.active = true;
            try {
                rules.installed.remove("natudp");
                if (!rules.installed.contains("filterudp")) throw new AssertionError();
            } finally { rules.active = false; }
        });
        if (!rules.installed.isEmpty() || Files.exists(journal)) throw new AssertionError();
        rules.fail = "-Dnatudp";
        try {
            mapping.serve(ip, port, () -> { throw new IOException("helper failure"); });
            throw new AssertionError();
        } catch (IOException expected) {}
        if (!rules.installed.equals(Set.of("natudp")) || !Files.exists(journal)) throw new AssertionError();
        rules.fail = "";
        new ResolverNetwork.Mapping(dir, rules).recover();
        if (!rules.installed.isEmpty() || Files.exists(journal)) throw new AssertionError();
        for (String invalid : new String[]{"192.168.1.1\n50001", "127.1.2.3\n53", "127.1.2.3/8\n50001"}) {
            Files.writeString(journal, invalid);
            try { mapping.recover(); throw new AssertionError(); } catch (IOException expected) {}
        }
        Files.delete(journal);
        Files.delete(dir);
    }

    public static void main(String[] args) throws Exception {
        mapping();
        check("app.one", Set.of(10001), Set.of(), false, Set.of(10001));
        check("app.one", Set.of(), Set.of(), true, Set.of());
        check("app.two", Set.of(), Set.of(10001), false, Set.of());
        check("app.three", Set.of(), Set.of(), false, Set.of(10002));
        check("app.three", Set.of(110002), Set.of(), true, Set.of(10002));
        check("missing", Set.of(), Set.of(), true, Set.of());
    }
}
