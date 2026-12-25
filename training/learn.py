"""Adds what runs in one world saw to what the bot knows of it by heart: learn.py <folder with logs> <seed>"""
import collections
import pathlib
import re
import sys

folder, seed = sys.argv[1:]
route = pathlib.Path(__file__).parent.parent / f"src/main/resources/routes/{seed}.txt"
ORES = ("iron", "coal", "gold")
known = [line.split() for line in route.read_text().splitlines()]
avoid = {tuple(map(int, line[1:])) for line in known if line[0] == "avoid"}
places = [line for line in known if line[0] not in (*ORES, "gravel", "lava", "water", "avoid", "chest")]
seen = collections.defaultdict(set)
tries = collections.defaultdict(lambda: [0, 0])  # worked, did not
fills = collections.defaultdict(lambda: [0, 0])
deaths = []
for kind, *pos in (line for line in known if line not in places and line[0] != "avoid"):
    seen[kind].add(tuple(map(int, pos)))
for log in pathlib.Path(folder).rglob(f"*{seed}*.log"):
    text = log.read_text(errors="replace")
    # Every attempt to mine something, and whether it worked out.
    for x, y, z, rest in re.findall(r"^\[run \S+\] mine (-?\d+), (-?\d+), (-?\d+)\n((?:.*\n)*?)(?=\[run \S+\] \S)", text, re.M):
        tries[tuple(map(int, (x, y, z)))]["could not mine" in rest] += 1
    # The same for filling a bucket. Water that never works was often just poured there by the bot in an earlier run.
    for x, y, z, rest in re.findall(r"^\[run \S+\] fill bucket at (-?\d+), (-?\d+), (-?\d+)\n((?:.*\n)*?)(?=\[run \S+\] \S)", text, re.M):
        fills[tuple(map(int, (x, y, z)))]["could not fill" in rest] += 1
    died = re.search(r"\] died: ", text)
    spots = re.findall(r"^\[run \S+\]   at (-?\d+) (-?\d+) (-?\d+), health", text[:died.start()], re.M) if died else []
    if spots:
        deaths.append(tuple(map(int, spots[-1])))
    for kind, *pos in re.findall(r"\[saw\] (\w+) (-?\d+) (-?\d+) (-?\d+)", text, re.M):
        seen[kind].add(tuple(map(int, pos)))
near = lambda a, b, distance: all(abs(m - n) <= distance for m, n in zip(a, b))
avoid |= {pos for pos, (worked, failed) in tries.items() if failed >= 2 and failed > worked}
dry = {pos for pos, (worked, failed) in fills.items() if failed >= 3 and failed > worked or failed >= 6 and failed * 3 > worked}
avoid |= dry & seen["water"]
seen["water"] -= avoid
for kind in ORES:
    seen[kind] = {pos for pos in seen[kind] if pos not in avoid and sum(near(pos, death, 7) for death in deaths) < 2}
# One of these is as good as another right next to it. A pool of lava has to be big enough to be of use.
for kind, size, least in (("coal", 8, 1), ("gravel", 16, 3), ("water", 16, 1)):
    groups = collections.defaultdict(list)
    for pos in seen[kind]:
        groups[tuple(n // size for n in pos)].append(pos)
    # The ones known already stand for a group themselves.
    old = {tuple(map(int, line[1:])) for line in known if line[0] == kind}
    seen[kind] = {min(old.intersection(group) or group) for group in groups.values() if len(group) >= least or old.intersection(group)}
pools = collections.defaultdict(list)
for pos in seen["lava"]:
    pools[tuple(n // 12 for n in pos)].append(pos)
seen["lava"] = {pos for pool in pools.values() if len(pool) >= 12 for pos in pool}
# Water next to a pool of lava was mostly poured there by the bot, for a portal in an earlier run.
seen["water"] = {pos for pos in seen["water"] if not any(abs(pos[0] - x) < 28 and abs(pos[2] - z) < 28 and abs(pos[1] - y) < 24 for x, y, z in seen["lava"])}
lines = [" ".join(line) for line in places] + [f"avoid {x} {y} {z}" for x, y, z in sorted(avoid)] + [f"{kind} {x} {y} {z}" for kind in sorted(seen) for x, y, z in sorted(seen[kind])]
route.write_text("\n".join(lines) + "\n")
print(len(avoid), "to avoid,", ", ".join(f"{len(seen[kind])} {kind}" for kind in sorted(seen)))
