package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;

/**
 * A place in solid rock where a Nether portal gets cast. In front of the bot a small room is dug out, and behind it a hole in
 * the shape of the frame. The rock around it keeps the water and the lava in place.
 *
 * <p>Seen from the bot, x goes right from 0 to 3, y goes up from the lowest frame blocks at 0, and z goes away from it: it
 * stands at x 1, y 1, z -2, the frame is at z 0, and at z 1 is the wall everything is poured against.
 */
final class PortalSite {
    /**
     * Frame blocks in the order they are cast, and the place of the water that turns each into obsidian. That is right next to it
     * or above that, because water runs towards the nearest hole and may not go sideways at all.
     */
    private static final int[][] CASTS = {
            {1, 0, 1, 1}, {0, 1, 1, 1}, {2, 0, 2, 1}, {3, 1, 2, 1},
            {0, 2, 1, 3}, {0, 3, 1, 3}, {3, 2, 2, 3}, {3, 3, 2, 3},
            // The last water has to be where it can be seen past the frame, because it is in the way until it is gone.
            {2, 4, 1, 4}, {1, 4, 0, 4}};
    private static final int MARGIN = 2, MOST_HOLES = 3, SEARCH = 10, SEARCH_HEIGHT = 3;
    /** In seconds: a block further from the lava, there and back for every bucket, a block to dig away, and a hole to close. */
    private static final double FURTHER = 4.5, DIG = 0.5, HOLE = 1.5, WRONG_WAY = 90;

    record Cast(BlockPos block, BlockPos water) {}

    /** How often something went wrong here. */
    int failures;
    final BlockPos stand;
    final Direction ahead;
    private final Direction right;

    private PortalSite(BlockPos stand, Direction ahead) {
        this.stand = stand;
        this.ahead = ahead;
        right = ahead.getClockWise();
    }

    private BlockPos at(int x, int y, int z) {
        return stand.relative(right, x - 1).above(y - 1).relative(ahead, z + 2);
    }

    /** What has to be empty, in the order it is dug. */
    List<BlockPos> room() {
        List<BlockPos> room = new ArrayList<>();
        for (int y = 1; y <= 3; y++) room.add(at(1, y, -2));
        for (int z = -1; z <= 0; z++) {
            for (int y = 2; y <= 4; y++) for (int x : new int[] {1, 2, 0, 3}) room.add(at(x, y, z));
            for (int x : new int[] {1, 2, 0, 3}) room.add(at(x, 1, z));
        }
        room.add(at(1, 0, 0));
        room.add(at(2, 0, 0));
        return room;
    }

    List<Cast> casts() {
        List<Cast> casts = new ArrayList<>();
        for (int[] cast : CASTS) casts.add(new Cast(at(cast[0], cast[1], 0), at(cast[2], cast[3], 0)));
        return casts;
    }

    List<BlockPos> inside() {
        List<BlockPos> inside = new ArrayList<>();
        for (int y = 1; y <= 3; y++) for (int x = 1; x <= 2; x++) inside.add(at(x, y, 0));
        return inside;
    }

    BlockPos threshold() {
        return at(1, 0, 0);
    }

    BlockPos wallBehind(BlockPos cell) {
        return cell.relative(ahead);
    }

    /**
     * The quickest place to build it around the bot, with the frame along this axis if that is not null: the game looks for a place
     * on the other side that fits that, so it decides where it comes out. It stands at the lava. Null when there is too little rock or something wet everywhere. */
    static PortalSite choose(Memory memory, BlockPos around, LongPredicate skipped, Direction.Axis along) {
        PortalSite best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        for (BlockPos stand : BlockPos.withinManhattan(around, SEARCH, SEARCH_HEIGHT, SEARCH)) {
            // They come nearest first.
            int distance = stand.distManhattan(around);
            if (distance * FURTHER >= bestCost) break;
            if (skipped.test(stand.asLong()) || Double.isNaN(Route.floor(memory, stand.getX(), stand.getY(), stand.getZ()))) continue;
            for (Direction ahead : Direction.Plane.HORIZONTAL) {
                PortalSite site = new PortalSite(stand.immutable(), ahead);
                int holes = site.holes(memory);
                if (holes > MOST_HOLES) continue;
                double cost = distance * FURTHER + holes * HOLE + site.digs(memory) * DIG + (along == null || site.right.getAxis() == along ? 0 : WRONG_WAY);
                if (cost < bestCost) {
                    best = site;
                    bestCost = cost;
                }
            }
        }
        return best;
    }

    /** How much of the room is not open yet, as far as it knows. */
    private int digs(Memory memory) {
        int digs = 0;
        for (BlockPos pos : room()) if (!isOpen(memory, pos)) digs++;
        return digs;
    }

    private int holes(Memory memory) {
        for (int x = -MARGIN; x <= 3 + MARGIN; x++) {
            for (int y = -MARGIN; y <= 4 + MARGIN; y++) {
                for (int z = -2; z <= 1 + MARGIN; z++) {
                    BlockPos pos = at(x, y, z);
                    byte kind = memory.kind(pos.getX(), pos.getY(), pos.getZ());
                    if (kind == Cells.DANGER || kind == Cells.WATER) return MOST_HOLES + 1;
                }
            }
        }
        int holes = 0;
        for (int x = 0; x <= 3; x++) {
            for (int y = 0; y <= 4; y++) {
                if (isOpen(memory, at(x, y, 1))) holes++;
            }
            if (isOpen(memory, at(x, 0, -1))) holes++;
        }
        for (int y = 0; y <= 4; y++) {
            if (isOpen(memory, at(-1, y, 0))) holes++;
            if (isOpen(memory, at(4, y, 0))) holes++;
        }
        return holes;
    }

    private static boolean isOpen(Memory memory, BlockPos pos) {
        return memory.kind(pos.getX(), pos.getY(), pos.getZ()) == Cells.OPEN;
    }
}
