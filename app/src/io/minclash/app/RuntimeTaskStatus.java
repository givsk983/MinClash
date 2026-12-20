package io.minclash.app;

import java.io.IOException;
import java.util.HashMap;
import java.util.Set;

/** One Root task receipt. Completing a file operation does not confirm a live session. */
record RuntimeTaskStatus(String transaction, String attempt, String status, String step,
                         String error, String phase, String result) {
    private static final Set<String> KEYS = Set.of("transaction_id", "attempt_id", "worker_pid",
        "task_status", "task_step", "task_error", "update_phase", "last_error");
    private static final Set<String> STEPS = Set.of("starting", "checking", "unpacking", "committing", "committed", "switching", "verifying", "restoring");

    /** The transport supplies the fixed bootstrap path. Only validated arguments cross su. */
    interface Transport {
        String run(String arguments) throws IOException;
    }

    static RuntimeTaskStatus query(Transport transport, String transaction) throws IOException {
        requireDigest(transaction);
        return parse(transaction, transport.run("query " + transaction));
    }

    static RuntimeTaskStatus prepare(Transport transport, String transaction, String previous,
                                     String archive, String manifest, boolean resume) throws IOException {
        requireDigest(transaction);
        requireDigest(archive);
        requireDigest(manifest);
        if (!"-".equals(previous)) requireDigest(previous);
        if (transaction.equals(previous)) throw invalid();
        String args = transaction + " update " + previous + " " + archive + " " + manifest;
        String reply;
        try {
            reply = transport.run((resume ? "resume " : "submit ") + args);
        } catch (LostReply lost) {
            // The worker may have committed before the pipe closed. Never resubmit here.
            return query(transport, transaction);
        }
        return parse(transaction, reply);
    }

    static final class LostReply extends IOException {
        LostReply(IOException cause) { super(cause); }
    }

    private static void requireDigest(String value) throws IOException {
        if (value == null || !value.matches("[0-9a-f]{64}")) throw invalid();
    }

    static RuntimeTaskStatus parse(String expected, String reply) throws IOException {
        requireDigest(expected);
        if (reply == null || reply.length() > 1024) throw invalid();
        var fields = new HashMap<String, String>();
        for (String line : reply.split("\\r?\\n")) {
            int eq = line.indexOf('=');
            if (eq < 1) throw invalid();
            String key = line.substring(0, eq);
            if (!KEYS.contains(key) || fields.put(key, line.substring(eq + 1)) != null) throw invalid();
        }
        String attempt = fields.getOrDefault("attempt_id", "");
        if (!expected.equals(fields.get("transaction_id")) || !attempt.matches("[0-9a-f]{64}")
                || !fields.getOrDefault("worker_pid", "").matches("[1-9][0-9]{0,9}")) throw invalid();
        String status = fields.getOrDefault("task_status", "");
        String step = fields.getOrDefault("task_step", "");
        String error = fields.getOrDefault("task_error", "");
        boolean valid = switch (status) {
            case "running", "interrupted" -> STEPS.contains(step) && error.equals("none");
            case "done" -> step.equals("done") && error.equals("none");
            case "failed" -> step.equals("failed")
                && Set.of("invalid_state", "disabled", "busy", "validation", "commit").contains(error);
            default -> false;
        };
        if (!valid) throw invalid();
        String phase = fields.getOrDefault("update_phase", "");
        String result = fields.getOrDefault("last_error", "");
        if (fields.containsKey("update_phase") || fields.containsKey("last_error")) {
            if (!Set.of("stable", "prepared", "switching", "verifying", "confirmed", "rollback", "repair").contains(phase)
                    || !Set.of("none", "ok", "interrupted", "invalid", "offline").contains(result)) throw invalid();
        }
        return new RuntimeTaskStatus(expected, attempt, status, step, error, phase, result);
    }

    String summary() {
        return switch (status) {
            case "running" -> switch (step) {
                case "switching" -> "正在切换 TUN 会话";
                case "verifying" -> "正在核对网络、保护和节点";
                case "restoring" -> "正在恢复上一版本";
                case "unpacking" -> "正在解包运行组件";
                case "committing", "committed" -> "正在保存组件状态";
                default -> "正在检查运行组件和会话";
            };
            case "interrupted" -> "任务已中断，请核对当前组件状态";
            case "failed" -> switch (error) {
                case "invalid_state" -> "任务未启动或状态已变化，请刷新后重试";
                case "busy" -> "其他操作正在进行";
                case "disabled" -> "模块已禁用或待删除";
                case "commit" -> "保存失败，请重新查询状态";
                default -> "任务未完成，请检查组件和配置";
            };
            default -> switch (phase) {
                case "prepared" -> "组件已准备，下次启动时验证";
                case "confirmed" -> "运行组件已通过验证";
                case "rollback" -> "已恢复上一版本";
                case "repair" -> "运行组件需要修复";
                default -> "任务已结束，请核对当前运行状态";
            };
        };
    }

    private static IOException invalid() { return new IOException("无法确认运行组件更新任务，请重新查询。"); }
}
