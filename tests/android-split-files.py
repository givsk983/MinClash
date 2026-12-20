"""Run only offline file checks with an audited fixture, in a fresh Android temp dir."""
import argparse
import re
import time
from pathlib import Path
import shlex
import subprocess
import sys
import secrets
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import split_package as pkg
from experiments.lightweight.store import State


def fixture(source):
    outer, inner = pkg.build_split(source)
    files = pkg.verify_runtime(inner, pkg.digest(inner))
    files.pop("runtime.sha256")
    files["control.sh"] += b"# same revision, separate offline fixture\n"
    files["runtime.sha256"] = pkg.manifest(files)
    update = pkg.pack(files)
    pkg.verify_runtime(update, pkg.digest(update))
    active = pkg.digest(inner)
    old = pkg.digest(pkg.verify_outer(outer, pkg.digest(outer))["bootstrap/a.sha256"])
    baseline = dict(good=active, selected=active, previous=old)
    expected = {
        "confirmed": State(**baseline, phase="confirmed", transaction="1"*64, result="ok"),
        "prepared": State(**baseline, phase="prepared", candidate=pkg.digest(update), transaction="2"*64),
        "recovered": State(**baseline, phase="rollback", failed=pkg.digest(update),
                           transaction="2"*64, result="interrupted"),
        "manual": State(**baseline, phase="prepared", candidate=old, failed=pkg.digest(update),
                        transaction="4"*64),
    }
    return pkg.pack({"legacy.zip": source, "module.zip": outer,
                     **{"expected-states/" + name: state.encode() for name, state in expected.items()},
                     "incoming/runtime.zip": update, "incoming/c.sha256": pkg.manifest(files),
                     "trusted-id": pkg.digest(update).encode("ascii"),
                     "trusted-manifest": pkg.digest(pkg.manifest(files)).encode("ascii"),
                     "pid-check.sh": Path(__file__).with_name("pid-check.sh").read_bytes().replace(b"\r\n", b"\n"),
                     "trial.sh": Path(__file__).with_suffix(".sh").read_bytes().replace(b"\r\n", b"\n")})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("source", type=Path)
    parser.add_argument("--tasks", action="store_true", help="Exercise detached jobs across separate su sessions")
    args = parser.parse_args()
    packet = fixture(args.source.read_bytes())
    adb = ["adb", "-s", args.serial]
    remote = "/data/local/tmp/minclash-input-" + secrets.token_hex(16)
    command = """
set -eu
[ "$(id -u)" = 0 ]
umask 077
work=$(mktemp -d /data/local/tmp/minclash-split.XXXXXXXX)
case "$work" in /data/local/tmp/minclash-split.????????) ;; *) exit 1 ;; esac
trap 'cd / && rm -rf -- "$work"' EXIT
cd "$work"
cp INPUT fixture.zip
[ "$(sha256sum fixture.zip | cut -d ' ' -f1)" = EXPECTED ]
unzip -q fixture.zip
sh trial.sh
""".replace("EXPECTED", pkg.digest(packet)).replace("INPUT", remote)
    with tempfile.TemporaryDirectory() as temp:
        path = Path(temp) / "fixture.zip"
        path.write_bytes(packet)
        try:
            subprocess.run(adb + ["push", "-Z", str(path), remote], check=True, timeout=120)
            if args.tasks:
                check_tasks(adb, remote, pkg.digest(packet))
                return
            subprocess.run(adb + ["shell", "-T", "su -c " + shlex.quote(command)],
                           check=True, timeout=180)
        finally:
            subprocess.run(adb + ["shell", "rm", "-f", remote], check=True, timeout=15)


def check_tasks(adb, remote, checksum):
    def root(cmd, reject=False):
        result = subprocess.run(adb + ["shell", "-T", "su -c " + shlex.quote("set -eu\n" + cmd)],
                                stdin=subprocess.DEVNULL, text=True, capture_output=True, timeout=75)
        if (result.returncode != 0) != reject:
            raise RuntimeError(f"unexpected exit {result.returncode} for {cmd}: {result.stderr} {result.stdout}")
        return result.stdout.strip()

    work = root('umask 077; mktemp -d /data/local/tmp/minclash-split.XXXXXXXX')
    if not re.fullmatch(r"/data/local/tmp/minclash-split\.[a-zA-Z0-9]{8}", work):
        raise RuntimeError("unexpected temporary path")

    def session(cmd, reject=False):
        return root(f"cd {work}\n" + cmd, reject)

    task = "sh active/bootstrap/task.sh "
    state = "data/runtime/state"
    one, two = "1"*64, "2"*64
    args = f'{two} update {one} "$(cat trusted-id)" "$(cat trusted-manifest)"'

    receipts = []

    def observe(cmd, tx=two):
        reply = session(task + cmd)
        status = dict(line.split("=", 1) for line in reply.splitlines())
        if status["transaction_id"] != tx or not re.fullmatch("[0-9a-f]{64}", status["attempt_id"]):
            raise AssertionError(status)
        receipts.append(reply)
        return status

    def wait_for(expected, step=None, tx=two):
        end = time.monotonic() + 45
        while True:
            status = observe("query " + tx, tx)
            if status["task_status"] == expected and (not step or status["task_step"] == step):
                return status
            if status["task_status"] in ("failed", "done") or time.monotonic() > end:
                raise AssertionError(status)
            time.sleep(.15)

    try:
        session(f"""umask 077
cp {remote} fixture.zip
[ "$(sha256sum fixture.zip | cut -d ' ' -f1)" = {checksum} ]
unzip -q fixture.zip
sh trial.sh tasks
touch pause-committing""")
        # Each call returns only after the corresponding adb shell and su have exited.
        submitted = observe("submit " + args)
        progress = wait_for("running", "committing")
        replay = observe("submit " + args)
        if not submitted["worker_pid"] == progress["worker_pid"] == replay["worker_pid"]:
            raise AssertionError("duplicate worker")
        if observe("resume " + args)["attempt_id"] != progress["attempt_id"]:
            raise AssertionError("live worker replaced")
        session(task + "query " + "f"*64, reject=True)
        session(task + f"submit {two} rollback {one}", reject=True)
        session(f"cmp expected-states/confirmed {state}; rm pause-committing")
        final = wait_for("done")
        if final.get("update_phase") != "prepared" or final["worker_pid"] != progress["worker_pid"]:
            raise AssertionError(final)
        session(f"cmp expected-states/prepared {state}")
        print("PASS: su exited, same detached worker progressed, live query, replay and final read", flush=True)
        # Simulate a later interrupted trial under the original preparation ID.
        session(f"sed 's/phase=prepared/phase=switching/' expected-states/prepared > {state}")
        observe(f"submit {two} recover")
        recovery = wait_for("done")
        if recovery["attempt_id"] == final["attempt_id"]:
            raise AssertionError("old receipt masked recovery")
        session(f"cmp expected-states/recovered {state}")
        print("PASS: recovery superseded the completed preparation for the same transaction", flush=True)

        for index, step in enumerate(("committing", "committed"), 3):
            tx = str(index)*64
            request = args.replace(two, tx)
            session(f"""cp expected-states/confirmed {state}
sed 's/transaction={two}/transaction={tx}/' expected-states/prepared > expected-next
touch pause-{step} interrupt-{step}""")
            observe("submit " + request, tx)
            stopped = wait_for("interrupted", step, tx)
            if observe("submit " + request, tx)["task_status"] != "interrupted":
                raise AssertionError("ordinary replay restarted an interrupted worker")
            expected = "expected-states/confirmed" if step == "committing" else "expected-next"
            inode = session(f"cmp {expected} {state}; rm pause-{step} interrupt-{step}; stat -c %i {state}")
            if step == "committed":
                session("mv incoming delivered")
            resumed = observe("resume " + request, tx)
            done = wait_for("done", tx=tx)
            if done["attempt_id"] == stopped["attempt_id"] or resumed["attempt_id"] != done["attempt_id"]:
                raise AssertionError("unexpected recovery attempt")
            after = session(f"cmp expected-next {state}; [ ! -e data/runtime/tasks/{tx}/work ]; stat -c %i {state}")
            if step == "committed":
                if after != inode:
                    raise AssertionError("replayed a committed transaction")
                session("mv delivered incoming")
            print(f"PASS: independent worker interrupted at {step}, resumed once, scratch removed", flush=True)

        for index, phase in enumerate(("switching", "verifying"), 5):
            tx = str(index)*64
            selected = 's/^selected=.*/selected=' + session("cat trusted-id") + '/;' if phase == "verifying" else ""
            session(f"""sed 's/transaction={two}/transaction={tx}/;s/phase=prepared/phase={phase}/;{selected}' expected-states/prepared > {state}
sed 's/transaction={two}/transaction={tx}/' expected-states/recovered > expected-back""")
            observe(f"submit {tx} recover", tx)
            recovered = wait_for("done", tx=tx)
            if recovered.get("update_phase") != "rollback" or recovered.get("last_error") != "interrupted":
                raise AssertionError(recovered)
            session(f"cmp expected-back {state}")
            print(f"PASS: detached recovery of injected {phase} state", flush=True)

        tx = "7"*64
        session(f"cp expected-states/confirmed {state}; touch active/disable")
        observe("submit " + args.replace(two, tx), tx)
        if wait_for("failed", tx=tx)["task_error"] != "disabled":
            raise AssertionError("missing manager diagnosis")
        session(f"cmp expected-states/confirmed {state}; rm active/disable")
        print("PASS: disabled fixture preserved state and reported failure", flush=True)
        tx = "8"*64
        request = args.replace(two, tx)
        # Drop the reply before it can be consumed. The next su knows only TX.
        session(f"touch pause-unpacking; {task}submit {request} | head -c 0")
        running = wait_for("running", "unpacking", tx)
        other = "9"*64
        observe("submit " + args.replace(two, other), other)
        if wait_for("failed", tx=other)["task_error"] != "busy":
            raise AssertionError("concurrent worker did not respect update lock")
        session("rm pause-unpacking")
        if wait_for("done", tx=tx)["attempt_id"] != running["attempt_id"]:
            raise AssertionError("dropped response caused a second attempt")
        session(f"grep -qx transaction={tx} {state}; grep -qx phase=prepared {state}")
        print("PASS: lost acknowledgement, query by ID and independent update lock", flush=True)
        output = pkg.ROOT.parents[1] / "build/split-test"
        output.mkdir(parents=True, exist_ok=True)
        (output / "task-replies.txt").write_text("\n\n".join(receipts), encoding="ascii")
    finally:
        session("""rm -f pause-committing pause-committed pause-unpacking
for lock in data/runtime/tasks/*/lock; do
    [ -f "$lock" ] || continue
    (exec 6<"$lock"; timeout 30 flock 0 <&6)
done
cd /
rm -rf -- """ + work)


if __name__ == "__main__":
    main()
