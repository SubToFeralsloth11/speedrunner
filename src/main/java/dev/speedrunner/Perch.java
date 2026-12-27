package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Hunts endermen from the top of four blocks. They are a bit less than three blocks tall and reach to the side but not up. From
 * three blocks they still got it when they jumped. From four it just reaches their heads. It is up there in two seconds, also when one is after it already.
 */
final class Perch extends Activity {
    static final int BLOCKS = 8, HEIGHT = 4;
    private static final int SEARCH = 16, MOST_TICKS = 24000, CLIMBING = 200, NOBODY = 1600, NONE_COMES = 2600, CALM = 700, GONE = 60, SHOT_LATELY = 60;
    private static final double SEEN_FROM = 56;
    private static final float HEALED = 17;

    private final BlockPos ground;
    private boolean up;
    private int since, lastSeen, lastClose, lastAngry = -CALM, step = Integer.MIN_VALUE;

    private Perch(Brain brain, BlockPos ground) {
        super(brain);
        this.ground = ground;
    }

    /** The best place close by, or null when they could get up to it everywhere. */
    static Perch near(Brain brain) {
        BlockPos feet = brain.bot.blockPosition(), best = null;
        double least = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.withinManhattan(feet, SEARCH, 4, SEARCH)) {
            double cost = pos.distManhattan(feet);
            if (cost >= least || brain.isSkipped(pos.asLong()) || !isGood(brain, pos)) continue;
            least = cost;
            best = pos.immutable();
        }
        return best == null ? null : new Perch(brain, best);
    }

    /** Right where it is, with one of them coming. Null when that is no good. */
    static Perch here(Brain brain) {
        BlockPos feet = brain.bot.blockPosition();
        return brain.bot.onGround() && isGood(brain, feet) ? new Perch(brain, feet) : null;
    }

    /** Flat, or lower around it: from one block up they reach it. And with room over its head. */
    private static boolean isGood(Brain brain, BlockPos pos) {
        Memory memory = brain.memory();
        if (memory.kind(pos.getX(), pos.getY() - 1, pos.getZ()) != Cells.SOLID || brain.bot.level().getBlockState(pos.below()).is(BlockTags.WART_BLOCKS)) return false;
        for (int y = 0; y <= HEIGHT + 2; y++) if (memory.kind(pos.getX(), pos.getY() + y, pos.getZ()) != Cells.OPEN) return false;
        int floor = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (dx == 0 && dz == 0) continue;
                // Something to stand on there, with room for one of them on it.
                for (int y = 0; y <= HEIGHT + 1; y++) {
                    byte kind = memory.kind(pos.getX() + dx, pos.getY() + y, pos.getZ() + dz);
                    if (kind == Cells.DANGER || kind == Cells.WATER || kind == Cells.SOLID && y <= HEIGHT) return false;
                }
                for (int y = -1; y >= -2; y--) {
                    byte kind = memory.kind(pos.getX() + dx, pos.getY() + y, pos.getZ() + dz);
                    if (kind == Cells.DANGER) return false;
                    if (kind == Cells.SOLID) {
                        floor++;
                        break;
                    }
                }
            }
        }
        // What they drop has to stay close, and they need a place to come to.
        return floor >= 18;
    }

    /** Whether it stays up there, whatever comes close. */
    boolean holds() {
        LivingEntity attacker = brain.bot.getLastHurtByMob();
        boolean shot = attacker != null && !(attacker instanceof EnderMan) && brain.bot.tickCount - brain.bot.getLastHurtByMobTimestamp() < SHOT_LATELY;
        return isOver() && !shot;
    }

    private boolean isOver() {
        // A path is a little lower than a whole block.
        BlockPos at = BlockPos.containing(brain.bot.position().add(0, 0.2, 0));
        return at.getX() == ground.getX() && at.getZ() == ground.getZ() && at.getY() >= ground.getY();
    }

    @Override
    int limit() {
        return MOST_TICKS;
    }

    @Override
    State tick() {
        if (up) return isOver() && brain.bot.getY() > ground.getY() + HEIGHT - 0.6 ? hunt() : State.DONE;
        if (ticks() > CLIMBING + 400) return State.FAILED;
        if (!isOver()) return brain.walker.go(new Goals.At(ground), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
        return climb();
    }

    private State climb() {
        brain.walker.legs.stay(Vec3.atBottomCenterOf(ground));
        // A fungus or a sprout that no block fits into.
        BlockPos feet = brain.bot.blockPosition();
        var plant = brain.bot.level().getBlockState(feet);
        if (brain.bot.onGround() && !plant.canBeReplaced() && !isFull(feet)) return brain.hands.dig(feet, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        if (brain.bot.onGround()) {
            if (brain.bot.blockPosition().getY() >= ground.getY() + HEIGHT) {
                up = true;
                since = lastSeen = lastClose = ticks();
                brain.note("  up on four blocks");
                return State.BUSY;
            }
            step = brain.bot.blockPosition().getY();
            brain.walker.legs.jump();
        }
        BlockPos pos = new BlockPos(ground.getX(), step, ground.getZ());
        if (step == Integer.MIN_VALUE || isFull(pos)) return State.BUSY;
        // It only fits once its feet are above it. Until then it is looking down at the place already.
        if (brain.bot.getY() >= step + 1) return brain.hands.place(pos, Hands::isSpare, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        brain.hands.select(Hands::isSpare);
        brain.hands.lookAt(Vec3.atBottomCenterOf(pos), 1);
        return State.BUSY;
    }

    private State hunt() {
        brain.walker.legs.stay(Vec3.atBottomCenterOf(ground));
        EnderMan close = null, next = null;
        Vec3 spot = null, eye = brain.bot.getEyePosition();
        for (EnderMan enderman : brain.bot.level().getEntitiesOfClass(EnderMan.class, brain.bot.getBoundingBox().inflate(4), EnderMan::isAlive)) {
            if (!brain.bot.hasLineOfSight(enderman)) continue;
            AABB box = enderman.getBoundingBox().deflate(0.05);
            Vec3 part = new Vec3(Math.clamp(eye.x, box.minX, box.maxX), Math.clamp(eye.y, box.minY, box.maxY), Math.clamp(eye.z, box.minZ, box.maxZ));
            if (part.distanceTo(eye) > Hands.HIT_REACH - 0.05 || close != null && enderman.getHealth() >= close.getHealth()) continue;
            close = enderman;
            spot = part;
        }
        boolean angry = false;
        for (Memory.Sighting sighting : brain.memory().creatures().values()) {
            if (sighting.type() != EntityTypes.ENDERMAN || !(brain.bot.level().getEntity(sighting.id()) instanceof EnderMan enderman) || !enderman.isAlive() || enderman.distanceTo(brain.bot) > SEEN_FROM) continue;
            if (!brain.bot.hasLineOfSight(enderman)) continue;
            if (enderman.isCreepy()) angry = true;
            else if (next == null || enderman.distanceTo(brain.bot) < next.distanceTo(brain.bot)) next = enderman;
        }
        if (close != null || next != null || angry) lastSeen = ticks();
        if (angry) lastAngry = ticks();
        if (close != null) {
            lastClose = ticks();
            brain.hands.select(Want::isWeapon);
            brain.hands.lookAt(spot, 2);
            brain.fighter.strike(close);
            return State.BUSY;
        }
        var food = brain.bestFood();
        boolean hurt = brain.bot.getHealth() < HEALED;
        if (food != null && brain.bot.getFoodData().getFoodLevel() < (hurt ? 20 : 15)) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
            return State.BUSY;
        }
        // What they dropped, once there is nobody around.
        if (ticks() - lastAngry > GONE && brain.strategy().seesPearl()) return State.DONE;
        if (next != null) brain.hands.lookAt(next.getEyePosition(), 0.2);
        else brain.hands.lookAt(eye.add(Vec3.directionFromRotation(4, (ticks() - since) * 4)), 8);
        // One that teleported away comes back as long as it is angry, and down there it would get at it.
        if (ticks() - lastAngry < CALM && ticks() - lastClose < NONE_COMES * 2 || ticks() - lastClose < NONE_COMES && ticks() - lastSeen < NOBODY) return State.BUSY;
        brain.huntElsewhere();
        return State.DONE;
    }

    private boolean isFull(BlockPos pos) {
        return !brain.bot.level().getBlockState(pos).getCollisionShape(brain.bot.level(), pos).isEmpty();
    }

    @Override
    void failed() {
        brain.skip(ground);
    }

    @Override
    public String toString() {
        return "hunt endermen from four blocks up";
    }
}
