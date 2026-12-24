package dev.speedrunner;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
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
    enum Move { WALK, GAP, SWIM }

    /** One place to stand. A guess is a place that has not been seen yet. */
    record Step(int x, int y, int z, double floor, Move move, boolean guess) {
        Vec3 pos() {
            return new Vec3(x + 0.5, floor, z + 0.5);
        }

        long key() {
            return BlockPos.asLong(x, y, z);
        }
    }

    private record Open(int node, double score) {}

    private static final int MAX_NODES = 6000;
    /** Costs are in ticks. */
    private static final double RUN = 3.6, HEURISTIC = 3.4, GUESS = 2.5, SWIM = 7, UP = 3, DOWN = 1, GAP = 6, NEAR_DANGER = 12;
    /** Falling farther than this hurts. */
    static final int SAFE_DROP = 3;
    private static final int WATER_DROP = 16;
    static final double STEP_HEIGHT = 0.6;
    static final double NO_FLOOR = Double.NaN;
    private static final int[][] WAYS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    private final Memory memory;
    private final LongPredicate avoid;
    private final BlockPos goal;

    private final Long2IntOpenHashMap index = new Long2IntOpenHashMap();
    private final PriorityQueue<Open> open = new PriorityQueue<>((a, b) -> Double.compare(a.score, b.score));
    private Step[] steps = new Step[1024];
    private double[] costs = new double[1024];
    private int[] parents = new int[1024];
    private boolean[] done = new boolean[1024];
    private int count;

    private Route(Memory memory, BlockPos goal, LongPredicate avoid) {
        this.memory = memory;
        this.goal = goal;
        this.avoid = avoid;
        index.defaultReturnValue(-1);
    }

    /**
     * The steps from the start to within {@code reach} blocks of the goal, or to the closest place it could find.
     * Empty when there is nowhere to go.
     */
    static List<Step> plan(Memory memory, Step start, BlockPos goal, double reach, LongPredicate avoid) {
        return new Route(memory, goal, avoid).search(start, reach);
    }

    private List<Step> search(Step start, double reach) {
        add(start, 0, -1);
        int closest = 0;
        double closestDistance = distance(start);
        while (!open.isEmpty() && count < MAX_NODES) {
            int node = open.poll().node;
            if (done[node]) continue;
            done[node] = true;
            double distance = distance(steps[node]);
            if (distance < closestDistance) {
                closest = node;
                closestDistance = distance;
            }
            if (distance <= reach) break;
            expand(node);
        }
        List<Step> result = new ArrayList<>();
        for (int node = closest; node > 0; node = parents[node]) result.add(steps[node]);
        return result.reversed();
    }

    private double distance(Step step) {
        double dx = Math.abs(step.x - goal.getX()), dz = Math.abs(step.z - goal.getZ());
        return Math.max(dx, dz) + 0.414 * Math.min(dx, dz) + 0.7 * Math.abs(step.y - goal.getY());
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
        open.add(new Open(node, cost + HEURISTIC * distance(step)));
    }

    private void expand(int node) {
        Step from = steps[node];
        for (int i = 0; i < WAYS.length; i++) {
            int dx = WAYS[i][0], dz = WAYS[i][1];
            boolean diagonal = i >= 4;
            if (diagonal && !(passable(from.x + dx, from.y, from.z) && passable(from.x, from.y, from.z + dz))) continue;
            boolean landed = step(node, from, dx, dz, diagonal ? 1.414 : 1);
            if (!landed && !diagonal && !from.guess) jumpGap(node, from, dx, dz);
        }
    }

    /** Tries one block over, on the same level, up one, or down. Says whether there was a floor close by. */
    private boolean step(int node, Step from, int dx, int dz, double length) {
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
            return true;
        }
        if (!passable(x, from.y, z)) return false;
        if (length == 1) drop(node, from, x, z);
        guess(node, from, x, z, length);
        return false;
    }

    private void reach(int node, Step from, int x, int y, int z, double floor, double length, double extra) {
        boolean water = memory.kind(x, y, z) == Cells.WATER;
        double cost = (water ? SWIM : RUN) * length + extra;
        if (memory.kind(x, y + 1, z) == Cells.UNKNOWN) cost += GUESS;
        if (nearDanger(x, y, z)) cost += NEAR_DANGER;
        add(new Step(x, y, z, floor, water ? Move.SWIM : Move.WALK, false), costs[node] + cost, node);
    }

    private void drop(int node, Step from, int x, int z) {
        for (int down = 2; down <= WATER_DROP; down++) {
            byte passed = memory.kind(x, from.y - down + 1, z);
            if (passed != Cells.OPEN) return;
            double floor = floor(memory, x, from.y - down, z);
            if (Double.isNaN(floor)) continue;
            if (from.floor - floor <= SAFE_DROP + 0.01 || memory.kind(x, from.y - down, z) == Cells.WATER) {
                reach(node, from, x, from.y - down, z, floor, 1, DOWN * down);
            }
            return;
        }
    }

    /** Assumes the floor carries on where nothing is known. */
    private void guess(int node, Step from, int x, int z, double length) {
        for (int up = 0; up <= (length == 1 ? 2 : 0); up++) {
            int y = up == 2 ? from.y - 1 : from.y + up;
            byte feet = memory.kind(x, y, z), below = memory.kind(x, y - 1, z);
            if (feet != Cells.UNKNOWN && !(feet == Cells.OPEN && below == Cells.UNKNOWN)) continue;
            if (below != Cells.UNKNOWN && below != Cells.SOLID) continue;
            if (blocked(x, y + 1, z)) continue;
            add(new Step(x, y, z, y, Move.WALK, true), costs[node] + (RUN + GUESS) * length + (up == 0 ? 0 : UP), node);
        }
    }

    /** A running jump over a gap of one or two blocks. */
    private void jumpGap(int node, Step from, int dx, int dz) {
        if (from.move == Move.SWIM || blocked(from.x, from.y + 2, from.z)) return;
        for (int far = 1; far <= 3; far++) {
            int x = from.x + dx * far, z = from.z + dz * far;
            if (memory.kind(x, from.y, z) == Cells.UNKNOWN || !passable(x, from.y, z) || blocked(x, from.y + 2, z)) return;
            if (far == 1) continue;
            for (int y = from.y; y >= from.y - 1; y--) {
                double floor = floor(memory, x, y, z);
                if (Double.isNaN(floor) || memory.kind(x, y, z) == Cells.WATER) continue;
                double cost = RUN * far + GAP + (nearDanger(x, y, z) ? NEAR_DANGER : 0);
                add(new Step(x, y, z, floor, Move.GAP, false), costs[node] + cost, node);
                return;
            }
        }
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
