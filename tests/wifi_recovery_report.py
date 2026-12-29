"""Check one or more complete MARKED_WATCH + --trace five-round logs."""
from datetime import datetime
from pathlib import Path
import re
import sys


def report(log):
    groups = re.split(r"(?m)^round=\d+ ", log)[1:]
    failed = False
    totals = dict(early=0, ready=0, recheck=0)
    for i, group in enumerate(groups, 1):
        def problem(reason):
            nonlocal failed
            print(f"round {i}: {reason}")
            failed = True

        if "FAIL:" in group or "INCONCLUSIVE:" in group or "wlan0 v6 request" in group:
            problem("trace failed or incomplete")
        if "tun6=0" in group or "offline_tun6=1" not in group:
            problem("IPv6 capture missing")
        for label in ("bd", "cf"):
            if not re.search(rf"minclash0 v6 request (A|AAAA)\? {label}$", group, re.M):
                problem(f"no TUN DNS witness for {label}")
        mark = re.search(r"boot_ms=(\d+) epoch_ms=(\d+) errno4=0 ", group)
        if not mark or "marked4=" not in group:
            problem("missing marked IPv4 observation")
            continue
        boot, epoch = map(int, mark.groups())
        for phase in totals:
            for label in ("bd", "cf"):
                rows = re.findall(rf"^{phase} {label} start=([\d.]+) end=([\d.]+) rc=(\d+) (\d+) ", group, re.M)
                if len(rows) != 1:
                    problem(f"missing or duplicate {phase} {label}")
                    continue
                start, end, rc, status = rows[0]
                if (rc, status) == ("0", "200"):
                    totals[phase] += 1
                    continue
                if phase != "early" or rc != "35":
                    problem(f"{phase} {label} curl={rc} http={status}")
                    continue
                # The log uses UTC, /proc/uptime is rounded down to 10 ms.
                times = re.findall(rf"^([0-9T:.+-]+Z) {label} unreachable ", group, re.M)
                deltas = [datetime.fromisoformat(t.replace("Z", "+00:00")).timestamp()*1000-epoch
                          for t in times]
                hits = [d for d in deltas if float(start)*1000-1 <= d+boot <= float(end)*1000+11]
                if len(hits) != 1 or hits[0] >= 0:
                    problem(f"{label} curl 35 without unique pre-route unreachable witness")
                else:
                    print(f"round {i}: {label} curl 35, unreachable {abs(hits[0]):.1f} ms before first IPv4 success")
    if not groups or len(groups) != 5 * log.count("end running wlan0"):
        print("incomplete run")
        failed = True
    print(f"{len(groups)} rounds", *(f"{k}={v}/{2*len(groups)}" for k, v in totals.items()))
    return not failed


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: python tests/wifi_recovery_report.py LOG")
    sys.exit(0 if report(Path(sys.argv[1]).read_text(encoding="utf8")) else 1)
