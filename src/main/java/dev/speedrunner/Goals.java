package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** The kinds of places a route can lead to. */
final class Goals {
    private static final double RUN = 3.4, CLIMB = 4;
    /** Going down through rock is slow, and saying so keeps the search from trying everything else first. */
    private static final double DIG_DOWN = 55;

    private Goals() {}

    private static double across(double dx, double dz) {
        dx = Math.abs(dx);
        dz = Math.abs(dz);
        return (Math.max(dx, dz) + 0.414 * Math.min(dx, dz)) * RUN;
    }

    /** Exactly there. */
    record At(BlockPos pos) implements Route.Goal {
        public double ticksFrom(int x, int y, int z) {
            return across(x - pos.getX(), z - pos.getZ()) + Math.abs(y - pos.getY()) * CLIMB;
        }

        public boolean reached(int x, int y, int z) {
            return x == pos.getX() && y == pos.getY() && z == pos.getZ();
        }
    }

    /** Anywhere within this many blocks. */
    record Near(BlockPos pos, double distance) implements Route.Goal {
        public double ticksFrom(int x, int y, int z) {
            return across(x - pos.getX(), z - pos.getZ()) + Math.abs(y - pos.getY()) * CLIMB;
        }

        public boolean reached(int x, int y, int z) {
            return pos.distToCenterSqr(x + 0.5, y + 0.5, z + 0.5) <= distance * distance;
        }
    }

    /** Close enough to click a block. */
    record Reach(BlockPos pos) implements Route.Goal {
        private static final double REACH = 3.9;

        public double ticksFrom(int x, int y, int z) {
            double above = pos.getY() - (y + 1.6);
            double up = above > 0 ? Math.max(0, above - 3) : Math.max(0, -above - 3);
            return Math.max(0, across(x - pos.getX(), z - pos.getZ()) - 2 * RUN) + up * CLIMB;
        }

        public boolean reached(int x, int y, int z) {
            if (x == pos.getX() && z == pos.getZ() && y > pos.getY()) return false; // not below its own feet
            return Vec3.atCenterOf(pos).distanceToSqr(x + 0.5, y + 1.62, z + 0.5) <= REACH * REACH;
        }
    }

    /** Close enough to a pool to fill a bucket, and not from underneath. */
    record Shore(BlockPos pos) implements Route.Goal {
        public double ticksFrom(int x, int y, int z) {
            return Math.max(0, across(x - pos.getX(), z - pos.getZ()) - 2 * RUN) + Math.max(0, pos.getY() - y) * 3 * CLIMB + Math.max(0, y - pos.getY() - 2) * CLIMB;
        }

        public boolean reached(int x, int y, int z) {
            return y >= pos.getY() && Vec3.atCenterOf(pos).distanceToSqr(x + 0.5, y + 1.62, z + 0.5) <= 3.9 * 3.9;
        }
    }

    /** Far off in one direction, at any height up to the top. Without that it would build towers into the sky. */
    record Towards(int goalX, int goalZ, int top, double distance) implements Route.Goal {
        public double ticksFrom(int x, int y, int z) {
            return across(x - goalX, z - goalZ) + Math.max(0, y - top) * 4 * CLIMB;
        }

        public boolean reached(int x, int y, int z) {
            return Math.hypot(x - goalX, z - goalZ) <= distance;
        }
    }

    /** Far off in one direction, while staying close to one height. */
    record Level(int goalX, int goalZ, int goalY, double distance) implements Route.Goal {
        public double ticksFrom(int x, int y, int z) {
            return across(x - goalX, z - goalZ) + Math.max(0, Math.abs(y - goalY) - 3) * DIG_DOWN;
        }

        public boolean reached(int x, int y, int z) {
            return Math.hypot(x - goalX, z - goalZ) <= distance;
        }
    }

    /** Up at this height, around somewhere. */
    record Up(BlockPos around, int height) implements Route.Goal {
        private static final double WIDE = 24;

        public double ticksFrom(int x, int y, int z) {
            return Math.max(0, height - y) * 3 * CLIMB + Math.max(0, across(x - around.getX(), z - around.getZ()) - WIDE * RUN);
        }

        public boolean reached(int x, int y, int z) {
            return y >= height;
        }
    }

    /** Anywhere at this height or below. */
    record Down(int goalY) implements Route.Goal {
        public double ticksFrom(int x, int y, int z) {
            return Math.max(0, y - goalY) * DIG_DOWN;
        }

        public boolean reached(int x, int y, int z) {
            return y <= goalY;
        }
    }

    /** Away from somewhere bad. */
    record Away(Vec3 from, double distance) implements Route.Goal {
        public double ticksFrom(int x, int y, int z) {
            return Math.max(0, distance - Math.hypot(x + 0.5 - from.x, z + 0.5 - from.z)) * RUN;
        }

        public boolean reached(int x, int y, int z) {
            return Math.hypot(x + 0.5 - from.x, z + 0.5 - from.z) >= distance;
        }
    }
}
