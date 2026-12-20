package io.minclash.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

public final class RuntimeTaskCheck {
    private static final String TX = "2".repeat(64);
    private static final String RECEIPT = "transaction_id=" + TX + "\ntask_status=running\ntask_step=checking\n"
        + "worker_pid=45\nattempt_id=" + "a".repeat(64) + "\ntask_error=none\n";

    private static void reject(String reply) throws Exception {
        try {
            RuntimeTaskStatus.parse(TX, reply);
            throw new AssertionError("invalid receipt accepted");
        } catch (IOException expected) { }
    }

    public static void main(String[] args) throws Exception {
        var calls = new ArrayList<String>();
        RuntimeTaskStatus.Transport lost = command -> {
            calls.add(command);
            if (command.startsWith("submit ")) throw new RuntimeTaskStatus.LostReply(new IOException());
            return RECEIPT;
        };
        String prev = "1".repeat(64), archive = "a".repeat(64), manifest = "b".repeat(64);
        var status = RuntimeTaskStatus.prepare(lost, TX, prev, archive, manifest, false);
        if (!status.status().equals("running") || !calls.equals(java.util.List.of(
                "submit " + TX + " update " + prev + " " + archive + " " + manifest, "query " + TX)))
            throw new AssertionError("lost reply must only trigger a query");
        try {
            RuntimeTaskStatus.prepare(lost, TX, prev, "../", manifest, false);
            throw new AssertionError("invalid digest accepted");
        } catch (IOException expected) {
            if (calls.size() != 2) throw new AssertionError("input reached transport");
        }
        reject(RECEIPT.replace(TX, prev));
        reject(RECEIPT + "task_status=done\n");
        reject(RECEIPT.replace("checking", "done"));
        reject(RECEIPT + "update_phase=confirmed\n");
        reject(RECEIPT.replace("none", "disabled"));
        System.out.println("PASS: task identity, malformed replies and lost acknowledgement");
        if (args.length == 0) return;
        String[] replies = Files.readString(Path.of(args[0])).replace("\r\n", "\n").split("\n\n");
        var states = new HashSet<String>();
        var outcomes = new HashSet<String>();
        for (String reply : replies) {
            String id = reply.lines().findFirst().orElseThrow().substring("transaction_id=".length());
            var actual = RuntimeTaskStatus.parse(id, reply);
            states.add(actual.status());
            outcomes.add(actual.phase() + "/" + actual.error());
        }
        if (!states.equals(Set.of("running", "interrupted", "done", "failed"))
                || !outcomes.containsAll(Set.of("prepared/none", "rollback/none", "/busy", "/disabled")))
            throw new AssertionError("incomplete device trace " + outcomes);
        System.out.println("PASS: " + replies.length + " Android task receipts");
    }
}
