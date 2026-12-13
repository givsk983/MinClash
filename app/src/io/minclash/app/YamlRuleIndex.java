package io.minclash.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reuse search keys and row text across keystrokes. Source positions follow edits. */
final class YamlRuleIndex {
    private final List<AppUi.Summary> rows;
    private final List<String> keys;

    YamlRuleIndex(List<String> rules) {
        rows = new ArrayList<>(rules.size());
        keys = new ArrayList<>(rules.size());
        update(rules);
    }

    void update(List<String> rules) {
        while (rows.size() > rules.size()) {
            rows.remove(rows.size() - 1);
            keys.remove(keys.size() - 1);
        }
        for (int i = 0; i < rules.size(); i++) {
            String rule = rules.get(i);
            if (i < rows.size() && rows.get(i).detail().equals(rule)) continue;
            int comma = rule.indexOf(',');
            String type = comma < 0 ? "规则" : rule.substring(0, comma);
            AppUi.Summary row = new AppUi.Summary(type, rule, "#" + (i + 1), i);
            String key = rule.toLowerCase(Locale.ROOT);
            if (i == rows.size()) {
                rows.add(row);
                keys.add(key);
            } else {
                rows.set(i, row);
                keys.set(i, key);
            }
        }
    }

    List<AppUi.Summary> filter(String needle) {
        if (needle.isEmpty()) return rows;
        List<AppUi.Summary> result = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            if (keys.get(i).contains(needle)) result.add(rows.get(i));
        }
        return result;
    }
}
