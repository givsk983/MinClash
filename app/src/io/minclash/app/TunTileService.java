package io.minclash.app;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class TunTileService extends TileService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService statusWorker = Executors.newSingleThreadExecutor();
    private final Runnable poll = this::refresh;
    private Module.Status status;
    private boolean listening;
    private boolean reading;
    private boolean operating;
    private int operation;

    @Override public void onStartListening() {
        super.onStartListening();
        listening = true;
        if (!operating) render(Tile.STATE_UNAVAILABLE, "正在检测");
        refresh();
    }

    @Override public void onStopListening() {
        listening = false;
        main.removeCallbacks(poll);
        super.onStopListening();
    }

    @Override public void onDestroy() {
        listening = false;
        main.removeCallbacks(poll);
        statusWorker.shutdownNow();
        super.onDestroy();
    }

    @Override public void onClick() {
        super.onClick();
        if (!listening || operating || !canToggle(status)) return;
        boolean start = !active(status);
        Runnable action = !start && status.restartBlockedUntilReboot() ? this::confirmBlockedStop : () -> toggle(start);
        if (isLocked()) unlockAndRun(action);
        else action.run();
    }

    /** M16: stopping now would leave TUN down until the phone restarts. */
    private void confirmBlockedStop() {
        if (status == null) return;
        showDialog(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("停止后需要重启手机")
            .setMessage(status.restartBlockedMessage())
            .setNegativeButton("取消", null)
            .setPositiveButton("仍要停止", (dialog, which) -> {
                if (!operating && active(status)) toggle(false);
            }).create());
    }

    private void refresh() {
        main.removeCallbacks(poll);
        if (!listening || reading || operating) return;
        reading = true;
        int currentOperation = operation;
        statusWorker.execute(() -> {
            Module.Status current;
            try { current = RuntimeStatusCache.read(this); }
            catch (Exception error) { current = null; }
            Module.Status result = current;
            if (result != null && result.runtime.notificationRecovery()) {
                NotificationRecovery.sync(this, result, ProxyNotificationService.enabled(this));
            }
            main.post(() -> {
                reading = false;
                if (!listening || operating) return;
                if (currentOperation == operation) renderStatus(result);
                scheduleRefresh();
            });
        });
    }

    private void toggle(boolean start) {
        if (operating) return;
        operating = true;
        operation++;
        main.removeCallbacks(poll);
        render(Tile.STATE_UNAVAILABLE, start ? "正在启动" : "正在停止");
        RoutingStore.WORKER.execute(() -> {
            try {
                Module.Status result = RoutingMutations.run(this, () -> {
                    Module.Status current = Module.status();
                    if (start == active(current)) return current;
                    if (!canToggle(current)) throw new IOException("TUN prerequisites unavailable");
                    if (start) {
                        if (RoutingMutations.recoverPending(this)) current = Module.status();
                        current = ExperimentalFeatures.reconcile(this, current);
                        if (new RoutingStore(this).reconcileDns(current)) throw new IOException("请先在 App 中重新应用 DNS 查询出口。");
                    }
                    Module.run(start ? Module.Command.START : Module.Command.STOP, null);
                    if (!start) {
                        try { RoutingMutations.recoverPending(this); }
                        catch (Exception ignored) { /* The overview can show pending recovery. */ }
                    }
                    return Module.status();
                });
                SharedPreferences preferences = getSharedPreferences("MainActivity", MODE_PRIVATE);
                preferences.edit().putBoolean("connected", true).apply();
                if (start && active(result)) {
                    // Apply node selections saved while stopped without opening the App.
                    if (result.running() && result.control) {
                        try { SelectorMemory.restorePending(this); }
                        catch (Exception later) { /* The job or the App retries. */ }
                    }
                    SelectionRestoreJob.schedule(this);
                }
                completeToggle(result, false);
            } catch (Exception error) {
                Module.Status current;
                try { current = Module.status(); }
                catch (Exception unavailable) { current = null; }
                Module.Status result = current;
                completeToggle(result, true);
            }
        });
    }

    private void completeToggle(Module.Status current, boolean failed) {
        if (current != null) {
            boolean enabled = ProxyNotificationService.enabled(this);
            ProxyNotificationService.sync(this, enabled && current.enabled && active(current));
            NotificationRecovery.sync(this, current, enabled);
        }
        main.post(() -> finish(current, failed));
    }

    private void finish(Module.Status current, boolean failed) {
        operating = false;
        if (!listening) return;
        renderStatus(current);
        if (failed && canToggle(current)) render(active(current) ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE, "操作失败");
        scheduleRefresh();
    }

    private void scheduleRefresh() {
        main.removeCallbacks(poll);
        if (listening && !operating) main.postDelayed(poll, 3000);
    }

    private static boolean active(Module.Status current) {
        return current.active();
    }

    private static boolean canToggle(Module.Status current) {
        return current != null && (active(current) || current.installed() && current.enabled && current.profile
            && (current.split == null || current.split.writable() || current.split.lab() && current.split.firstUse()));
    }

    private void renderStatus(Module.Status current) {
        status = current;
        if (!canToggle(current)) {
            String reason = current == null ? "在 App 中检查 Root"
                : !current.installed() ? "需要安装模块"
                : !current.enabled ? "模块已禁用" : !current.profile ? "需要导入配置"
                : current.split.summary();
            render(Tile.STATE_UNAVAILABLE, reason);
            return;
        }
        String detail = current.phase().label;
        if (!active(current) && current.protectionArmed) detail = "已停止 · 防泄漏阻断保留";
        render(active(current) ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE, detail);
    }

    private void render(int state, String detail) {
        if (!listening) return;
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setState(state);
        tile.setContentDescription("MinClash TUN，" + detail);
        if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle(detail);
        else tile.setLabel("MinClash · " + detail);
        tile.updateTile();
    }
}
