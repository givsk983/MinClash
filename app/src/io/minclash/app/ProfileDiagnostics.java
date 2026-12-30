package io.minclash.app;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Older modules expose a status on stderr and put the validator's explanation in core.log. */
final class ProfileDiagnostics {
    static final String SEPARATOR = "\nMINCLASH_VALIDATOR_OUTPUT\n";
    static final String RUST_START = "Rust could not start with the current profile or module settings. Check module logs.";

    // Keep the original command, including its stdin and transaction locks, in its own shell.
    // Read only bytes appended in this invocation. An uncertain offset must never expose old errors.
    static String capture(String action) {
        return """
            mc_log=/data/adb/minclash/core.log
            mc_stamp() { /system/bin/stat -c '%i:%s' "$mc_log" 2>/dev/null; }
            if [ ! -e "$mc_log" ]; then mc_before=new:0; else mc_before=$(mc_stamp); fi
            (
            """ + action + "\n" + """
            )
            mc_rc=$?
            if [ "$mc_rc" != 0 ] && [ -n "$mc_before" ] && [ -f "$mc_log" ]; then
                mc_after=$(mc_stamp)
                if [ -n "$mc_after" ] && { [ "$mc_before" = new:0 ] || [ "${mc_before%:*}" = "${mc_after%:*}" ]; }; then
                    mc_count=$((${mc_after##*:} - ${mc_before##*:}))
                    if [ "$mc_count" -gt 0 ]; then
                        [ "$mc_count" -le 12000 ] || mc_count=12000
                        printf '\\nMINCLASH_VALIDATOR_OUTPUT\\n'
                        /system/bin/tail -c "$mc_count" "$mc_log" 2>/dev/null
                    fi
                fi
            fi
            exit "$mc_rc"
            """;
    }

    // Never quote log lines or configuration values. They can contain full URLs, passwords,
    // node names, UUIDs, user-controlled terminal sequences and even other status markers.
    private static final Pattern ANSI = Pattern.compile("\u001b\\[[0-9;]*[a-zA-Z]");
    private static final Pattern LOCATION = Pattern.compile("\\bline[ :]+([1-9][0-9]{0,6})\\b(?:[, :]+column[ :]+([1-9][0-9]{0,6})\\b)?");
    private static final Pattern INDEX = Pattern.compile("\\b(proxies|proxy-groups|rules|proxy|rule)\\[([0-9]{1,6})\\]");
    private static final Pattern FIELD = Pattern.compile(
        "\\b(missing|invalid|duplicate|unknown|unsupported) (?:field |key |proxy )?[`'\"]?"
        + "(obfs-password|server|port|password|uuid|cipher|psk|type|name|network|flow|private-key|public-key|"
        + "short-id|client-fingerprint|sni|host|path|url|token|interval|payload|proxies|rules|proxy-groups|"
        + "proxy-providers|rule-providers|dns|tun|nameserver|proxy-server-nameserver)\\b(?![-.])");
    // Only a log prefix starts a new record. An indented cause can contain
    // "parse error:" and node names can include words such as "info".
    private static final Pattern LEVEL = Pattern.compile(
        "^\\s*(?:(?:\\[?[0-9][0-9t:z.,+/-]*\\]?|time=\"[^\"]*\")\\s+){0,2}"
        + "(?:level=|\\[)?(fatal|error|panic|warn(?:ing)?|debug|info|trace)(?=[:\\s\\]]|$)");
    private static final Pattern HTTP = Pattern.compile("\\bhttp(?: status)?[ :]+([45][0-9]{2})\\b");
    private static final Pattern VERSION = Pattern.compile("v?[0-9]{1,6}(?:\\.[0-9]{1,6}){1,3}");

    static String version(String value) {
        return value != null && VERSION.matcher(value).matches() ? value : "未知";
    }

    record Reason(String code, String message) {}

    static Reason diagnose(String log, boolean starting) {
        String text = ANSI.matcher(log).replaceAll("").toLowerCase(Locale.ROOT);
        // The core may have logged unrelated network warnings before the fatal error chain.
        StringBuilder details = new StringBuilder();
        for (String line : text.split("\n")) {
            Matcher level = LEVEL.matcher(line);
            if (level.find()) {
                switch (level.group(1)) {
                    case "fatal", "panic", "error" -> details.setLength(0);
                    default -> { continue; }
                }
            } else if (line.contains("meow-rs stopped with an error")) {
                details.setLength(0);
            }
            details.append(line).append('\n');
        }
        text = details.toString().trim();
        String location = "";
        Matcher line = LOCATION.matcher(text);
        if (line.find()) {
            location = "\n内核读取的配置第 " + line.group(1) + " 行"
                + (line.group(2) == null ? "" : "，第 " + line.group(2) + " 列") + "。";
        }
        Matcher index = INDEX.matcher(text);
        if (index.find()) location += "\n配置位置  " + index.group();
        Reason reason = classify(text);
        if (reason == null) {
            reason = starting
                ? new Reason("RUST_START", "Rust 内核未能完成启动前检查。请核对当前配置和模块安装状态。")
                : text.isEmpty()
                    ? new Reason("PROFILE_NO_DETAIL", "配置未通过校验，本次没有捕获到错误详情。请重试后立即查看内核日志。")
                    : new Reason("PROFILE_REJECTED", "配置未通过校验。请查看内核日志末尾的错误及后续原因，反馈前请隐藏链接和节点凭据。");
        }
        return new Reason(reason.code(), reason.message() + location);
    }

    private static Reason classify(String text) {
        if (text.contains("delegates policy to its supervisor") || text.contains("requires auto-route: false"))
            return new Reason("TUN_ROUTE", "TUN 路由由模块管理，请检查 auto-route 和 TUN 高级设置。");
        if (text.contains("requires the default app tun routing policy and stack"))
            return new Reason("TUN_POLICY", "Rust 内核要求使用默认 TUN 路由和 mips 协议栈。请检查「TUN 高级设置」和应用绕过 TUN 的设置。");
        if (text.contains("without process paths"))
            return new Reason("PROCESS_PATH", "Rust 内核不支持 PROCESS-PATH 规则。请使用按应用包名或 UID 匹配的规则。");
        if (text.contains("needs the app-managed tun") || text.contains("needs an enabled dual-stack minclash0"))
            return new Reason("TUN_DEVICE", "配置缺少 App 管理的双栈 minclash0 接口。请在配置页重新应用配置。");
        if (text.contains("local unix controller and tun listener") || text.contains("supports dns through tun only"))
            return new Reason("LISTENER", "配置启用了额外的监听端口或控制接口。Rust 内核仅使用 App 管理的 TUN 和本地控制接口。");
        if (text.contains("needs a non-empty list of nodes"))
            return new Reason("INLINE_PROVIDER", "内联节点提供者的 payload 为空或格式有误，必须填写非空的节点列表。");
        if (text.contains("protected proxy is missing"))
            return new Reason("PROTECTED_PROXY", "防泄漏保护使用的代理出口在配置中不存在。请重新选择保护出口。");
        if (text.contains("cannot link executable") || text.contains("libc++_shared.so"))
            return new Reason("CORE_LIBRARY", "内核无法加载运行库。请检查当前模块是否完整，以及系统是否兼容。");
        if (text.contains("permission denied")) return new Reason("PERMISSION", "系统拒绝了内核执行或文件访问请求。请检查模块的文件权限。");
        if (text.contains("no space left on device")) return new Reason("STORAGE", "设备存储空间不足，内核无法写入配置或数据文件。");
        if (text.contains("killed") || text.contains("signal 9"))
            return new Reason("CORE_KILLED", "校验进程被系统终止。请检查可用内存和系统进程限制。");
        if (text.contains("segmentation fault") || text.contains("panicked at") || text.contains("illegal instruction"))
            return new Reason("CORE_CRASH", "内核在校验时异常退出。请反馈模块版本和 Android 版本。");
        if (text.contains("invalid cidr") || text.contains("invalid ip prefix") || text.contains("not a cidr")
                || text.contains("not a valid cidr") || text.contains("not a valid ipv6 cidr") || text.contains("bad prefix length"))
            return new Reason("CIDR", "配置中的 IP 网段格式无效。请检查 CIDR 地址和前缀长度。");
        if (text.contains("invalid regex") || text.contains("regex parse error") || text.contains("invalid regular expression"))
            return new Reason("REGEX", "配置中的正则表达式无效。请检查过滤条件和正则规则。");
        if (text.contains("unknown rule-set") || text.contains("not found rule-set") || text.contains("rule set") && text.contains("not found"))
            return new Reason("RULE_SET", "规则引用了不存在的规则集。请核对 RULE-SET 与 rule-providers 中的名称。");
        if (text.contains("is not a known proxy or group"))
            return new Reason("PROXY_REFERENCE", "下载出口引用了不存在的节点或代理组，请检查提供者的 proxy 设置。");
        if (text.contains("proxy-provider") || text.contains("rule-provider") || text.contains("fetching ")
                || text.contains("http provider") || text.contains("file provider")) {
            Matcher http = HTTP.matcher(text);
            if (http.find())
                return new Reason("RESOURCE_HTTP", "校验时下载配置依赖的资源失败（HTTP " + http.group(1)
                    + "）。请检查资源链接和下载出口。");
            if (text.contains("timed out") || text.contains("fetch deadline") || text.contains("connection refused")
                    || text.contains("network is unreachable") || text.contains("dns lookup failed"))
                return new Reason("RESOURCE_NETWORK", "校验时无法连接配置依赖的数据源。请检查下载出口、DNS 和网络。");
            if (text.contains("requires a 'url'") || text.contains("requires a 'path'"))
                return new Reason("PROVIDER_SOURCE", "提供者缺少来源，请检查 HTTP 类型的 url 或文件类型的 path。");
        }
        if (text.contains("rule-set yaml") || text.contains("rule-set 'payload'") || text.contains("mrs parse error")
                || text.contains("rule-set entry error"))
            return new Reason("RULE_PAYLOAD", "规则集内容无效，请核对 rule-providers 的格式、行为和文件内容。");
        if (text.contains("dead domain payload"))
            return new Reason("RULE_DOMAIN", "分流规则包含无效或非 ASCII 域名（如含中文、多余点号或非法字符）。请检查 rules 和 sub-rules，或更新运行组件。");
        if (text.contains("an empty payload —") || text.contains("an empty domain-keyword payload")
                || text.contains("an empty domain-regex payload"))
            return new Reason("RULE_DOMAIN", "分流规则包含空的域名匹配条件，可能意外匹配全部流量。请检查 rules 和 sub-rules。");
        if (text.contains("subscription missing 'proxies'") || text.contains("subscription root is not a mapping")
                || text.contains("'proxies' is not a sequence") || text.contains("provider content is not a proxy list")
                || text.contains("subscription body is not utf-8"))
            return new Reason("PROVIDER_CONTENT", "节点数据格式无效，请检查节点提供者是否返回了包含 proxies 列表的 UTF-8 配置。");
        if (text.contains("failed to parse nameserver") || text.contains("no valid nameservers") || text.contains("nameserver-policy"))
            return new Reason("DNS_SERVER", "DNS 上游地址或 nameserver-policy 配置无效，请检查地址格式和引用的出口。");
        if (text.contains("references unknown provider") || text.contains("proxy-provider") && text.contains("not found"))
            return new Reason("PROVIDER", "代理组引用了不存在的节点提供者。请核对 use 与 proxy-providers 中的名称。");
        if (text.contains("has no valid proxies or providers") || text.contains("missing 'use' or 'proxies'"))
            return new Reason("EMPTY_GROUP", "代理组没有可用的节点或提供者。请检查 proxies 和 use 列表。");
        if (text.contains("references unknown proxy") || text.contains("unknown proxy '")
                || text.contains("proxy") && (text.contains("not found") || text.contains("does not exist")))
            return new Reason("PROXY_REFERENCE", "配置引用了不存在的节点或代理组。请核对代理组和分流规则中的出口名称。");
        if (text.contains("circular reference") || text.contains("cycle detected") || text.contains("proxy group loop")
                || text.contains("dialer-proxy points to itself"))
            return new Reason("CYCLE", "配置中存在循环引用。请检查代理组、代理链和域名别名。");
        if (text.contains("unsupported proxy type") || text.contains("unsupport proxy type"))
            return new Reason("PROXY_TYPE", "内核不支持此节点的代理协议。请检查 proxies 中的 type。");
        if (text.contains("unsupported group type"))
            return new Reason("GROUP_TYPE", "内核不支持此代理组的类型。请检查 proxy-groups 中的 type。");
        if (text.contains("invalid reality public key") || text.contains("invalid reality short id"))
            return new Reason("REALITY", "REALITY 公钥或 short-id 格式无效。请检查节点的 reality-opts。");
        if (text.contains("invalid type:") || text.contains("cannot unmarshal") || text.contains("unknown variant"))
            return new Reason("YAML_TYPE", "YAML 字段的值类型或选项不符合内核要求。");
        Matcher field = FIELD.matcher(text);
        if (field.find()) {
            String issue = switch (field.group(1)) {
                case "missing" -> "缺少必填字段";
                case "duplicate" -> "字段重复";
                case "unsupported", "unknown" -> "内核无法识别该字段或取值";
                default -> "字段值无效";
            };
            return new Reason("FIELD", issue + "（" + field.group(2) + "）。");
        }
        if (text.contains("missing field") || text.contains("missing required"))
            return new Reason("FIELD_MISSING", "配置缺少必填字段，请检查节点和规则的必填项。");
        if (text.contains("unsupported") || text.contains("not supported")) {
            if (text.contains("rule")) return new Reason("RULE", "内核不支持此分流规则或参数。请检查 rules。");
            return new Reason("UNSUPPORTED", "内核不支持配置中的选项或协议。请核对订阅格式与内核兼容性。");
        }
        if (text.contains("duplicate") || text.contains("already exists"))
            return new Reason("DUPLICATE", "配置中有重复的字段或名称。请检查 YAML 键名、节点名和代理组名。");
        if (text.contains("rules: failed to parse") || text.contains("invalid rule"))
            return new Reason("RULE", "分流规则格式有误或类型不受支持，请检查 rules 中的规则类型和参数。");
        if (text.contains("yaml:") || text.contains("yaml error") || text.contains("yaml parse error")
                || text.contains("provider yaml is malformed") || text.contains("did not find expected")
                || text.contains("mapping values are not allowed") || text.contains("could not find expected"))
            return new Reason("YAML", "内核无法解析 YAML，请检查缩进、冒号和列表格式。");
        if (text.contains("no such file or directory"))
            return new Reason("FILE_MISSING", "内核找不到所需文件。请检查模块安装和配置引用的本地文件。");
        return null;
    }

    private ProfileDiagnostics() {}
}
