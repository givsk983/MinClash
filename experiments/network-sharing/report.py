"""汇总 probe.sh 的 events.log。用法：python3 report.py events.log [...]"""
from pathlib import Path
import sys

FORWARD_FLOOR = 10000  # 与 uplink_netlink.rs 的 Downstreams 一致
CAPTURE = 8798         # MinClash 现有热点接管规则


def parse(text):
    rows = []
    for number, line in enumerate(text.splitlines(), 1):
        words = line.split()
        try:
            when = float(words[0])
            kind = words[1]
        except (IndexError, ValueError):
            raise ValueError(f"第 {number} 行格式无效") from None
        rows.append((when, kind, words[2:], dict(w.split("=", 1) for w in words[2:] if "=" in w)))
    return rows


def analyze(rows):
    """按地址族重放事件。返回可直接断言的数据，不含展示文字。"""
    result = {"context": {}, "faults": [], "ended": False, "opens": [], "gaps": [], "lan_losses": [],
              "states": [], "ifaces": {}, "marks": [], "clock_step": 0.0, "patterns": [],
              "withdrawn": [], "leftover": []}
    lan, forward, capture = {}, {}, {}    # (族, 接口) -> 出现时间，None 表示采集前已存在
    prefixes, uppers = {}, {}
    tethered, seen_forward, gap = set(), set(), {}
    offset, removed, pending = None, {}, {}
    for when, kind, words, field in rows:
        if kind == "context": result["context"] = field
        elif kind == "fault": result["faults"].append(words[0] if words else "unknown")
        elif kind == "end": result["ended"] = field.get("reason") == "complete"
        elif kind == "mark": result["marks"].append((when, field["name"]))
        elif kind == "iface": result["ifaces"][field["dev"]] = field
        elif kind == "pattern": result["patterns"].append(" ".join(words))
        elif kind == "clock":
            current = when - float(field["uptime"])
            if offset is None: offset = current
            result["clock_step"] = max(result["clock_step"], abs(current - offset))
        elif kind == "tether":
            states = dict(item.split(":", 1) for item in field["ifaces"].split(",") if ":" in item)
            result["states"].append((field["after"], when, states, field["upstream"], field["bpf"]))
            if "unavailable" not in states:
                tethered = {dev for dev, state in states.items() if state == "TetheredState"}
        elif kind == "live4" and words[:2] == ["link", "del"]:
            # 接口删除时内核不逐条通知 IPv4 路由删除，两族都按已消失处理。
            dev = field["dev"]
            removed.setdefault(dev, []).append(when)
            for key in [k for k in lan if k[1] == dev]:
                del lan[key]
                prefixes[key] = 0
        elif kind[:4] in ("live", "base") and words and words[0] in ("route", "rule"):
            family, live = kind[4:], kind.startswith("live")
            add = words[1] == "add"
            if words[0] == "route":
                if field["kind"] != "lan": continue
                key = (family, field["dev"])
                # 同一接口可能有多条前缀，全部删除后才算消失。基线与实时事件会重复。
                count = prefixes.get(key, 0)
                if live: prefixes[key] = max(0, count + (1 if add else -1))
                else: prefixes[key] = max(1, count)
                if add and key not in lan: lan[key] = when if live else None
                if not prefixes[key] and key in lan:
                    del lan[key]
                    if key[1] in tethered: result["lan_losses"].append((when, *key))
            else:
                pref, key = int(field["pref"]), (family, field["iif"])
                if pref == CAPTURE:
                    if add: capture.setdefault(key, when if live else None)
                    else: capture.pop(key, None)
                if pref < FORWARD_FLOOR: continue
                active = uppers.setdefault(key, set())
                rule = (pref, field["lookup"])
                # 接口消失后表名可能变成编号。仅剩一条时按入接口配对删除。
                if not add and rule not in active and len(active) == 1: active.clear()
                (active.add if add else active.discard)(rule)
                # 系统撤销转发的实际间隔。残留的旧规则会掩盖它。
                if live and not add: pending.setdefault(key, when)
                elif live and key in pending: result["withdrawn"].append((*key, pending.pop(key), when))
                if active and key not in forward: forward[key] = when if live else None
                elif not active: forward.pop(key, None)
                if active: seen_forward.add(key[1])
        # 现有识别合并两族后取交集。交集消失而表 97 仍在，即会误判下游退出。
        lans, forwards = {d for _, d in lan}, {d for _, d in forward}
        for dev in lans & seen_forward:
            if dev not in forwards: gap.setdefault(dev, when)
        for dev in list(gap):
            if dev in forwards:
                result["gaps"].append((dev, gap[dev], when, "restored"))
                del gap[dev]
            elif dev not in lans:
                result["gaps"].append((dev, gap[dev], when, "closed"))
                del gap[dev]
                seen_forward.discard(dev)
        for dev in list(seen_forward):
            if dev not in lans and dev not in forwards: seen_forward.discard(dev)
        # 两者齐备时记录一次开启。补记其后出现的 MinClash 接管时间。
        for key in lan.keys() & forward.keys():
            row = next((r for r in result["opens"] if r["key"] == key and r["open"]), None)
            if row is None:
                row = {"key": key, "open": True, "lan": lan[key], "forward": forward[key], "capture": None}
                result["opens"].append(row)
            if row["capture"] is None and capture.get(key) is not None: row["capture"] = capture[key]
        for row in result["opens"]:
            if row["open"] and row["key"] not in lan: row["open"] = False
    if rows:
        # 接口随即被删除属于正常关闭。
        result["lan_losses"] = [row for row in result["lan_losses"]
                                if not any(0 <= at - row[0] < 0.2 for at in removed.get(row[2], []))]
        result["leftover"] = sorted((family, dev, table) for (family, dev), rules in uppers.items()
                                    if (family, dev) not in lan for _, table in rules)
        for dev, since in gap.items(): result["gaps"].append((dev, since, rows[-1][0], "unfinished"))
    return result


def span(start, end):
    if start is None or end is None: return "未知（采集前已存在或未出现）"
    return f"{(end - start) * 1000:+.1f} ms"


def render(name, rows):
    data = analyze(rows)
    zero = rows[0][0] if rows else 0
    at = lambda when: f"{when - zero:8.3f}s"
    out = [f"# {name}"]
    info = data["context"]
    out.append("环境  " + " ".join(f"{k}={v}" for k, v in info.items() if k != "format"))
    problems = []
    if not data["ended"]: problems.append("采集中断，结果不完整")
    if "overrun" in data["faults"]: problems.append("系统事件有丢失，时序不可用")
    problems += [f"采集异常 {f}" for f in data["faults"] if f != "overrun"]
    if info.get("clock") == "epoch" and data["clock_step"] > 0.05:
        problems.append(f"系统时间跳变 {data['clock_step'] * 1000:.0f} ms，时差不可用")
    if info.get("clock") == "uptime": problems.append("计时精度仅 10 ms")
    if info.get("clock") == "date": problems.append("计时精度仅 1 秒，时差不可用")
    out += [f"注意  {p}" for p in problems]
    out += [f"标记  {at(w)} {n}" for w, n in data["marks"]]
    out.append("\n系统共享状态（实际变化在两个时间之间）")
    for after, when, states, upstream, bpf in data["states"]:
        start = "采集前" if after == "-" else at(float(after)).strip()
        shown = " ".join(f"{d}={s}" for d, s in states.items()) or "无"
        out.append(f"  {start} ~ {at(when).strip()}  {shown}  上游={upstream or '无'} BPF={bpf}")
    out.append("\n下游开启（正值表示后者更晚，相差 10 ms 以内不判断先后）")
    for row in data["opens"]:
        family, dev = row["key"]
        out.append(f"  IPv{family} {dev}  表97→系统转发规则 {span(row['lan'], row['forward'])}"
                   f"  系统转发规则→MinClash 接管规则 {span(row['forward'], row['capture'])}")
    if not data["opens"]: out.append("  未观察到")
    out.append("\n上游规则消失但表 97 仍在（现有识别会当成下游退出）")
    for dev, start, end, how in data["gaps"]:
        label = {"restored": "随后恢复", "closed": "随后下游关闭", "unfinished": "采集结束时仍未恢复"}[how]
        out.append(f"  {dev}  {at(start).strip()} 起，持续 {(end - start) * 1000:.1f} ms，{label}")
    if not data["gaps"]: out.append("  未观察到")
    out.append("\n系统撤销转发规则后又重新添加")
    out += [f"  IPv{f} {d}  {at(a).strip()} 起，持续 {(b - a) * 1000:.1f} ms" for f, d, a, b in data["withdrawn"]] or ["  未观察到"]
    out.append("\n采集结束时残留的转发规则（下游已不存在）")
    out += [f"  IPv{f} {d}  查表 {table}" for f, d, table in data["leftover"]] or ["  未观察到"]
    out.append("\n最近一次采样仍为共享中，表 97 路由却消失")
    for when, family, dev in data["lan_losses"]:
        out.append(f"  IPv{family} {dev}  {at(when).strip()}（请对照上方状态）")
    if not data["lan_losses"]: out.append("  未观察到")
    if data["ifaces"]:
        out.append("\n接口特征")
        out += [f"  {d}  wifi={i['wifi']} bridge={i['bridge']} members={i['members'] or '-'} bus={i['bus']}"
                for d, i in data["ifaces"].items()]
    out += [f"  {p}" for p in data["patterns"]]
    return "\n".join(out)


if __name__ == "__main__":
    if len(sys.argv) < 2: sys.exit(__doc__)
    for item in sys.argv[1:]:
        path = Path(item)
        try: print(render(path.name, parse(path.read_text(encoding="utf8"))) + "\n")
        except (OSError, ValueError, KeyError) as error: sys.exit(f"{path}: {error}")
