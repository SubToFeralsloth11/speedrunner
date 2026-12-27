package dev.speedrunner;

import it.unimi.dsi.fastutil.chars.Char2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.LongPredicate;

/**
 * Plans a way to a place using only the bot's memory. Space it has not seen counts as slow but open, so a route can lead
 * into the unknown; the bot then looks there and plans again with what it finds.
 */
final class Route {
    enum Move { WALK, GAP, DROP, SWIM }

    /** Where a route should lead. */
    interface Goal {
        /** About how many ticks it still takes from here. */
        double ticksFrom(int x, int y, int z);

        boolean reached(int x, int y, int z);
    }

    /** What the bot can do about blocks in the way. */
    interface Tools {
        /** Negative when it cannot be dug. */
        double digTicks(char cell);

        int spareBlocks();

        /** Above this height it may dig straight down without knowing what is below. */
        int gambleAbove();

        /** How far it may fall because it can catch itself with water at the bottom. */
        int clutchDrop();
    }

    /** One place to stand. A guess is a place that has not been seen yet. For some a floor has to be placed first. */
    record Step(int x, int y, int z, double floor, Move move, boolean guess, boolean place) {
        Vec3 pos() {
            return new Vec3(x + 0.5, floor, z + 0.5);
        }

        long key() {
            return BlockPos.asLong(x, y, z);
        }
    }

    private record Open(int node, double score) {}

    private static final int MAX_NODES = 6000, MAX_NODES_DIGGING = 9000, MAX_NODES_MAZE = 60000;
    /** Costs are in ticks. */
    private static final double RUN = 3.6, GUESS = 2.5, SWIM = 7, UP = 3, DOWN = 1, GAP = 6, LONG_GAP = 14, CLUTCH = 45, LOOK_OVER = 40, NEAR_DANGER = 12,
            BRIDGE = 14, BRIDGE_ON = 2, PILLAR = 10, DIG_EXTRA = 5, GAMBLE = 1, DEEP_GAP = 70, DIG_WET = 120, UNDER_WATER = 60, GUESS_DIGGING = 9,
            LEDGE = 14, DEADLY_GAP = 110, DEADLY_BRIDGE = 60, DEADLY_BRIDGE_ON = 10;
    private static final double IMPOSSIBLE = 1e9;
    /** Falling farther than this hurts. */
    static final int SAFE_DROP = 3;
    private static final int WATER_DROP = 16, LEAST_CLUTCH = 8;
    static final double STEP_HEIGHT = 0.6;
    static final double NO_FLOOR = Double.NaN;
    private static final int[][] WAYS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    private final Memory memory;
    private final LongPredicate avoid;
    private final Goal goal;
    private final Tools tools;
    private final int maxNodes;
    private final double guessCost;
    private final Char2DoubleOpenHashMap digTicks = new Char2DoubleOpenHashMap();

    private final Long2IntOpenHashMap index = new Long2IntOpenHashMap();
    private final PriorityQueue<Open> open = new PriorityQueue<>((a, b) -> Double.compare(a.score, b.score));
    private Step[] steps = new Step[1024];
    private double[] costs = new double[1024];
    private int[] parents = new int[1024];
    private boolean[] done = new boolean[1024];
    private int count;

    private Route(Memory memory, Goal goal, Tools tools, LongPredicate avoid, int maxNodes) {
        this.memory = memory;
        this.goal = goal;
        this.tools = tools;
        this.avoid = avoid;
        this.maxNodes = maxNodes;
        guessCost = tools == null ? GUESS : GUESS_DIGGING;
        index.defaultReturnValue(-1);
        digTicks.defaultReturnValue(Double.NaN);
    }

    /**
     * The steps from the start to the goal, or to the closest place it could find. Empty when there is nowhere to go.
     * Without tools it stays on open ground.
     */
    static List<Step> plan(Memory memory, Step start, Goal goal, Tools tools, LongPredicate avoid) {
        return new Route(memory, goal, tools, avoid, tools == null ? MAX_NODES : MAX_NODES_DIGGING).search(start);
    }

    /** Takes all the time it needs, for ways that lead far away from the goal first. */
    static List<Step> planMaze(Memory memory, Step start, Goal goal, LongPredicate avoid) {
        return new Route(memory, goal, null, avoid, MAX_NODES_MAZE).search(start);
    }

    private List<Step> search(Step start) {
        add(start, 0, -1);
        int closest = 0;
        double closestDistance = distance(start);
        boolean arrived = false;
        while (!open.isEmpty() && count < maxNodes) {
            int node = open.poll().node;
            if (done[node]) continue;
            done[node] = true;
            Step step = steps[node];
            double distance = distance(step);
            if (distance < closestDistance) {
                closest = node;
                closestDistance = distance;
            }
            if (goal.reached(step.x, step.y, step.z)) {
                closest = node;
                arrived = true;
                break;
            }
            expand(node);
        }
        if (!arrived && maxNodes == MAX_NODES_MAZE) closest = newest();
        List<Step> result = new ArrayList<>();
        for (int node = closest; node > 0; node = parents[node]) result.add(steps[node]);
        return result.reversed();
    }

    /** With no way to the goal in sight, the nearest place that it knows nothing about, or else the one it has been to least. */
    private int newest() {
        int best = 0;
        double bestCost = Double.MAX_VALUE;
        for (int node = 1; node < count; node++) {
            if (!done[node]) continue;
            Step step = steps[node];
            double cost = costs[node] + (step.guess ? 0 : 400 + 300.0 * Math.min(20, memory.visits(step.x, step.z)));
            if (cost >= bestCost) continue;
            best = node;
            bestCost = cost;
        }
        return best;
    }

    private double distance(Step step) {
        return goal.ticksFrom(step.x, step.y, step.z);
    }

    private void add(Step step, double cost, int parent) {
        long key = step.key();
        int node = index.get(key);
        if (node >= 0) {
            if (done[node] || costs[node] <= cost) return;
        } else {
            if (parent >= 0 && avoid.test(key)) return;
            node = count++;
            if (node == steps.length) {
                steps = Arrays.copyOf(steps, node * 2);
                costs = Arrays.copyOf(costs, node * 2);
                parents = Arrays.copyOf(parents, node * 2);
                done = Arrays.copyOf(done, node * 2);
            }
            index.put(key, node);
        }
        steps[node] = step;
        costs[node] = cost;
        parents[node] = parent;
        open.add(new Open(node, cost + distance(step)));
    }

    private void expand(int node) {
        Step from = steps[node];
        for (int i = 0; i < WAYS.length; i++) {
            int dx = WAYS[i][0], dz = WAYS[i][1];
            boolean diagonal = i >= 4;
            if (diagonal && !(passable(from.x + dx, from.y, from.z) && passable(from.x, from.y, from.z + dz))) continue;
            Integer landed = step(node, from, dx, dz, diagonal ? 1.414 : 1);
            if (diagonal || from.guess) continue;
            if (landed == null) jumpGap(node, from, dx, dz);
            // Above the way it came, it can still dig down next to itself.
            if (tools != null && (landed == null || landed > from.y)) digAcross(node, from, dx, dz);
        }
        if (tools != null && !from.guess && from.move != Move.SWIM) digUpOrDown(node, from);
    }

    /** Goes one block over, up or down by digging, and by placing a floor where there is none. */
    private void digAcross(int node, Step from, int dx, int dz) {
        int x = from.x + dx, y = from.y, z = from.z + dz;
        // Digging without solid ground, in the water, takes 25 times as long.
        double slow = from.move == Move.SWIM && memory.kind(from.x, from.y - 1, from.z) != Cells.SOLID ? 25 : 1;
        double level = (clear(x, y + 1, z) + clear(x, y, z)) * slow;
        byte floor = memory.kind(x, y - 1, z);
        if (floor == Cells.SOLID || floor == Cells.UNKNOWN) {
            dug(node, x, y, z, level, floor == Cells.UNKNOWN, false);
        } else if ((floor == Cells.OPEN || floor == Cells.WATER) && tools.spareBlocks() > 0) {
            // Once it is going, it goes on at walking speed.
            dug(node, x, y, z, level + (goesOnBridging(node, from, dx, dz) ? BRIDGE_ON : BRIDGE), false, true, goesOnBridging(node, from, dx, dz));
        }
        if (memory.kind(x, y, z) == Cells.SOLID) {
            dug(node, x, y + 1, z, (clear(from.x, y + 2, from.z) + clear(x, y + 2, z) + clear(x, y + 1, z)) * slow + UP, false, false);
        }
        if (from.move == Move.SWIM) return;
        byte lower = memory.kind(x, y - 2, z);
        if (lower == Cells.SOLID || lower == Cells.UNKNOWN) {
            dug(node, x, y - 1, z, level + clear(x, y - 1, z) + DOWN, lower == Cells.UNKNOWN, false);
        }
    }

    /** Whether the last two steps put down blocks in this same direction. */
    private boolean goesOnBridging(int node, Step from, int dx, int dz) {
        if (!from.place) return false;
        int before = parents[node];
        if (before < 0) return false;
        Step last = steps[before];
        return last.place && last.y == from.y && from.x - last.x == dx && from.z - last.z == dz;
    }

    private void digUpOrDown(int node, Step from) {
        if (memory.kind(from.x, from.y - 1, from.z) == Cells.SOLID) {
            byte lower = memory.kind(from.x, from.y - 2, from.z);
            // Straight down into the unknown is a gamble, for heights where a fall is all that can go wrong.
            boolean gamble = lower == Cells.UNKNOWN && from.y > tools.gambleAbove();
            if (lower == Cells.SOLID || gamble) dug(node, from.x, from.y - 1, from.z, clear(from.x, from.y - 1, from.z) + (gamble ? GAMBLE : 0), gamble, false);
        }
        if (tools.spareBlocks() > 0 && !from.place) {
            dug(node, from.x, from.y + 1, from.z, clear(from.x, from.y + 2, from.z) + PILLAR, false, true);
        } else if (tools.spareBlocks() > 3) {
            dug(node, from.x, from.y + 1, from.z, clear(from.x, from.y + 2, from.z) + PILLAR + 4, false, true);
        }
    }

    private void dug(int node, int x, int y, int z, double work, boolean guess, boolean place) {
        dug(node, x, y, z, work, guess, place, false);
    }

    private void dug(int node, int x, int y, int z, double work, boolean guess, boolean place, boolean quick) {
        if (work >= IMPOSSIBLE) return;
        double cost = RUN + work + (guess ? guessCost : 0) + (nearDanger(x, y, z) ? NEAR_DANGER : 0) + ledge(x, y, z);
        // The longer it is up there, the more can happen.
        if (place && memory.perilous() && deep(x, y, z)) cost += quick ? DEADLY_BRIDGE_ON : DEADLY_BRIDGE;
        add(new Step(x, y, z, y, Move.WALK, guess, place), costs[node] + cost, node);
    }

    /** The time it takes to empty a cell. */
    private double clear(int x, int y, int z) {
        char cell = memory.cell(x, y, z);
        switch (Cells.kind(cell)) {
            case Cells.OPEN: return 0;
            case Cells.WATER: return SWIM - RUN;
            case Cells.UNKNOWN: return guessCost + (memory.isUnderWater(x, y, z) ? UNDER_WATER : 0);
            case Cells.DANGER: return IMPOSSIBLE;
            default:
        }
        double ticks = digTicks.get(cell);
        if (Double.isNaN(ticks)) {
            ticks = tools.digTicks(cell);
            digTicks.put(cell, ticks);
        }
        if (ticks < 0) return IMPOSSIBLE;
        double wet = 0;
        for (int i = 0; i < 5; i++) {
            byte next = i == 4 ? memory.kind(x, y + 1, z) : memory.kind(x + WAYS[i][0], y, z + WAYS[i][1]);
            if (next == Cells.DANGER) return IMPOSSIBLE; // it could be lava, which would come out
            if (next == Cells.WATER) wet = DIG_WET;
        }
        return ticks + DIG_EXTRA + (wet == 0 && memory.isUnderWater(x, y, z) ? UNDER_WATER : wet);
    }

    /** The first block that is in the way of getting from one step to the next, or null. */
    static BlockPos obstacle(Memory memory, Step from, Step to) {
        if (to.move == Move.GAP) return null;
        int dx = Math.abs(to.x - from.x), dz = Math.abs(to.z - from.z);
        if (dx + dz > 1) return null;
        int top = Math.max(from.y, to.y) + 1;
        if (to.y > from.y && blocks(memory.kind(from.x, from.y + 2, from.z))) return new BlockPos(from.x, from.y + 2, from.z);
        for (int y = dx + dz == 0 ? to.y + (to.y > from.y ? 1 : 0) : top; y >= to.y; y--) {
            if (blocks(memory.kind(to.x, y, to.z)) && !(y == to.y && to.floor > y)) return new BlockPos(to.x, y, to.z);
        }
        return null;
    }

    /** Tries one block over, on the same level, up one, or down. Returns the height of the floor it found close by, or null. */
    private Integer step(int node, Step from, int dx, int dz, double length) {
        int x = from.x + dx, z = from.z + dz;
        for (int y : new int[] {from.y, from.y + 1, from.y - 1}) {
            double floor = floor(memory, x, y, z);
            if (Double.isNaN(floor)) continue;
            double rise = floor - from.floor;
            if (rise > 1.25) continue;
            // Going up a block takes a jump, which needs room above the head, and is only done straight on.
            if (rise > STEP_HEIGHT && (length > 1 || blocked(from.x, from.y + 2, from.z))) continue;
            if (y < from.y && !passable(x, from.y, z)) continue;
            reach(node, from, x, y, z, floor, length, rise > STEP_HEIGHT ? UP : rise < -STEP_HEIGHT ? DOWN : 0);
            return y;
        }
        if (!passable(x, from.y, z)) return null;
        if (length == 1) drop(node, from, x, z);
        guess(node, from, x, z, length);
        return null;
    }

    private void reach(int node, Step from, int x, int y, int z, double floor, double length, double extra) {
        boolean water = memory.kind(x, y, z) == Cells.WATER;
        double cost = (water ? SWIM : RUN) * length + extra;
        if (memory.kind(x, y + 1, z) == Cells.UNKNOWN) cost += guessCost;
        if (nearDanger(x, y, z)) cost += NEAR_DANGER;
        cost += ledge(x, y, z);
        add(new Step(x, y, z, floor, water ? Move.SWIM : Move.WALK, false, false), costs[node] + cost, node);
    }

    private void drop(int node, Step from, int x, int z) {
        int clutch = tools == null || unsteady(from) ? 0 : tools.clutchDrop();
        for (int down = 2; down <= Math.max(WATER_DROP, clutch); down++) {
            byte passed = memory.kind(x, from.y - down + 1, z);
            if (passed == Cells.UNKNOWN && clutch > 0 && down > SAFE_DROP) {
                // From the edge it can look over and see how far it goes down.
                add(new Step(x, from.y - down + 1, z, from.y - down + 1, Move.DROP, true, false), costs[node] + RUN + CLUTCH + LOOK_OVER, node);
            }
            if (passed != Cells.OPEN) return;
            double floor = floor(memory, x, from.y - down, z);
            if (Double.isNaN(floor)) continue;
            if (from.floor - floor <= SAFE_DROP + 0.01 || memory.kind(x, from.y - down, z) == Cells.WATER) {
                if (down <= WATER_DROP) reach(node, from, x, from.y - down, z, floor, 1, DOWN * down);
            } else if (down >= LEAST_CLUTCH && down <= clutch && holdsWater(x, from.y - down, z)) {
                add(new Step(x, from.y - down, z, floor, Move.DROP, false, false), costs[node] + RUN + CLUTCH + DOWN * down, node);
            }
            return;
        }
    }

    private static boolean unsteady(Step from) {
        return from.move == Move.SWIM || from.place;
    }

    /** Water has to stand on it, and it may drift a little on the way down. Leaves and slabs would soak it up. */
    private boolean holdsWater(int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) if (memory.kind(x + dx, y - 1, z + dz) == Cells.DANGER || memory.kind(x + dx, y, z + dz) == Cells.DANGER) return false;
        return memory.kind(x, y, z) == Cells.OPEN && memory.kind(x, y - 1, z) == Cells.SOLID && !Cells.state(memory.cell(x, y - 1, z)).hasProperty(BlockStateProperties.WATERLOGGED);
    }

    /** Assumes the floor carries on where nothing is known. */
    private void guess(int node, Step from, int x, int z, double length) {
        for (int up = 0; up <= (length == 1 ? 2 : 0); up++) {
            int y = up == 2 ? from.y - 1 : from.y + up;
            byte feet = memory.kind(x, y, z), below = memory.kind(x, y - 1, z);
            if (feet != Cells.UNKNOWN && !(feet == Cells.OPEN && below == Cells.UNKNOWN)) continue;
            if (below != Cells.UNKNOWN && below != Cells.SOLID) continue;
            if (blocked(x, y + 1, z)) continue;
            add(new Step(x, y, z, y, Move.WALK, true, false), costs[node] + (RUN + guessCost) * length + (up == 0 ? 0 : UP), node);
        }
    }

    /** A running jump over a gap of one or two blocks. */
    private void jumpGap(int node, Step from, int dx, int dz) {
        if (from.move == Move.SWIM || from.place || blocked(from.x, from.y + 2, from.z)) return;
        for (int far = 1; far <= 4; far++) {
            int x = from.x + dx * far, z = from.z + dz * far;
            if (memory.kind(x, from.y, z) == Cells.UNKNOWN || !passable(x, from.y, z) || blocked(x, from.y + 2, z)) return;
            if (far == 1) continue;
            for (int y = from.y; y >= from.y - 1; y--) {
                double floor = floor(memory, x, y, z);
                if (Double.isNaN(floor) || memory.kind(x, y, z) == Cells.WATER) continue;
                if (far == 4 && (y == from.y - 1 || !hasRunUp(from, dx, dz))) break;
                double cost = RUN * far + (far == 4 ? LONG_GAP : GAP) + (deep(from.x + dx, from.y, from.z + dz) ? memory.perilous() ? DEADLY_GAP : DEEP_GAP : 0) + (nearDanger(x, y, z) ? NEAR_DANGER : 0);
                add(new Step(x, y, z, floor, Move.GAP, false, false), costs[node] + cost, node);
                return;
            }
        }
    }

    /** Two more blocks in a line behind it to get up to speed. */
    private boolean hasRunUp(Step from, int dx, int dz) {
        for (int back = 1; back <= 2; back++) {
            int x = from.x - dx * back, z = from.z - dz * back;
            if (memory.kind(x, from.y - 1, z) != Cells.SOLID || !passable(x, from.y, z) || blocked(x, from.y + 2, z)) return false;
        }
        return true;
    }

    /** Falling in here would hurt, or it cannot be ruled out. */
    private boolean deep(int x, int y, int z) {
        for (int down = 1; down <= SAFE_DROP + 1; down++) {
            byte kind = memory.kind(x, y - down, z);
            if (kind == Cells.SOLID || kind == Cells.LOW || kind == Cells.TALL || kind == Cells.WATER) return false;
        }
        return true;
    }

    /** Room for a body in this cell and the one above, as far as is known. */
    private boolean passable(int x, int y, int z) {
        byte feet = memory.kind(x, y, z);
        return (feet == Cells.OPEN || feet == Cells.WATER || feet == Cells.UNKNOWN || feet == Cells.LOW) && !blocked(x, y + 1, z);
    }

    private boolean blocked(int x, int y, int z) {
        return blocks(memory.kind(x, y, z));
    }

    static boolean blocks(byte kind) {
        return kind == Cells.SOLID || kind == Cells.LOW || kind == Cells.TALL || kind == Cells.DANGER;
    }

    /** What it costs to walk along a drop where falling is deadly. */
    private double ledge(int x, int y, int z) {
        if (!memory.perilous()) return 0;
        for (int i = 0; i < 4; i++) {
            int nx = x + WAYS[i][0], nz = z + WAYS[i][1];
            if (memory.kind(nx, y, nz) == Cells.OPEN && memory.kind(nx, y - 1, nz) == Cells.OPEN && deep(nx, y, nz)) return LEDGE;
        }
        return 0;
    }

    private boolean nearDanger(int x, int y, int z) {
        for (int i = 0; i < 4; i++) {
            int nx = x + WAYS[i][0], nz = z + WAYS[i][1];
            if (memory.kind(nx, y, nz) == Cells.DANGER || memory.kind(nx, y - 1, nz) == Cells.DANGER) return true;
        }
        return false;
    }

    /** How high the feet would be when standing in this cell, or {@link #NO_FLOOR}. In water it is the bottom of the surface block. */
    static double floor(Memory memory, int x, int y, int z) {
        char cell = memory.cell(x, y, z);
        byte feet = Cells.kind(cell), head = memory.kind(x, y + 1, z);
        if (blocks(head)) return NO_FLOOR;
        switch (feet) {
            case Cells.WATER:
                return head == Cells.WATER ? NO_FLOOR : y;
            case Cells.LOW:
                float height = Cells.height(cell);
                return height > 0.2 && blocks(memory.kind(x, y + 2, z)) ? NO_FLOOR : y + height;
            case Cells.OPEN:
                return memory.kind(x, y - 1, z) == Cells.SOLID ? y : NO_FLOOR;
            default:
                return NO_FLOOR;
        }
    }
}
