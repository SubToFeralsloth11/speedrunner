#!/usr/bin/env python3
"""Writes a long obstacle course high in the air, lane after lane: course.py [seed] [lanes] > training/setups/scene-course.txt

Every lane has one kind of obstacle, and at its end a platform leads over to the next lane, which runs back the other way."""
import random, sys

random.seed(int(sys.argv[1]) if len(sys.argv) > 1 else 1)
LANES = int(sys.argv[2]) if len(sys.argv) > 2 else 14
X0, Z0, Y, LONG, APART = 200, 200, 160, 109, 11
out = []


def fill(x1, y1, z1, x2, y2, z2, block):
    out.append(f"fill {min(x1, x2)} {min(y1, y2)} {min(z1, z2)} {max(x1, x2)} {max(y1, y2)} {max(z1, z2)} {block}")


class Lane:
    """Works with the distance along the lane, whichever way it runs."""

    def __init__(self, number):
        self.z, self.back = Z0 + number * APART, number % 2 == 1

    def x(self, along):
        return X0 + LONG - along if self.back else X0 + along

    def box(self, a, b, y1, y2, z1, z2, block):
        fill(self.x(a), y1, self.z + z1, self.x(b), y2, self.z + z2, block)


PART = 19  # blocks from one platform to the next


def parts(lane, block, obstacle):
    """Platforms with an obstacle in between, and nothing below but the ground, far down."""
    for a in range(6, LONG - 7 - PART + 1, PART):
        lane.box(a, a + 1, Y, Y, -2, 2, block)
        obstacle(lane, a + 2, a + PART - 1)
    end = 6 + (LONG - 13) // PART * PART
    lane.box(end, LONG - 6, Y, Y, -2, 2, block)


def gaps(floor, widths, wide):
    def obstacle(lane, a, b):
        a += random.choice(widths) - 1
        while True:
            run, side = random.randint(3, 4), random.choice((-1, 0))
            lane.box(a, min(a + run - 1, b), Y, Y, -1, -1 + wide - 1, floor)
            a += run
            if a > b: return
            a += min(random.choice(widths), b + 1 - a)
            if a > b: return
    return obstacle


def zigzag(floor):
    def obstacle(lane, a, b):
        side = 0
        while a < b - 1:
            run = min(random.randint(2, 4), b - 1 - a)
            lane.box(a, a + run, Y, Y, side, side, floor)
            a += run
            other = random.choice([s for s in (-2, -1, 0, 1, 2) if s != side])
            lane.box(a, a, Y, Y, side, other, floor)
            side = other
        lane.box(a, b, Y, Y, side, side, floor)
    return obstacle


def pillars(block):
    def obstacle(lane, a, b):
        a += 1
        while a <= b:
            lane.box(a, min(a + 1, b), Y - 2, Y, 0, 1, block)
            a += 2 + random.choice((1, 2))
    return obstacle


def stairs(lane, floor):
    a, up = 7, 0
    while a < LONG - 20:
        run = random.randint(1, 3)
        lane.box(a, a + run, Y, Y + up, -1, 1, floor)
        a += run + 1
        up = max(0, min(9, up + random.choice([1, 1, 1, -1, -2])))
    while a <= LONG - 6:
        up = max(0, up - 1)
        lane.box(a, a, Y, Y + up, -1, 1, floor)
        a += 1


def tunnel(lane, floor, wall):
    lane.box(7, LONG - 7, Y, Y, -1, 1, floor)
    lane.box(7, LONG - 7, Y + 3, Y + 3, -1, 1, wall)
    for side in (-2, 2): lane.box(7, LONG - 7, Y, Y + 3, side, side, wall)
    for a in range(12, LONG - 10, 7):
        gap = random.choice((-1, 0, 1))
        for side in (-1, 0, 1):
            if side != gap: lane.box(a, a, Y + 1, Y + 2, side, side, wall)


def swim(lane, wall):
    lane.box(7, LONG - 7, Y - 3, Y - 3, -2, 2, wall)
    for side in (-3, 3): lane.box(7, LONG - 7, Y - 3, Y, side, side, wall)
    for end in (6, LONG - 6): lane.box(end, end, Y - 3, Y, -3, 3, wall)
    lane.box(7, LONG - 7, Y - 2, Y, -2, 2, "water")
    for a in range(14, LONG - 12, 9):
        side = random.choice((-1, 1))
        lane.box(a, a, Y - 2, Y + 2, -2 if side < 0 else -1, 1 if side < 0 else 2, wall)


KINDS = [
    ("grass_block", lambda l: parts(l, "stone", gaps("moss_block", (1, 2), 3))),
    ("stone_bricks", lambda l: stairs(l, "stone_bricks")),
    ("sandstone", lambda l: parts(l, "sandstone", zigzag("smooth_sandstone"))),
    ("oak_planks", lambda l: tunnel(l, "oak_planks", "bricks")),
    ("prismarine", lambda l: swim(l, "prismarine")),
    ("polished_blackstone", lambda l: parts(l, "blackstone", pillars("polished_blackstone_bricks"))),
    ("quartz_block", lambda l: parts(l, "quartz_block", gaps("smooth_quartz", (2, 2, 3), 3))),
]

print("# staged")
print("gamerule spawn_mobs false\ngamerule advance_time false\ntime set 5000\neffect give Speedrunner saturation infinite 0 true")
print(f"forceload add {X0 - 16} {Z0 - 16} {X0 + LONG + 16} {Z0 + LANES * APART + 16}")
for number in range(LANES):
    lane = Lane(number)
    floor, build = KINDS[number % len(KINDS)]
    build(lane)
    for a, b in ((0, 6), (LONG - 6, LONG)): lane.box(a, b, Y, Y, -3, 3, floor)
    # A checkpoint: from now on he comes back here when he falls.
    x, y, z = lane.x(2), Y + 1, lane.z
    out.append(f'setblock {x} {Y - 1} {z} repeating_command_block{{auto:1b,Command:"spawnpoint @a[name=Speedrunner,x={x},y={y},z={z},distance=..3.5] {x} {y} {z}"}}')
    if number < LANES - 1: lane.box(LONG - 3, LONG, Y, Y, 3, APART - 3, floor)
print("\n".join(out))
last = Lane(LANES - 1)
goal = (last.x(LONG - 1), Y + 1, last.z)
last.box(LONG - 3, LONG, Y, Y, -3, 3, "gold_block")
print(out[-1])
print("gamerule command_block_output false")
print(f'setblock {X0} {Y - 1} {Z0} repeating_command_block{{auto:1b,Command:"effect give @a[name=Speedrunner] saturation 5 0 true"}}')
print(f"spawnpoint Speedrunner {X0 + 2} {Y + 1} {Z0}")
print(f"tp Speedrunner {X0 + 1}.5 {Y + 1} {Z0}.5 -90 0")
print("# goal", *goal, file=sys.stderr)
