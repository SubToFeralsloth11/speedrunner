"""Adds what runs in one world saw to what the bot knows of it by heart: learn.py <folder with logs> <seed>"""
import collections
import pathlib
import re
import sys

folder, seed = sys.argv[1:]
route = pathlib.Path(__file__).parent.parent / f"src/main/resources/routes/{seed}.txt"
ORES = ("iron", "coal", "gold")
known = [line.split() for line in route.read_text().splitlines()]
places = [line for line in known if line[0] not in (*ORES, "gravel", "lava", "water")]
seen = collections.defaultdict(set)
for kind, *pos in (line for line in known if line not in places):
    seen[kind].add(tuple(map(int, pos)))
for log in pathlib.Path(folder).rglob(f"*{seed}*.log"):
    for kind, *pos in re.findall(r"\[saw\] (\w+) (-?\d+) (-?\d+) (-?\d+)", log.read_text(errors="replace"), re.M):
        seen[kind].add(tuple(map(int, pos)))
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
lines = [" ".join(line) for line in places] + [f"{kind} {x} {y} {z}" for kind in sorted(seen) for x, y, z in sorted(seen[kind])]
route.write_text("\n".join(lines) + "\n")
print(", ".join(f"{len(seen[kind])} {kind}" for kind in sorted(seen)))
