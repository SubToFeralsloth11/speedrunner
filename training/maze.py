#!/usr/bin/env python3
"""Writes seven mazes in a row, high in the air, each bigger than the last: maze.py [seed] > training/setups/scene-maze.txt"""
import random, sys

random.seed(int(sys.argv[1]) if len(sys.argv) > 1 else 1)
Y, HIGH, WIDE = 160, 4, 2  # floor, height of the walls, width of the ways
STYLES = [(9, "grass_block", ["oak_leaves[persistent=true]", "flowering_azalea_leaves[persistent=true]"]),
          (13, "cobblestone", ["stone_bricks", "mossy_stone_bricks", "cracked_stone_bricks"]),
          (17, "sandstone", ["cut_sandstone", "chiseled_sandstone"]),
          (19, "snow_block", ["packed_ice", "blue_ice"]),
          (21, "warped_nylium", ["polished_blackstone_bricks", "cracked_polished_blackstone_bricks", "gilded_blackstone"]),
          (23, "dark_prismarine", ["prismarine_bricks", "prismarine", "sea_lantern"]),
          (27, "end_stone", ["purpur_block", "end_stone_bricks", "purpur_pillar"])]
X0, Z0 = 200, 200
STEP = WIDE + 1
print("# staged")
print("gamerule spawn_mobs false\ngamerule advance_time false\ntime set 5000\neffect give Speedrunner saturation infinite 0 true")
print(f"forceload add {X0 - 16} {Z0 - 16} {X0 + sum(n for n, *_ in STYLES) * STEP + 32} {Z0 + STYLES[-1][0] * STEP + 16}")


def fill(x1, y1, z1, x2, y2, z2, block):
    print(f"fill {x1} {y1} {z1} {x2} {y2} {z2} {block}")


def walls(n):
    """Every place can be reached in exactly one way, apart from a few extra openings."""
    right = [[True] * n for _ in range(n)]
    down = [[True] * n for _ in range(n)]
    seen, stack = {(0, 0)}, [(0, 0)]
    while stack:
        x, z = stack[-1]
        ways = [(dx, dz) for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1)) if 0 <= x + dx < n and 0 <= z + dz < n and (x + dx, z + dz) not in seen]
        if not ways:
            stack.pop()
            continue
        dx, dz = random.choice(ways)
        if dx: right[min(x, x + dx)][z] = False
        else: down[x][min(z, z + dz)] = False
        seen.add((x + dx, z + dz))
        stack.append((x + dx, z + dz))
    return right, down


def farthest(n, right, down, entry):
    """The place at the far side that takes the longest to get to."""
    ways, queue = {(0, entry): 0}, [(0, entry)]
    for x, z in queue:
        for other, shut in (((x + 1, z), x + 1 >= n or right[x][z]), ((x - 1, z), x == 0 or right[x - 1][z]), ((x, z + 1), z + 1 >= n or down[x][z]), ((x, z - 1), z == 0 or down[x][z - 1])):
            if not shut and other not in ways:
                ways[other] = ways[x, z] + 1
                queue.append(other)
    return max(range(n), key=lambda z: ways[n - 1, z])


x0, entry = X0, None
for index, (n, floor, blocks) in enumerate(STYLES):
    size = n * STEP
    door = 0 if index == 0 else entry
    z0 = Z0
    fill(x0, Y, z0, x0 + size, Y, z0 + size, floor)
    right, down = walls(n)
    exit = farthest(n, right, down, door)
    def wall(x1, z1, x2, z2):
        fill(x1, Y + 1, z1, x2, Y + HIGH, z2, random.choices(blocks, [6, 2, 1][:len(blocks)])[0])
    wall(x0, z0, x0 + size, z0)
    wall(x0, z0 + size, x0 + size, z0 + size)
    if index == 0: wall(x0, z0, x0, z0 + size)
    for x in range(n):
        for z in range(n):
            wx, wz = x0 + (x + 1) * STEP, z0 + z * STEP
            if x == n - 1:
                if z != exit: wall(wx, wz, wx, wz + STEP)
            elif right[x][z]: wall(wx, wz, wx, wz + STEP)
            if z < n - 1 and down[x][z]: wall(x0 + x * STEP, wz + STEP, wx, wz + STEP)
    if index == len(STYLES) - 1:
        fill(x0 + size, Y, z0 + exit * STEP, x0 + size + 7, Y, z0 + exit * STEP + STEP, "gold_block")
        goal = (x0 + size + 4, Y + 1, z0 + exit * STEP + 1)
        print(f"setblock {goal[0] + 2} {Y + 1} {goal[2]} diamond_block")
    x0, entry = x0 + size, exit
print(f"tp Speedrunner {X0 + 2} {Y + 1} {Z0 + 2} -90 0")
print("# goal", *goal, file=sys.stderr)
