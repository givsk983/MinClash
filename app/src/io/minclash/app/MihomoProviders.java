package io.minclash.app;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class MihomoProviders {
    enum Kind {
        RULES("规则集", "/providers/rules", "条规则"),
        PROXIES("节点提供者", "/providers/proxies", "个节点");

        final String label;
        final String path;
        final String unit;

        Kind(String label, String path, String unit) {
            this.label = label;
            this.path = path;
            this.unit = unit;
        }
    }

    record Provider(Kind kind, String name, String source, int count, Instant updatedAt) {
        boolean canUpdate() { return source.equals("http") || source.equals("file"); }

        String sourceLabel() {
            return switch (source) {
                case "http" -> "远程";
                case "file" -> "文件";
                case "inline" -> "内联";
                default -> "来源未知";
            };
        }
    }

    static List<Provider> parse(Kind kind, JSONObject response) throws JSONException {
        JSONObject providers = response.getJSONObject("providers");
        List<Provider> result = new ArrayList<>();
        for (Iterator<String> names = providers.keys(); names.hasNext();) {
            String name = names.next();
            JSONObject data = providers.getJSONObject(name);
            String source = data.optString("vehicleType").toLowerCase(Locale.ROOT);
            if (source.equals("compatible")) continue;
            JSONArray proxies = data.optJSONArray("proxies");
            int count = kind == Kind.RULES ? data.optInt("ruleCount", -1) : proxies == null ? -1 : proxies.length();
            result.add(new Provider(kind, name, source, count, parseTime(data.optString("updatedAt"))));
        }
        result.sort(Comparator.comparing(Provider::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Provider::name));
        return List.copyOf(result);
    }

    private static Instant parseTime(String value) {
        try {
            OffsetDateTime time = OffsetDateTime.parse(value);
            return time.getYear() <= 1 ? null : time.toInstant();
        } catch (DateTimeException ignored) {
            return null;
        }
    }

    private MihomoProviders() {}
}
