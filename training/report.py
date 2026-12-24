"""Sums up the logs of many runs: how far each got, and what killed it. report.py <folder>"""
import collections
import pathlib
import re
import sys

STAGES = ["early game done", "lava found", "portal started", "Nether", "fortress found", "blaze spawner found", "blaze rods", "ender pearls",
          "eyes of ender", "stronghold found", "End", "dragon defeated"]


def seconds(clock):
    minutes, rest = clock.split(":")
    return int(minutes) * 60 + int(rest)


def clock(value):
    return f"{value // 60}:{value % 60:02d}"


logs = sorted(pathlib.Path(sys.argv[1]).rglob("*.log"))
times = collections.defaultdict(list)
deaths, rows = collections.Counter(), []
rods, pearls = [], []
seeds = []
for log in logs:
    text = log.read_text(errors="replace")
    found = re.findall(r"\[run\] scout (\d+ seed .*)", text)
    if found:
        seeds += found
        continue
    drills = re.findall(r"\[run\] (\S+ +won .*)", text)
    if drills:
        print("```\n" + "\n".join(drills) + "\n```")
        continue
    done = {}
    for name, time in re.findall(r"\] milestone (.*) (\d+:\d\d)$", text, re.M):
        done[name] = seconds(time)
        times[name].append(seconds(time))
    end = re.search(r"\[run (\d+:\d\d)\] (died: .*|out of time|won.*)", text)
    result = end.group(2) if end else "crashed"
    cause = re.sub(r"^died: Speedrunner ", "", result)
    deaths[cause] += 1
    count = lambda item: max([int(n) for n in re.findall(rf"GOT {item} (\d+)", text)], default=0)
    rods.append(count("BLAZE_ROD"))
    pearls.append(count("ENDER_PEARL"))
    furthest = next((stage for stage in reversed(STAGES) if stage in done), "-")
    busy = re.search(r"while busy with (.*)", text)
    rows.append((log.stem, end.group(1) if end else "?", furthest, rods[-1], pearls[-1], cause + (f" ({busy.group(1)[:40]})" if busy else "")))

if seeds:
    print("\n".join(sorted(seeds, key=lambda line: int(line.split()[0]))[:25]))
if rows:
    print(f"**{len(rows)} runs**, {sum(r > 0 for r in rods)} got blaze rods (average {sum(rods) / len(rows):.1f}), "
          f"{sum(p > 0 for p in pearls)} got ender pearls (average {sum(pearls) / len(rows):.1f})\n")
    print("| Stage | Reached | Best | Middle |\n|---|---|---|---|")
    for stage in STAGES:
        found = sorted(times[stage])
        if found:
            print(f"| {stage} | {len(found)} of {len(rows)} | {clock(found[0])} | {clock(found[len(found) // 2])} |")
    print("\n| How it ended | Runs |\n|---|---|")
    for cause, number in deaths.most_common():
        print(f"| {cause} | {number} |")
    print("\n<details><summary>Every run</summary>\n\n| Run | Ended | Furthest | Rods | Pearls | How |\n|---|---|---|---|---|---|")
    for row in rows:
        print("| " + " | ".join(map(str, row)) + " |")
    print("\n</details>")
