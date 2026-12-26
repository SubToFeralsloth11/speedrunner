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
    private static final float FIT = 16, HURT = 9, SHUT = 12;
    private final java.util.Set<java.util.UUID> known = new java.util.HashSet<>();
    private int alone, lastWave = -SAFE_TICKS;
    private boolean there, out, built, shut;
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
        stand = at(-1, -1, -1);
    }

    private BlockPos at(int toTheRight, int up, int behind) {
        return spawner.relative(right, toTheRight).above(up).relative(back, behind);
    }

    /** What it puts down from its hole, first of all over its own head: the low roof over most of the room, and a sill at the stairs. */
    private List<BlockPos> cover() {
        List<BlockPos> all = new ArrayList<>();
        for (int[] at : new int[][] {{-2, 1, -1}, {-1, 1, -1}, {-2, -1, -1}, {-1, -1, -2}, {-1, -1, 0}, {1, 1, -2}, {0, 1, -2}, {-1, 1, -2}, {0, 1, -1}, {-2, 1, 0},
                {0, 1, 2}, {0, 1, 1}, {0, 1, 0}, {-1, 1, 0}, {-1, 1, 2}, {-1, 1, 1}, {-2, 1, 1}, {-2, 1, 2}, {1, 0, -3}, {0, 0, -3}, {-1, 0, -3}}) all.add(at(at[0], at[1], at[2]));
        return all;
    }

    /** The way to the rods, under the roof. It is open while it is out there. */
    private List<BlockPos> way() {
        return List.of(at(1, -1, -1), at(0, -1, -1));
    }

    /** The higher roof over their side. From its hole it does not see where that goes, so it steps out for it. */
    private List<BlockPos> roof() {
        List<BlockPos> all = new ArrayList<>();
        for (int[] at : new int[][] {{2, 2, 2}, {2, 2, 1}, {2, 2, 0}, {2, 2, -1}, {1, 2, 0}, {1, 2, -1}, {2, 1, 2}, {1, 1, 2}, {2, 1, 1}, {1, 1, 1}}) all.add(at(at[0], at[1], at[2]));
        return all;
    }

    private List<BlockPos> plan() {
        List<BlockPos> all = cover();
        all.addAll(way());
        all.addAll(roof());
        return all;
    }

    /** The first of these that is still missing and has room, or null. */
    private BlockPos next(List<BlockPos> blocks) {
        for (BlockPos pos : blocks) {
            if (!isFull(pos) && !hard.contains(pos) && brain.bot.level().getEntitiesOfClass(LivingEntity.class, new AABB(pos), LivingEntity::isAlive).isEmpty()) return pos;
        }
        return null;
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
        return new AABB(at(1, 0, -1)).minmax(new AABB(at(2, 1, 0)));
    }

    @Override
    int limit() {
        return 24000;
    }

    @Override
    State tick() {
        var level = brain.bot.level();
        List<Blaze> inside = level.getEntitiesOfClass(Blaze.class, chamber(), LivingEntity::isAlive);
        for (Blaze blaze : inside) if (known.add(blaze.getUUID())) lastWave = ticks();
        LivingEntity target = null;
        Vec3 spot = null;
        for (Blaze blaze : level.getEntitiesOfClass(Blaze.class, brain.bot.getBoundingBox().inflate(3), LivingEntity::isAlive)) {
            Vec3 part = visiblePart(blaze);
            // The one that is hurt most goes first.
            if (part == null || spot != null && blaze.getHealth() >= target.getHealth()) continue;
            spot = part;
            target = blaze;
        }
        BlockPos at = brain.bot.blockPosition();
        there = at.equals(stand) && isFull(stand.below());
        boolean below = there || at.equals(at(0, -1, -1)) || at.equals(at(1, -1, -1));
        if (!below) {
            out = false;
            return getIn();
        }
        alone = inside.isEmpty() ? alone + 1 : 0;
        boolean fit = brain.bot.getHealth() >= (out ? HURT : FIT);
        List<ItemEntity> rods = level.getEntitiesOfClass(ItemEntity.class, chamber().inflate(1.2), item -> Want.BLAZE_ROD.matches.test(item.getItem()));
        if (!there && spot != null && fit) {
            // Out there with one of them it is one against one, and that is over after three hits.
            brain.walker.legs.stay(brain.bot.position());
            return hit(target, spot);
        }
        BlockPos cover = there ? next(cover()) : null, roof = next(roof());
        // Right after a wave the next one takes at least ten seconds.
        if (!out) out = there && fit && cover == null && inside.isEmpty() && (roof != null || alone > LINGER && !rods.isEmpty() && ticks() - lastWave < SAFE_TICKS);
        if (out && fit && inside.isEmpty() && (roof != null || !rods.isEmpty())) return goOut(roof, rods);
        out = false;
        if (!there) {
            walk(Vec3.atBottomCenterOf(stand));
            return State.BUSY;
        }
        return watch(cover, target, spot);
    }

    /**
     * Two blocks over its head and four around it, and nothing gets at it any more. From in there it opens one side at a time to
     * put down the rest, and shuts it again to heal. A blaze that sees it takes three seconds before it shoots.
     */
    private State coverUp(BlockPos next, LivingEntity target, Vec3 spot) {
        for (BlockPos over : new BlockPos[] {at(-2, 1, -1), at(-1, 1, -1)}) if (!isFull(over) && !hard.contains(over)) return put(over);
        float health = brain.bot.getHealth();
        if (health < SHUT) shut = true;
        if (health >= FIT + 2 || brain.bestFood() == null && brain.bot.getFoodData().getFoodLevel() < 18) shut = false;
        BlockPos side = side(next);
        for (BlockPos pos : new BlockPos[] {at(0, 0, -1), at(-1, 0, 0), at(-1, 0, -2), at(-2, 0, -1)}) {
            if (isFull(pos) || !shut && pos.equals(side)) continue;
            LivingEntity body = brain.bot.level().getEntitiesOfClass(LivingEntity.class, new AABB(pos), other -> other != brain.bot && other.isAlive()).stream().findFirst().orElse(null);
            if (body != null) {
                Vec3 part = visiblePart(body);
                if (part != null) return hit(body, part);
                continue;
            }
            brain.hands.place(pos, Hands::isSpare, brain.memory());
            return State.BUSY;
        }
        if (shut) {
            hard.clear();
            eat();
            return State.BUSY;
        }
        if (isFull(side)) return brain.hands.dig(side, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        if (spot != null && brain.bot.getAttackStrengthScale(0.5f) > 0.92) return hit(target, spot);
        return put(next);
    }

    /** The side of its shelter through which it sees where this block goes. */
    private BlockPos side(BlockPos pos) {
        Vec3 off = Vec3.atLowerCornerOf(pos.subtract(spawner));
        double behind = off.dot(Vec3.atLowerCornerOf(back.getUnitVec3i())), aside = off.dot(Vec3.atLowerCornerOf(right.getUnitVec3i()));
        if (behind > -0.5) return aside < -1.5 && behind < 0.5 ? at(-2, 0, -1) : at(-1, 0, 0);
        if (aside > 0.5 || aside > -0.5) return at(0, 0, -1);
        return behind < -1.5 ? at(-1, 0, -2) : at(-2, 0, -1);
    }

    private boolean eat() {
        var food = brain.bestFood();
        if (food == null || brain.bot.getFoodData().getFoodLevel() >= 18 && (brain.bot.getHealth() >= FIT || brain.bot.getFoodData().getFoodLevel() >= 20)) return false;
        brain.hands.select(stack -> stack == food);
        brain.hands.holdUse();
        return true;
    }

    /** Deeper in the rock under its hole, with the floor of the room as its lid. */
    BlockPos below() {
        return stand.below(2);
    }

    boolean isInside() {
        BlockPos at = brain.bot.blockPosition();
        return at.equals(stand) || at.equals(stand.below()) || at.equals(stand.below(2));
    }

    /** From below it digs its way up into it. From the room it opens the floor and drops in. */
    private State getIn() {
        Vec3 off = brain.bot.position().subtract(Vec3.atBottomCenterOf(at(0, 0, 0)));
        boolean inRoom = Math.abs(off.x) < 2.5 && Math.abs(off.z) < 2.5 && off.y > -0.4 && off.y < 1.5;
        if (!inRoom) {
            BlockPos at = brain.bot.blockPosition();
            if (at.getX() == stand.getX() && at.getZ() == stand.getZ() && at.getY() >= stand.getY() - 2 && at.getY() <= stand.getY()) return rise();
            boolean lower = off.y < -1.5;
            return brain.walker.go(new Goals.At(lower ? stand : at(-1, 0, -2)), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
        }
        Vec3 hole = Vec3.atBottomCenterOf(stand), way = hole.subtract(brain.bot.position()).multiply(1, 0, 1);
        if (!isFull(stand)) {
            walk(hole);
            return State.BUSY;
        }
        if (way.length() > 1.6) {
            walk(hole);
            return State.BUSY;
        }
        // Not from on top of it: next to it, so that it sees where it goes.
        brain.walker.legs.stay(brain.bot.position());
        return brain.hands.dig(stand, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
    }

    /** Up from under the floor, with a block under its feet after each jump. */
    private State rise() {
        brain.walker.legs.stay(Vec3.atBottomCenterOf(stand));
        if (isFull(stand)) return brain.hands.dig(stand, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        for (BlockPos pos : new BlockPos[] {stand.below(2), stand.below()}) {
            if (isFull(pos)) continue;
            if (brain.bot.onGround()) brain.walker.legs.jump();
            // It only fits once its feet are above it. Until then it is looking down at the place already.
            if (brain.bot.getY() >= pos.getY() + 1) brain.hands.place(pos, Hands::isSpare, brain.memory());
            else brain.hands.lookAt(Vec3.atBottomCenterOf(pos), 1);
            return State.BUSY;
        }
        return State.BUSY;
    }

    /** In its hole. */
    private State watch(BlockPos cover, LivingEntity target, Vec3 spot) {
        Vec3 off = brain.bot.position().subtract(Vec3.atBottomCenterOf(stand)), aside = Vec3.atLowerCornerOf(right.getUnitVec3i());
        BlockPos way = next(way());
        // With the way out still open it stands clear of it, so that the block fits.
        if (!isFull(at(0, -1, -1)) && off.dot(aside) > 0.12) {
            walk(Vec3.atBottomCenterOf(stand));
            return State.BUSY;
        }
        double sideways = off.dot(Vec3.atLowerCornerOf(back.getUnitVec3i()));
        // As close to the gap as it gets, to reach all of the room.
        Vec3 press = (isFull(at(0, -1, -1)) && isFull(at(-1, 1, -1)) && off.dot(aside) < 0.18 ? aside : Vec3.ZERO).add(Vec3.atLowerCornerOf(back.getUnitVec3i()).scale(Math.abs(sideways) > 0.08 ? -Math.signum(sideways) * 0.6 : 0));
        brain.walker.legs.slide(press.lengthSqr() > 0 ? press.normalize() : Vec3.ZERO);
        if (way != null) return put(way);
        if (cover != null) return coverUp(cover, target, spot);
        built = true;
        if (isFull(at(0, 0, -1))) return brain.hands.dig(at(0, 0, -1), brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        if (spot != null) return hit(target, spot);
        if (eat()) return State.BUSY;
        brain.hands.select(Want::isWeapon);
        brain.hands.lookAt(Vec3.atCenterOf(at(1, 0, -1)), 3);
        return State.BUSY;
    }

    /** Digs along under the low roof, which stays shut, and finishes the high one or picks up the rods. */
    private State goOut(BlockPos roof, List<ItemEntity> rods) {
        for (BlockPos pos : new BlockPos[] {at(0, -1, -1), at(1, -1, -1)}) {
            if (!isFull(pos)) continue;
            brain.walker.legs.stay(brain.bot.position());
            return brain.hands.dig(pos, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        }
        Vec3 end = Vec3.atBottomCenterOf(at(1, -1, -1));
        boolean arrived = brain.bot.position().distanceTo(end) < 0.45;
        if (roof != null && arrived) {
            Vec3 closer = end.add(Vec3.atLowerCornerOf(back.getUnitVec3i()).scale(0.19)), left = closer.subtract(brain.bot.position()).multiply(1, 0, 1);
            brain.walker.legs.slide(left.length() > 0.08 ? left.normalize() : Vec3.ZERO);
            return put(roof);
        }
        brain.hands.select(Want::isWeapon);
        walk(arrived ? rods.getFirst().position() : end);
        return State.BUSY;
    }

    private State put(BlockPos pos) {
        if (brain.hands.spareBlocks() == 0) return State.FAILED;
        Hands.Result result = brain.hands.place(pos, Hands::isSpare, brain.memory());
        if (result == Hands.Result.DONE) hard.clear(); // there is something new to put them against
        if (result == Hands.Result.FAILED) {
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

    /** There is floor everywhere in here, so it does not have to feel its way. */
    private void walk(Vec3 to) {
        Vec3 way = to.subtract(brain.bot.position()).multiply(1, 0, 1);
        brain.walker.legs.slide(way.length() < 0.08 ? Vec3.ZERO : way.normalize());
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

    /** Nearly there it does not stop to fight any more: in the hole it is safe much sooner. */
    boolean holds() {
        return there || out || brain.bot.blockPosition().closerThan(stand, 3.5);
    }

    @Override
    public String toString() {
        return built ? "fight blazes in their cage" : "build a cage for blazes";
    }
}
