package io.minclash.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.yaml.snakeyaml.Yaml;

public class SubscriptionMixCheck {
    static void check(boolean condition) { if (!condition) throw new AssertionError(); }
    static byte[] source(int port) throws Exception {
        return Profile.normalize(("""
            proxies:
              - {name: HK, type: socks5, server: 127.0.0.1, port: %d}
              - {name: hop, type: socks5, server: 127.0.0.1, port: 1081, dialer-proxy: HK}
            proxy-providers:
              pool:
                type: inline
                payload:
                  - {name: HongKong, type: socks5, server: 127.0.0.1, port: %d}
            proxy-groups:
              - {name: main, type: select, proxies: [auto, fail, HK, DIRECT]}
              - {name: fail, type: fallback, include-all-proxies: true, url: 'https://example.com', interval: 300}
              - {name: auto, type: url-test, include-all: true, filter: '^Hong', url: 'https://example.com', interval: 300}
              - {name: pick, type: select, use: [pool]}
            rules: ['MATCH,main']
            """).formatted(port,port).getBytes(StandardCharsets.UTF_8));
    }
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        String a="https://a.example/sub", b="https://b.example/sub", c="https://c.example/sub";
        var pb=new SubscriptionMix.Part(SubscriptionMix.id(b),"B",source(1083));
        var pc=new SubscriptionMix.Part(SubscriptionMix.id(c),"C",source(1084));
        String B=pb.id()+"::", C=pc.id()+"::";
        var primary=new RoutingStore.State(source(1082),Map.of("com.x.app",B+"main","com.y.app",C+"pick"),a)
            .withMix(List.of(pb,pc)).withRules(List.of(PersonalRules.create("DOMAIN","example.org",C+"auto"),
                PersonalRules.create("IP-CIDR","192.0.2.0/24",B+"fail")));
        byte[] rendered=Profile.renderState(primary,TunSettings.DEFAULT,Profile.DnsBackend.RUST);
        Files.createDirectories(Path.of(args[0]));
        Files.write(Path.of(args[0],"mix.yaml"),rendered);
        Map<String,Object> config=new Yaml().load(new String(rendered,StandardCharsets.UTF_8));
        List<Map<String,Object>> groups=(List<Map<String,Object>>)config.get("proxy-groups");
        for(String key:List.of("",B,C)) {
            var auto=groups.stream().filter(g->g.get("name").equals(key+"auto")).findFirst().orElseThrow();
            check(auto.get("use").equals(List.of(key+"pool")) && auto.get("filter").equals("^Hong"));
            var fail=groups.stream().filter(g->g.get("name").equals(key+"fail")).findFirst().orElseThrow();
            check(fail.get("proxies").equals(List.of(key+"HK",key+"hop")));
            var main=groups.stream().filter(g->g.get("name").equals(key+"main")).findFirst().orElseThrow();
            check(main.get("proxies").equals(List.of(key+"auto",key+"fail",key+"HK","DIRECT")));
        }
        check(((List<?>)config.get("rules")).equals(List.of("PROCESS-NAME,com.x.app,"+B+"main","PROCESS-NAME,com.y.app,"+C+"pick",
            "DOMAIN,example.org,"+C+"auto","IP-CIDR,192.0.2.0/24,"+B+"fail,no-resolve","MATCH,main")));
        try { RoutingStore.render(primary.withMix(List.of(pc))); throw new AssertionError(); }
        catch(Profile.MissingRoutingTarget expected) {}
        byte[] bare=Profile.normalize("proxies: [{name: HK, type: socks5, server: 127.0.0.1, port: 1000}]".getBytes(StandardCharsets.UTF_8));
        var simple=new RoutingStore.State(bare,Map.of(),a).withMix(List.of(new SubscriptionMix.Part(pb.id(),"B",bare)));
        check(Profile.previewLayout(SubscriptionMix.combine(simple)).groups().get(B+"MinClash").members().equals(Set.of(B+"HK")));
        var removed = new SubscriptionMix.Part(pb.id(),"B",bare);
        try { RoutingStore.render(primary.withMix(List.of(removed,pc))); throw new AssertionError(); }
        catch(Profile.MissingRoutingTarget expected) { check(expected.getMessage().contains("com.x.app") && expected.getMessage().contains("192.0.2.")); }
        var bad = new SubscriptionMix.Part(pb.id(),"B",new String(source(1083),StandardCharsets.UTF_8)
            .replace("dialer-proxy: HK","dialer-proxy: nowhere").getBytes(StandardCharsets.UTF_8));
        try { SubscriptionMix.combine(primary.withMix(List.of(bad))); throw new AssertionError(); }
        catch(IOException expected) { check(expected.getMessage().contains("nowhere")); }
        var saved=RoutingStore.decodeState(RoutingStore.encodeState(primary));
        check(Arrays.equals(RoutingStore.render(saved),RoutingStore.render(primary)));
        var inactive=List.of(new RoutingStore.State(pb.source(),Map.of(),b),new RoutingStore.State(pc.source(),Map.of(),c));
        SubscriptionMix.catalog(new SubscriptionCatalog.Snapshot(List.of(new SubscriptionCatalog.Entry("same",a),
            new SubscriptionCatalog.Entry("same",b),new SubscriptionCatalog.Entry("same",c)),a));
        check(!SubscriptionMix.targetLabel(B+"main").equals(SubscriptionMix.targetLabel(C+"main")));
        check(!SubscriptionMix.targetLabel("main").equals(SubscriptionMix.targetLabel(C+"main")));
        check(SubscriptionMix.favoritesKey(pb.id(),NodeList.favoritesKey(a)).equals(NodeList.favoritesKey(b)));
        check(!SubscriptionMix.favoritesKey(pc.id(),NodeList.favoritesKey(a)).equals(NodeList.favoritesKey(b)));
        var memory = new TreeMap<String,String>();
        SelectorMemory.remember(memory,a,B+"main",B+"HK");
        SelectorMemory.remember(memory,a,C+"main",C+"auto");
        check(SelectorMemory.selections(memory,primary).size()==2);
        check(SelectorMemory.selections(memory,inactive.get(0)).get(0).current().equals("HK"));
        var data=new BackupArchive.Data(primary,List.of(new SubscriptionCatalog.Entry("A",a),
            new SubscriptionCatalog.Entry("B",b),new SubscriptionCatalog.Entry("C",c)),Map.of(SelectorMemory.KEY,new org.json.JSONObject(memory).toString()),1,"4.6.0",inactive);
        var restored=BackupArchive.decode(BackupArchive.encode(data,new char[0]),new char[0]);
        check(SelectorMemory.parse((String)restored.preferences().get(SelectorMemory.KEY)).equals(memory));
        check(Arrays.equals(RoutingStore.render(restored.state()),RoutingStore.render(primary)));
        var refreshed=RoutingStore.refreshParts(primary,List.of(inactive.get(0).withSource(source(1099),b),inactive.get(1)));
        check(!Arrays.equals(RoutingStore.render(refreshed),RoutingStore.render(primary)));
        var priv=primary.withPrivateNodes(Profile.normalizePrivateNodes("- {name: HK, type: socks5, server: 127.0.0.1, port: 1234}")).withPrivateNodesEnabled(true);
        check(priv.selectableRoutingTargets().contains(Profile.PRIVATE_OUTLET));
        check(!priv.withPrivateNodesEnabled(false).selectableRoutingTargets().contains(Profile.PRIVATE_OUTLET));
        check(!new String(rendered,StandardCharsets.UTF_8).contains(b));
        String remote = "proxy-providers: {pool: {type: http, url: 'https://example.org/feed', path: ./same.yaml, interval: 600}}\n"
            + "proxy-groups: [{name: auto, type: select, use: [pool]}]\nrules: ['MATCH,auto']";
        byte[] feed=Profile.normalize(remote.getBytes(StandardCharsets.UTF_8));
        var multi=new RoutingStore.State(feed,Map.of(),a).withMix(List.of(new SubscriptionMix.Part(pb.id(),"B",feed),
            new SubscriptionMix.Part(pc.id(),"C",feed)));
        Map<String,Object> doc=new Yaml().load(new String(SubscriptionMix.combine(multi),StandardCharsets.UTF_8));
        var providers=(Map<String,Map<String,Object>>)doc.get("proxy-providers");
        check(providers.values().stream().map(p->p.get("path")).distinct().count()==3);
        StringBuilder large = new StringBuilder("proxies: [{name: HK, type: socks5, server: 127.0.0.1, port: 1080}]\nproxy-groups:\n");
        for(int i=0;i<500;i++) large.append("  - {name: group").append(i).append(", type: select, proxies: [HK]}\n");
        large.append("rules: ['MATCH,group0']\n");
        byte[] largeFeed = Profile.normalize(large.toString().getBytes(StandardCharsets.UTF_8));
        var many = new RoutingStore.State(largeFeed,Map.of(),a).withMix(List.of(new SubscriptionMix.Part(pb.id(),"B",largeFeed),
            new SubscriptionMix.Part(pc.id(),"C",largeFeed)));
        long start=System.nanoTime();
        var targets=many.selectableRoutingTargets();
        check(targets.size()==1501);
        long loaded=System.nanoTime();
        check(targets.stream().filter(t->SubscriptionMix.targetLabel(t).contains("group499")).count()==3);
        System.out.println("1500 groups, host ms: load="+(loaded-start)/1000000+", label/search="+(System.nanoTime()-loaded)/1000000);

    }
}
