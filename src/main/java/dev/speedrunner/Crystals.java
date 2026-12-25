package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Breaks the crystals that heal the dragon by throwing snowballs onto their towers, in an arc over the edge. */
final class Crystals {
    private static final double SPEED = 1.5, GRAVITY = 0.03, DRAG = 0.99, EDGE = 4.5, OFF = 1.2;
    private static final int[] DISTANCES = {18, 14, 22, 26, 11}, CLOSE_DISTANCES = {8, 7, 9, 6};
    private static final int HIGHEST = 26, HIGH = 96, PAUSE = 6, /** Then it waits to see whether one of the two hits. */ IN_THE_AIR = 54, MOST_THROWS = 10, MOST_THROWS_CAGED = 26, GIVE_UP = 900;

    private final Brain brain;
    private final Map<UUID, Integer> thrown = new HashMap<>();
    private EndCrystal target;
    private BlockPos stand;
    private int spent, last;
    private boolean safe;

    Crystals(Brain brain) {
        this.brain = brain;
    }

    private int most(EndCrystal crystal) {
        return isCaged(crystal) ? MOST_THROWS_CAGED : MOST_THROWS;
    }

    /** The next one to break. */
    private EndCrystal nearest(boolean waits) {
        EndCrystal best = null;
        double least = Double.MAX_VALUE;
        for (EndCrystal crystal : brain.bot.level().getEntitiesOfClass(EndCrystal.class, brain.bot.getBoundingBox().inflate(130))) {
            if (thrown.getOrDefault(crystal.getUUID(), 0) >= most(crystal)) continue;
            // Those in a cage take many more, so they come last.
            // There is only a short time to climb for the high ones, so then those come first.
            if (isHigh(crystal) && !safe && !waits) continue;
            double cost = across(crystal) + (isCaged(crystal) ? 1000 : 0) + (isHigh(crystal) ? safe ? -300 : 300 : 0);
            if (cost < least) {
                least = cost;
                best = crystal;
            }
        }
        return best;
    }

    /** Whether it can still break any. */
    boolean any() {
        return brain.count(Want.SNOWBALL) > 0 && nearest(true) != null;
    }

    /** For these it has to build a pillar, and the dragon knocks it off that. */
    private static boolean isHigh(EndCrystal crystal) {
        return crystal.getY() > HIGH;
    }

    private double across(EndCrystal crystal) {
        return crystal.position().subtract(brain.bot.position()).horizontalDistance();
    }

    private boolean isCaged(EndCrystal crystal) {
        BlockPos at = crystal.blockPosition();
        return brain.bot.level().getBlockState(at.offset(2, 1, 0)).is(Blocks.IRON_BARS) || brain.bot.level().getBlockState(at.offset(0, 1, 2)).is(Blocks.IRON_BARS)
                || brain.bot.level().getBlockState(at.offset(2, 0, 0)).is(Blocks.IRON_BARS);
    }

    /** Says whether there is anything left to do here. */
    boolean tick(boolean safe) {
        this.safe = safe;
        if (brain.count(Want.SNOWBALL) == 0) return false;
        if (target != null && target.isRemoved()) {
            brain.note("  broke a crystal, " + brain.bot.level().getEntitiesOfClass(EndCrystal.class, brain.bot.getBoundingBox().inflate(150)).size() + " left, " + brain.count(Want.SNOWBALL) + " snowballs");
            target = null;
        }
        if (target != null && (thrown.getOrDefault(target.getUUID(), 0) >= most(target) || ++spent > (isCaged(target) ? GIVE_UP * 3 : GIVE_UP))) {
            thrown.put(target.getUUID(), MOST_THROWS_CAGED);
            brain.note("  gives up on a crystal");
            target = null;
        }
        if (safe && target != null && !isHigh(target)) {
            EndCrystal high = nearest(false);
            if (high != null && isHigh(high)) target = null;
        }
        if (target == null) {
            target = nearest(false);
            if (target == null) return false;
            spent = 0;
            stand = place();
        }
        if (isHigh(target) && !safe) {
            // Back down until the dragon sits again.
            stand = null;
            target = null;
            return false;
        }
        if (stand == null) {
            thrown.put(target.getUUID(), MOST_THROWS_CAGED);
            target = null;
            return true;
        }
        if (!brain.bot.blockPosition().closerThan(stand, 1.8) || !brain.bot.onGround()) {
            if (brain.walker.go(new Goals.Near(stand, 1.2), true, brain.memory()) == Walker.Result.BLOCKED) {
                thrown.put(target.getUUID(), MOST_THROWS_CAGED);
                target = null;
            }
            return true;
        }
        brain.walker.legs.stay(brain.bot.position());
        Vec3 way = middle().subtract(brain.bot.getEyePosition());
        double pitch = isCaged(target) ? steepPitch(way.horizontalDistance(), way.y) : pitch(way.horizontalDistance(), way.y);
        if (Double.isNaN(pitch)) {
            stand = place();
            return true;
        }
        if (!brain.hands.select(Want.SNOWBALL.matches)) return false;
        double yaw = Math.toDegrees(Math.atan2(-way.x, way.z));
        brain.hands.lookAt(brain.bot.getEyePosition().add(Vec3.directionFromRotation((float) -pitch, (float) yaw).scale(10)), 0.4);
        boolean aimed = Math.abs(Mth.wrapDegrees(brain.bot.getYRot() - yaw)) < OFF && Math.abs(brain.bot.getXRot() + pitch) < OFF;
        if (aimed && brain.bot.tickCount - last >= (thrown.getOrDefault(target.getUUID(), 0) % 2 == 0 ? IN_THE_AIR : PAUSE)) {
            brain.hands.use();
            last = brain.bot.tickCount;
            thrown.merge(target.getUUID(), 1, Integer::sum);
        }
        return true;
    }

    private Vec3 middle() {
        return target.position().add(0, 0.9, 0);
    }

    /** Where to throw from: on the ground if it gets that high, and otherwise from the top of a pillar. */
    private BlockPos place() {
        Vec3 top = middle(), way = brain.bot.position().subtract(top).multiply(1, 0, 1).normalize();
        for (int up = 0; up <= HIGHEST; up += 2) {
            for (int distance : isCaged(target) ? CLOSE_DISTANCES : DISTANCES) {
                BlockPos ground = brain.bot.level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, BlockPos.containing(top.add(way.scale(distance))));
                if (ground.getY() < 40 || ground.getY() > 72) continue;
                double height = top.y - (ground.getY() + up + 1.62);
                if (!Double.isNaN(isCaged(target) ? steepPitch(distance, height) : pitch(distance, height))) return ground.above(up);
            }
        }
        return null;
    }

    /** Degrees upwards to come down on something almost straight, which goes through the bars on top of a cage. */
    private static double steepPitch(double across, double up) {
        for (double pitch = 89.5; pitch > 60; pitch -= 0.25) {
            double x = 0, y = -0.1, vx = SPEED * Math.cos(Math.toRadians(pitch)), vy = SPEED * Math.sin(Math.toRadians(pitch));
            for (int tick = 0; tick < 200 && (vy > 0 || y > up); tick++) {
                vx *= DRAG;
                vy = (vy - GRAVITY) * DRAG;
                x += vx;
                y += vy;
            }
            if (y > up - 1.5 && Math.abs(x - across) < 0.25) return pitch;
        }
        return Double.NaN;
    }

    /** Degrees upwards to hit something this far away and this much higher, clearing the edge of the tower. NaN when it cannot. */
    private static double pitch(double across, double up) {
        for (double pitch = 0; pitch < 85; pitch += 0.5) {
            double x = 0, y = -0.1, vx = SPEED * Math.cos(Math.toRadians(pitch)), vy = SPEED * Math.sin(Math.toRadians(pitch));
            boolean clear = true;
            while (x < across && y > -60) {
                double before = y, from = x;
                vx *= DRAG;
                vy = (vy - GRAVITY) * DRAG;
                x += vx;
                y += vy;
                double edge = across - EDGE;
                if (from < edge && x >= edge && before + (y - before) * (edge - from) / (x - from) < up - 0.8) clear = false;
                if (x >= across) {
                    double there = before + (y - before) * (across - from) / (x - from);
                    if (clear && Math.abs(there - up) < 0.4) return pitch;
                }
            }
        }
        return Double.NaN;
    }
}
