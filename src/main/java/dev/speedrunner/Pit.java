package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** A hole two deep right next to a spawner of blazes, with a lid. It heals in there, and comes out again to fight. */
final class Pit extends Activity {
    private static final int GETTING_IN = 900;
    private static final float HEALED = 19, CLOSE = 2.5f;

    private final BlockPos bottom;
    private boolean in, inside;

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
            // One that is right there knocks it away from the hole again and again, so that one comes first.
            LivingEntity close = closeBlaze();
            if (close != null && !inside && brain.fighter.fight(close)) return State.BUSY;
            if (close != null && inside) return hit(close);
            if (!there && !inside) return ticks() > GETTING_IN || brain.walker.go(new Goals.At(bottom), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            // It comes up from below, out of their sight, and closes the way behind it.
            inside = true;
            brain.walker.legs.stay(Vec3.atBottomCenterOf(bottom));
            BlockPos hole = hole();
            if (hole != null) return ticks() > GETTING_IN ? State.FAILED : close(hole);
            in = true;
            brain.pit(bottom);
            brain.note("  in its hole");
        }
        if (!brain.bot.blockPosition().closerThan(bottom, 1.5)) return State.DONE; // knocked out of it
        brain.walker.legs.stay(Vec3.atBottomCenterOf(bottom));
        // With a block on top nothing gets at it, and it can eat and wait in peace.
        BlockPos lid = bottom.above(2);
        if (!isFull(lid)) {
            return close(lid);
        }
        var food = brain.bestFood();
        int full = brain.bot.getFoodData().getFoodLevel();
        if (food != null && full < 20) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
            return State.BUSY;
        }
        // Without food it does not get any better in here.
        return brain.bot.getHealth() >= HEALED || full < 18 ? State.DONE : State.BUSY;
    }

    private State hit(LivingEntity body) {
        brain.hands.select(Want::isWeapon);
        brain.hands.lookAt(body.getBoundingBox().getCenter(), 1.5);
        brain.fighter.strike(body);
        return State.BUSY;
    }

    /** The nearest blaze that is close enough to beat it and that it can see, or null. */
    private LivingEntity closeBlaze() {
        LivingEntity nearest = null;
        for (Blaze blaze : brain.bot.level().getEntitiesOfClass(Blaze.class, brain.bot.getBoundingBox().inflate(CLOSE))) {
            if (!blaze.isAlive() || blaze.distanceTo(brain.bot) > CLOSE || !brain.bot.hasLineOfSight(blaze)) continue;
            if (nearest == null || blaze.distanceTo(brain.bot) < nearest.distanceTo(brain.bot)) nearest = blaze;
        }
        return nearest;
    }

    /** No block goes where a blaze is, so that has to be hit out of the way first. */
    private State close(BlockPos pos) {
        for (LivingEntity body : brain.bot.level().getEntitiesOfClass(LivingEntity.class, new AABB(pos), body -> body != brain.bot && body.isAlive())) {
            return hit(body);
        }
        return brain.hands.place(pos, Hands::isSpare, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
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

    @Override
    void failed() {
        brain.skip(bottom);
    }

    @Override
    public String toString() {
        return "heal in its hole";
    }
}
