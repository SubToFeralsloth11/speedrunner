package dev.speedrunner;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/** Questions about the remembered ground close by. */
final class Ground {
    private static final double SAMPLE = 0.3;

    private Ground() {}

    /** The cell the feet are in. Blocks like dirt paths and soul sand are a little lower than a full block, but count as one. */
    static int feetCell(double y) {
        return Mth.floor(y + 0.2);
    }

    /** The height of the floor at this spot that is at most one block above or below, or {@link Route#NO_FLOOR}. */
    static double floorNear(Memory memory, double x, double height, double z) {
        int bx = Mth.floor(x), y = feetCell(height), bz = Mth.floor(z);
        for (int up : new int[] {0, 1, -1}) {
            double floor = Route.floor(memory, bx, y + up, bz);
            if (!Double.isNaN(floor) && Math.abs(floor - height) <= 1.25) return floor;
        }
        return Route.NO_FLOOR;
    }

    /**
     * Whether a body can go straight from one point to the other over known ground, going up or down at most a block at a time.
     * For a jump, it must also not go up, and there must be room above the head.
     */
    static boolean straight(Memory memory, Vec3 from, Vec3 to, double halfWidth, boolean jumping) {
        double dx = to.x - from.x, dz = to.z - from.z, length = Math.hypot(dx, dz);
        if (length < 1e-4) return true;
        int samples = Mth.ceil(length / SAMPLE);
        double sideX = -dz / length * halfWidth, sideZ = dx / length * halfWidth;
        for (int side = -1; side <= 1; side += 2) {
            double height = from.y;
            for (int i = 0; i <= samples; i++) {
                double x = from.x + dx * i / samples + sideX * side, z = from.z + dz * i / samples + sideZ * side;
                double floor = floorNear(memory, x, height, z);
                if (Double.isNaN(floor)) return false;
                int bx = Mth.floor(x), by = feetCell(floor), bz = Mth.floor(z);
                if (memory.kind(bx, by, bz) == Cells.WATER) return false;
                if (floor - height > Route.STEP_HEIGHT && (jumping || Route.blocks(memory.kind(bx, by + 1, bz)))) return false;
                if (jumping && (Math.abs(floor - from.y) > 1.01 || Route.blocks(memory.kind(bx, feetCell(from.y) + 2, bz)))) return false;
                height = floor;
            }
        }
        return true;
    }

    /** Whether stepping off here is harmless, as far as is known. */
    static boolean safeBelow(Memory memory, Vec3 spot) {
        int x = Mth.floor(spot.x), y = feetCell(spot.y), z = Mth.floor(spot.z);
        for (int down = 0; down <= Route.SAFE_DROP + 1; down++) {
            switch (memory.kind(x, y - down, z)) {
                case Cells.OPEN: continue;
                case Cells.UNKNOWN, Cells.DANGER: return false;
                default: return true;
            }
        }
        return false;
    }
}
