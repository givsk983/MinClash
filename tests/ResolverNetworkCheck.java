package io.minclash.app;

import java.io.BufferedReader;
import java.io.StringReader;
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

    public static void main(String[] args) throws Exception {
        check("app.one", Set.of(10001), Set.of(), false, Set.of(10001));
        check("app.one", Set.of(), Set.of(), true, Set.of());
        check("app.two", Set.of(), Set.of(10001), false, Set.of());
        check("app.three", Set.of(), Set.of(), false, Set.of(10002));
        check("app.three", Set.of(110002), Set.of(), true, Set.of(10002));
        check("missing", Set.of(), Set.of(), true, Set.of());
    }
}
