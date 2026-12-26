package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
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
    private static final double REACH = Hands.HIT_REACH - 0.03;
    private static final int LINGER = 12;

    private final BlockPos spawner;
    /** To the right when looking in from the stairs, and away from the stairs. */
    private final Direction right, back;
    private final BlockPos stand;
    private static final int SAFE_TICKS = 110;
    private static final float FIT = 16;
    private final java.util.Set<java.util.UUID> known = new java.util.HashSet<>();
    private int alone, lastWave = -SAFE_TICKS;
    private boolean out, built;
    private final java.util.Set<BlockPos> hard = new java.util.HashSet<>();

    /** Null when this is not the usual platform, with walls on three sides and stairs on the fourth. */
    static Farm around(Brain brain, BlockPos spawner) {
        var level = brain.bot.level();
        if (!level.getBlockState(spawner).is(Blocks.SPAWNER)) return null;
        Direction front = null;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos wall = spawner.relative(side, 3);
            if (level.getBlockState(wall).is(Blocks.NETHER_BRICKS)) continue;
            if (front != null) return null;
            front = side;
        }
        return front == null ? null : new Farm(brain, spawner, front.getOpposite());
    }

    private Farm(Brain brain, BlockPos spawner, Direction back) {
        super(brain);
        this.spawner = spawner;
        this.back = back;
        right = back.getCounterClockWise();
        stand = at(-1, -1, 1);
    }

    private BlockPos at(int toTheRight, int up, int behind) {
        return spawner.relative(right, toTheRight).above(up).relative(back, behind);
    }

    /** What it puts down while it stands in the room: the way in, the roof over their side, and what is close to that. */
    private List<BlockPos> fromTheRoom() {
        List<BlockPos> all = new ArrayList<>();
        for (int side = -1; side <= 1; side++) for (int up = 0; up <= 1; up++) all.add(at(side, up, -3));
        for (int behind = 2; behind >= 0; behind--) for (int side = 2; side >= 1; side--) all.add(at(side, 2, behind));
        all.add(at(2, 1, -1));
        for (int behind = -2; behind < 0; behind++) for (int side = 1; side >= 0; side--) all.add(at(side, 1, behind));
        return all;
    }

    /** What it puts down from its hole: the low roof over its own side. */
    private List<BlockPos> fromTheHole() {
        List<BlockPos> all = new ArrayList<>();
        // The way to the rods, under the roof.
        all.add(at(1, -1, 1));
        all.add(at(0, -1, 1));
        for (int side = -2; side <= -1; side++) for (int behind : new int[] {-2, -1, 0, 2, 1}) all.add(at(side, 1, behind));
        all.add(at(0, 1, 0));
        all.add(at(0, 1, 2));
        all.add(at(0, 1, 1));
        return all;
    }

    private List<BlockPos> plan() {
        List<BlockPos> all = fromTheRoom();
        all.addAll(fromTheHole());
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
        built = fromTheRoom().stream().allMatch(pos -> isFull(pos) || hard.contains(pos));
        if (!built) return build();
        LivingEntity target = null;
        Vec3 spot = null;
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
            if (hard.contains(pos) || !level.getEntitiesOfClass(LivingEntity.class, new AABB(pos), LivingEntity::isAlive).isEmpty()) continue;
            if (!pos.closerToCenterThan(brain.bot.getEyePosition(), Hands.REACH + 0.5)) continue;
            return put(pos);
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

    private State build() {
        // From here it sees the insides of all of it.
        BlockPos middle = at(1, 0, 0);
        if (!brain.bot.blockPosition().equals(middle)) return brain.walker.go(new Goals.At(middle), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
        brain.walker.legs.stay(Vec3.atBottomCenterOf(middle));
        for (BlockPos pos : fromTheRoom()) {
            if (isFull(pos) || hard.contains(pos) || !brain.bot.level().getEntitiesOfClass(LivingEntity.class, new AABB(pos), LivingEntity::isAlive).isEmpty()) continue;
            return put(pos);
        }
        return State.BUSY;
    }

    private State put(BlockPos pos) {
        if (brain.hands.spareBlocks() == 0) return State.FAILED;
        if (brain.hands.place(pos, Hands::isSpare, brain.memory()) == Hands.Result.FAILED) {
            hard.add(pos);
            brain.note("  no way to put a block at " + pos.subtract(spawner).toShortString() + " from " + brain.bot.blockPosition().subtract(spawner).toShortString());
        }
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

    /** Down through the floor on their side, and along under it to its own. */
    private State goBack() {
        BlockPos entry = at(1, -1, 1), at = brain.bot.blockPosition();
        boolean below = brain.bot.getY() < stand.getY() + 0.5 && at.closerThan(entry, 3);
        if (!below) {
            boolean inRoom = chamber().inflate(0.3).contains(brain.bot.position());
            if (!inRoom) return brain.walker.go(new Goals.At(at(1, 0, 0)), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            if (isFull(entry)) return digFrom(at(1, 0, 0), entry);
            walk(Vec3.atBottomCenterOf(entry));
            return State.BUSY;
        }
        if (isFull(at(0, -1, 1))) return digFrom(entry, at(0, -1, 1));
        if (isFull(stand)) return digFrom(entry, stand);
        walk(Vec3.atBottomCenterOf(stand));
        return State.BUSY;
    }

    private State digFrom(BlockPos from, BlockPos pos) {
        Vec3 here = Vec3.atBottomCenterOf(from);
        if (here.subtract(brain.bot.position()).horizontalDistance() > 0.35) {
            walk(here);
            return State.BUSY;
        }
        brain.walker.legs.stay(brain.bot.position());
        return brain.hands.dig(pos, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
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
        AABB box = body.getBoundingBox().deflate(0.02);
        for (int x = 0; x <= 2; x++) for (int y = 0; y <= 6; y++) for (int z = 0; z <= 2; z++) {
            Vec3 part = new Vec3(box.minX + box.getXsize() * x / 2, box.minY + box.getYsize() * y / 6, box.minZ + box.getZsize() * z / 2);
            double distance = part.distanceTo(eye);
            if (distance > REACH || best != null && distance >= best.distanceTo(eye)) continue;
            if (brain.bot.level().clip(new ClipContext(eye, part, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, brain.bot)).getType() == HitResult.Type.MISS) best = part;
        }
        return best;
    }

    /** While it builds it still defends itself like anywhere else. */
    boolean holds() {
        return built && brain.bot.blockPosition().closerThan(stand, 5);
    }

    @Override
    public String toString() {
        return built ? "fight blazes in their cage" : "build a cage for blazes";
    }
}
