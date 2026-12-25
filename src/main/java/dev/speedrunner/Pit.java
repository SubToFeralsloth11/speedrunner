package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Hunts blazes from a hole two deep, right next to their spawner. Its eyes are just below the edge, so they only see it from close
 * above, and there the axe reaches them.
 */
final class Pit extends Activity {
    private static final int GETTING_IN = 900, NOBODY = 2400, QUIET = 50;
    private static final double REACH = 3.4, SEEN_FROM = 24, CATCHES = 1.35;
    /** What a stone axe does. */
    private static final float LAST_BLOW = 9;
    private static final float FIT = 19, HURT = 12;

    private final BlockPos bottom;
    private int since, lastSeen;
    private boolean in, inside, closes;

    private Pit(Brain brain, BlockPos bottom) {
        super(brain);
        this.bottom = bottom;
    }

    static Pit back(Brain brain) {
        return new Pit(brain, brain.pit());
    }

    /** Null when there is no solid ground next to it. */
    static Pit beside(Brain brain, BlockPos spawner) {
        // One that it dug before is still there. What is open it closes.
        BlockPos last = brain.pit();
        if (last != null && last.closerThan(spawner, 4) && !brain.isSkipped(last.asLong())) return new Pit(brain, last);
        Memory memory = brain.memory();
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos bottom = spawner.relative(side).below(2);
            if (brain.isSkipped(bottom.asLong())) continue;
            boolean solid = true;
            for (Direction around : Direction.Plane.HORIZONTAL) for (int up = 0; up <= 1; up++) solid &= !isOpen(memory, bottom.above(up).relative(around));
            // From below it may not have seen the top yet.
            BlockPos top = bottom.above(2);
            if (solid && !isOpen(memory, bottom.below()) && !Route.blocks(memory.kind(top.getX(), top.getY(), top.getZ()))) return new Pit(brain, bottom);
        }
        return null;
    }

    private static boolean isOpen(Memory memory, BlockPos pos) {
        byte kind = memory.kind(pos.getX(), pos.getY(), pos.getZ());
        return kind == Cells.OPEN || kind == Cells.DANGER || kind == Cells.WATER;
    }

    /** Whether it goes on with this, whatever comes close. Under way it is mostly inside the rock already. */
    boolean holds() {
        return inside || brain.bot.blockPosition().closerThan(bottom, 8);
    }

    @Override
    int limit() {
        return 24000;
    }

    @Override
    State tick() {
        boolean there = brain.bot.blockPosition().equals(bottom) && brain.bot.onGround();
        if (!in) {
            if (!there && !inside) return ticks() > GETTING_IN || brain.walker.go(new Goals.At(bottom), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            // It comes up from below, out of their sight, and closes the way behind it.
            inside = true;
            brain.walker.legs.stay(Vec3.atBottomCenterOf(bottom));
            BlockPos hole = hole();
            if (hole != null) return ticks() > GETTING_IN || brain.hands.place(hole, Hands::isSpare, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
            in = true;
            brain.pit(bottom);
            since = lastSeen = ticks();
            brain.note("  in its hole");
        }
        if (!brain.bot.blockPosition().closerThan(bottom, 1.5)) return State.DONE; // knocked out of it
        brain.walker.legs.stay(Vec3.atBottomCenterOf(bottom));

        if (brain.bot.getHealth() < HURT) closes = true;
        if (closes) return heal();
        BlockPos lid = bottom.above(2);
        if (isFull(lid)) {
            brain.hands.dig(lid, brain.memory());
            return State.BUSY;
        }

        LivingEntity target = null;
        Vec3 aim = null;
        double least = Double.MAX_VALUE;
        boolean seen = false;
        for (LivingEntity enemy : brain.bot.level().getEntitiesOfClass(LivingEntity.class, brain.bot.getBoundingBox().inflate(SEEN_FROM), e -> e instanceof Enemy && e.isAlive() && !Brain.isLeftAlone(e.getType()))) {
            Vec3 point = visiblePart(enemy);
            if (point == null) continue;
            seen = true;
            double distance = point.distanceTo(brain.bot.getEyePosition());
            if (distance < least) {
                least = distance;
                target = enemy;
                aim = point;
            }
        }
        if (seen) lastSeen = ticks();
        // The last blow waits until it is so close that the rod falls right to it. Going up for one is how it dies.
        double across = target == null ? 0 : target.position().subtract(brain.bot.position()).horizontalDistance();
        boolean last = target instanceof Blaze && target.getHealth() <= LAST_BLOW && across > CATCHES;
        if (target != null && least < REACH && !last) {
            brain.hands.select(Want::isWeapon);
            brain.hands.lookAt(aim, 1);
            brain.fighter.strike(target);
            if (!target.isAlive() && across > CATCHES) brain.strategy().fetch(target.blockPosition()); // it may have dropped a rod up there
            return State.BUSY;
        }
        if (target != null && brain.hands.block()) {
            brain.hands.lookAt(aim, 2);
            return State.BUSY;
        }
        var food = brain.bestFood();
        if (food != null && brain.bot.getFoodData().getFoodLevel() < (brain.bot.getHealth() < 18 ? 20 : 15)) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
            return State.BUSY;
        }
        if (ticks() - lastSeen > QUIET && brain.bot.getHealth() >= FIT && !brain.bot.isOnFire() && (brain.strategy().seesRod() || brain.strategy().hasToFetch())) return State.DONE;
        brain.hands.lookAt(brain.bot.getEyePosition().add(Vec3.directionFromRotation(-55, (ticks() - since) * 5)), 8);
        return ticks() - lastSeen > NOBODY ? State.DONE : State.BUSY;
    }

    /** With a block on top nothing gets at it, and it can eat and wait in peace. */
    private State heal() {
        BlockPos lid = bottom.above(2);
        if (!isFull(lid)) {
            if (brain.hands.place(lid, Hands::isSpare, brain.memory()) == Hands.Result.FAILED) closes = false;
            return State.BUSY;
        }
        lastSeen = ticks();
        var food = brain.bestFood();
        int full = brain.bot.getFoodData().getFoodLevel();
        if (food != null && full < 20) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
        }
        // Without food it does not get any better in here.
        if (brain.bot.getHealth() >= FIT || food == null && full < 18) closes = false;
        return State.BUSY;
    }

    private boolean isFull(BlockPos pos) {
        return !brain.bot.level().getBlockState(pos).getCollisionShape(brain.bot.level(), pos).isEmpty();
    }

    /** A side of it that is open, or null. */
    private BlockPos hole() {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            for (int up = 0; up <= 1; up++) {
                BlockPos pos = bottom.above(up).relative(side);
                if (!isFull(pos)) return pos;
            }
        }
        return null;
    }

    /** From down here often only the feet or one side of them can be seen. */
    private Vec3 visiblePart(LivingEntity enemy) {
        AABB box = enemy.getBoundingBox().deflate(0.08);
        List<Vec3> parts = new ArrayList<>();
        parts.add(box.getCenter());
        for (double y : new double[] {box.minY, box.maxY}) for (double x : new double[] {box.minX, box.maxX}) for (double z : new double[] {box.minZ, box.maxZ}) parts.add(new Vec3(x, y, z));
        Vec3 eye = brain.bot.getEyePosition(), best = null;
        for (Vec3 part : parts) {
            if (best != null && part.distanceTo(eye) >= best.distanceTo(eye)) continue;
            if (brain.bot.level().clip(new ClipContext(eye, part, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, brain.bot)).getType() == HitResult.Type.MISS) best = part;
        }
        return best;
    }

    @Override
    void failed() {
        brain.skip(bottom);
    }

    @Override
    public String toString() {
        return "hunt blazes from a hole";
    }
}
