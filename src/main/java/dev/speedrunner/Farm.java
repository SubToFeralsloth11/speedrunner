package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * A room around a spawner of blazes in which they only have space on one side. It stands in the floor on the other side and looks
 * in through a gap one block high: from there it reaches their legs, and they never see its eyes, so they do not shoot.
 */
final class Farm extends Activity {
    private static final double REACH = Hands.HIT_REACH - 0.1;
    private static final int LINGER = 12;

    private final BlockPos spawner;
    /** To the right when looking in from the stairs, and away from the stairs. */
    private final Direction right, back;
    private final BlockPos stand;
    private static final int SAFE_TICKS = 110;
    private static final float FIT = 16;
    private final java.util.Set<java.util.UUID> known = new java.util.HashSet<>();
    private int alone, lastWave = -SAFE_TICKS;
    private boolean out;

    Farm(Brain brain, BlockPos spawner, Direction back) {
        super(brain);
        this.spawner = spawner;
        this.back = back;
        right = back.getCounterClockWise();
        stand = at(-1, -1, 1);
    }

    private BlockPos at(int toTheRight, int up, int behind) {
        return spawner.relative(right, toTheRight).above(up).relative(back, behind);
    }

    /** All the blocks that have to be there. */
    List<BlockPos> plan() {
        List<BlockPos> all = new ArrayList<>();
        // The way to the rods, under the roof.
        all.add(at(1, -1, 1));
        all.add(at(0, -1, 1));
        for (int behind = 2; behind >= 0; behind--) for (int side = 1; side <= 2; side++) all.add(at(side, 2, behind));
        for (int side = 1; side >= -1; side--) for (int up = 0; up <= 1; up++) all.add(at(side, up, -3));
        for (int behind = -2; behind < 0; behind++) for (int side = 2; side >= 1; side--) all.add(at(side, 1, behind));
        for (int behind = -2; behind <= 2; behind++) for (int side = -2; side <= 0; side++) all.add(at(side, 1, behind));
        return all;
    }

    int missing() {
        int missing = 0;
        for (BlockPos pos : plan()) if (!isFull(pos)) missing++;
        return missing;
    }

    private boolean isFull(BlockPos pos) {
        return !brain.bot.level().getBlockState(pos).getCollisionShape(brain.bot.level(), pos).isEmpty();
    }

    private AABB chamber() {
        return new AABB(at(1, 0, 0)).minmax(new AABB(at(2, 1, 2)));
    }

    @Override
    int limit() {
        return 24000;
    }

    @Override
    State tick() {
        var level = brain.bot.level();
        List<Blaze> inside = level.getEntitiesOfClass(Blaze.class, chamber(), LivingEntity::isAlive);
        LivingEntity target = null;
        Vec3 spot = null;
        if (ticks() % 100 == 0) { StringBuilder t = new StringBuilder("DEBUG in:");
            for (Blaze b : level.getEntitiesOfClass(Blaze.class, new AABB(spawner).inflate(20))) t.append(String.format(" %.1f,%.1f,%.1f h%.0f%s%s", b.getX() - spawner.getX() - 0.5, b.getY() - spawner.getY(), b.getZ() - spawner.getZ() - 0.5, b.getHealth(), inside.contains(b) ? "" : " OUT", b.hasLineOfSight(brain.bot) ? " SEES" : ""));
            for (ItemEntity b : level.getEntitiesOfClass(ItemEntity.class, new AABB(spawner).inflate(12))) t.append(String.format(" | %s %.1f,%.1f,%.1f", b.getItem(), b.getX() - spawner.getX() - 0.5, b.getY() - spawner.getY(), b.getZ() - spawner.getZ() - 0.5));
            t.append(" bot " + brain.bot.position()+" missing "+missing()); brain.note(t.toString()); }
        for (Blaze blaze : inside) {
            Vec3 part = visiblePart(blaze);
            // The one that is hurt most goes first.
            if (part == null || spot != null && blaze.getHealth() >= target.getHealth()) continue;
            spot = part;
            target = blaze;
        }
        for (Blaze blaze : inside) if (known.add(blaze.getUUID())) lastWave = ticks();
        boolean there = brain.bot.blockPosition().equals(stand);
        alone = inside.isEmpty() ? alone + 1 : 0;
        List<ItemEntity> rods = level.getEntitiesOfClass(ItemEntity.class, chamber().inflate(1.2), item -> Want.BLAZE_ROD.matches.test(item.getItem()));
        if (brain.bot.blockPosition().equals(at(1, -1, 1)) && spot != null) {
            // Out there with one of them it is one against one, and that is over after three hits.
            brain.walker.legs.stay(brain.bot.position());
            return hit(target, spot);
        }
        // Right after a wave the next one takes at least ten seconds.
        if (there) out = alone > LINGER && !rods.isEmpty() && ticks() - lastWave < SAFE_TICKS && brain.bot.getHealth() >= FIT;
        if (out && !rods.isEmpty() && inside.isEmpty() && brain.bot.blockPosition().closerThan(stand, 3)) return fetch(rods.getFirst().position());
        out = false;
        if (!there) return goBack();
        // As close to the gap as it gets, to reach all of the room.
        Vec3 off = brain.bot.position().subtract(Vec3.atBottomCenterOf(stand)), aside = Vec3.atLowerCornerOf(right.getUnitVec3i());
        boolean shut = isFull(at(0, -1, 1));
        // With the way out still open it stands clear of it, so that the block fits.
        if (!shut && off.dot(aside) > 0.12) {
            walk(Vec3.atBottomCenterOf(stand));
            return State.BUSY;
        }
        double sideways = off.dot(Vec3.atLowerCornerOf(back.getUnitVec3i()));
        Vec3 press = (shut && off.dot(aside) < 0.18 ? aside : Vec3.ZERO).add(Vec3.atLowerCornerOf(back.getUnitVec3i()).scale(Math.abs(sideways) > 0.08 ? -Math.signum(sideways) * 0.6 : 0));
        brain.walker.legs.stepOff(press.lengthSqr() > 0 ? press.normalize() : Vec3.ZERO);
        for (BlockPos pos : plan()) {
            if (isFull(pos)) continue;
            if (level.getEntitiesOfClass(LivingEntity.class, new AABB(pos), body -> body != brain.bot && body.isAlive()).isEmpty()) return brain.hands.place(pos, Hands::isSpare, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        }
        if (spot != null) return hit(target, spot);
        var food = brain.bestFood();
        if (food != null && (brain.bot.getFoodData().getFoodLevel() < 18 || brain.bot.getHealth() < FIT && brain.bot.getFoodData().getFoodLevel() < 20)) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
            return State.BUSY;
        }
        brain.hands.select(Want::isWeapon);
        brain.hands.lookAt(Vec3.atCenterOf(at(1, 0, 1)), 3);
        return State.BUSY;
    }

    private State hit(LivingEntity target, Vec3 spot) {
        brain.hands.select(Want::isWeapon);
        brain.hands.lookAt(spot, 1);
        brain.fighter.strike(target);
        return State.BUSY;
    }

    /** Digs along under the roof, which stays shut: there may be blazes on top of it. */
    private State fetch(Vec3 rod) {
        for (BlockPos pos : new BlockPos[] {at(0, -1, 1), at(1, -1, 1)}) {
            if (!isFull(pos)) continue;
            brain.walker.legs.stay(brain.bot.position());
            return brain.hands.dig(pos, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        }
        brain.hands.select(Want::isWeapon);
        Vec3 end = Vec3.atBottomCenterOf(at(1, -1, 1));
        walk(brain.bot.position().distanceTo(end) < 0.4 ? rod : end);
        return State.BUSY;
    }

    private State goBack() {
        boolean below = brain.bot.getY() < stand.getY() + 0.5 && brain.bot.blockPosition().closerThan(stand, 3);
        if (!below) return brain.walker.go(new Goals.At(stand), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
        walk(Vec3.atBottomCenterOf(stand));
        return State.BUSY;
    }

    /** There is floor everywhere in here, so it does not have to feel its way. */
    private void walk(Vec3 to) {
        Vec3 way = to.subtract(brain.bot.position()).multiply(1, 0, 1);
        brain.walker.legs.stepOff(way.length() < 0.08 ? Vec3.ZERO : way.normalize());
        brain.hands.lookAt(to.add(0, 0.3, 0), 4);
    }

    /** The closest part of it within reach that is not behind a block. */
    private Vec3 visiblePart(LivingEntity body) {
        Vec3 eye = brain.bot.getEyePosition(), best = null;
        AABB box = body.getBoundingBox().deflate(0.06);
        for (int x = 0; x <= 2; x++) for (int y = 0; y <= 6; y++) for (int z = 0; z <= 2; z++) {
            Vec3 part = new Vec3(box.minX + box.getXsize() * x / 2, box.minY + box.getYsize() * y / 6, box.minZ + box.getZsize() * z / 2);
            double distance = part.distanceTo(eye);
            if (distance > REACH || best != null && distance >= best.distanceTo(eye)) continue;
            if (brain.bot.level().clip(new ClipContext(eye, part, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, brain.bot)).getType() == HitResult.Type.MISS) best = part;
        }
        return best;
    }

    boolean holds() {
        return brain.bot.blockPosition().closerThan(stand, 5);
    }

    @Override
    public String toString() {
        return "fight blazes in their cage";
    }
}
