package io.minclash.app;

import android.content.Context;
import android.content.res.Resources;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Update notes are packaged with the App and keyed by module functional revision. */
final class ModuleReleaseNotes {
    private record Release(String version, String changes) {}
    static final ModuleReleaseNotes EMPTY = new ModuleReleaseNotes(new TreeMap<>());
    private final NavigableMap<Integer, Release> releases;

    private ModuleReleaseNotes(NavigableMap<Integer, Release> releases) {
        this.releases = Collections.unmodifiableNavigableMap(releases);
    }

    static ModuleReleaseNotes load(Context context) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            context.getResources().openRawResource(R.raw.module_release_notes), StandardCharsets.UTF_8))) {
            StringBuilder json = new StringBuilder();
            for (String line; (line = reader.readLine()) != null;) json.append(line);
            return parse(json.toString());
        } catch (IOException | JSONException | Resources.NotFoundException error) {
            return EMPTY;
        }
    }

    static ModuleReleaseNotes parse(String json) throws JSONException {
        JSONArray entries = new JSONArray(json);
        NavigableMap<Integer, Release> releases = new TreeMap<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            int revision = entry.getInt("revision");
            String version = entry.getString("version").trim();
            JSONArray changes = entry.getJSONArray("changes");
            StringBuilder bullets = new StringBuilder();
            for (int j = 0; j < changes.length(); j++) {
                String change = changes.getString(j).trim();
                if (change.isEmpty()) continue;
                if (bullets.length() > 0) bullets.append('\n');
                bullets.append("• ").append(change);
            }
            if (revision <= 0 || version.isEmpty() || bullets.length() == 0
                || releases.putIfAbsent(revision, new Release(version, bullets.toString())) != null) {
                throw new JSONException("Invalid module release notes");
            }
        }
        return new ModuleReleaseNotes(releases);
    }

    String runtimeLabel(SplitStatus split, int bundled) {
        if (split.repair()) {
            if (split.testBootstrap() && split.observedRevision() > 0) {
                int observed = split.observedRevision();
                Release version = releases.get(observed);
                return "检测到运行进程 · " + (version == null ? "" : version.version() + " ") + "修订 " + observed;
            }
            return "运行组件需要修复 · 无法确认版本";
        }
        int rev = split.functionalRevision();
        if (rev <= 0) return split.summary();
        Release release = releases.get(rev);
        String label = (split.core() ? "正在运行 " : "已选组件 ")
            + (release == null ? "修订 " + rev : release.version() + "（修订 " + rev + "）");
        if (bundled <= 0) return label;
        return label + (rev == bundled ? " · 已是内置最新版" : rev > bundled ? " · 高于内置版本" : " · 有更新");
    }

    String message(BundledModule.Info bundled, Module.Status status) {
        if (!bundled.valid()) return "内置模块版本信息暂不可用。";
        if (bundled.split()) {
            Release runtime = releases.get(bundled.runtimeRevision());
            String changes = runtime == null ? "此修订的更新内容暂不可用。" : runtime.changes();
            return (bundled.splitTest() ? "仅限隔离测试系统，请勿刷入日用手机。\n\n" : "管理器首次迁移需重启，兼容运行组件可单独切换。\n\n") + "轻量模块 " + bundled.version() + " · 修订 " + bundled.revision()
                + "\n验证运行组件部署、状态读取和故障恢复。"
                + "\n\n运行组件 " + bundled.runtimeVersion() + " · 修订 " + bundled.runtimeRevision()
                + " · " + bundled.runtimeId().substring(0, 12) + "\n" + changes;
        }
        int target = bundled.revision();
        boolean pending = status != null && status.pendingFunctionalRevision() > 0;
        int current = status == null ? 0 : pending ? status.pendingFunctionalRevision() : status.functionalRevision();
        boolean update = status != null && (pending ? status.pendingUpdateAvailable(target) : status.updateAvailable(target));
        StringBuilder message = new StringBuilder("内置模块 " + bundled.label());
        if (update && current > 0) {
            if (pending) message.insert(0, "待生效模块 " + status.pendingVersion + " → ");
            else if (!status.version.isEmpty()) message.insert(0, "当前模块 " + status.version + " → ");
            message.append('\n').append(bundled.revisionChange(current));
        }
        if (bundled.rustOnly()) {
            message.append("\n\n此包不含 Go 内核。配置不兼容或启动失败时无法回退到 Go。"
                + "如需应用绕过 TUN 或非默认协议栈，请使用双内核版。");
        }
        Release latest = releases.get(target);
        if (latest == null) return message + "\n\n此版本的更新内容暂不可用。";
        message.append("\n\n").append(latest.changes());
        int after = update && current > 0 ? current : target - 1;
        for (Release release : releases.subMap(after, false, target, false).descendingMap().values()) {
            message.append("\n\n").append(release.version()).append('\n').append(release.changes());
        }
        return message.toString();
    }
}
