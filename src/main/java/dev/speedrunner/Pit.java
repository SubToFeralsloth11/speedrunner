package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** A hole two deep right next to a spawner of blazes, with a lid. It heals in there, and comes out again to fight. */
final class Pit extends Activity {
    private static final int GETTING_IN = 900;
    private static final float HEALED = 19;

    private final BlockPos bottom;
    private boolean in, inside;

    /** Fighting through a window: how far it may have to dig to the open, how long it waits for one to come, and when it closes it again. */
    private static final int WINDOW_DEPTH = 3, NOBODY_CAME = 700, ROD_RANGE = 5;
    private static final float CLOSE_BELOW = 11;
    private final boolean fights;
    private Direction window;
    private int openSince;
    /** A blaze only comes closer right after it lost sight of its target: so it shuts the window for this long when none is in reach. */
    private static final int SHUT_TICKS = 9, LOOK_TICKS = 8;
    private boolean peek;
    private int shutAt, lookedSince;
    private static final int CALM_TICKS = 30, RODS = 6, RODS_LAST = 4000;
    private static final double CALM = 9;
    private static final float FIT = 17;
    private int rodsSince, calmTicks, closingSince, underFireTicks;
    /** A blaze glows for this long before its first shot. */
    private static final int GLOWS_BEFORE = 48, MOST_WAITING = 90;
    private final java.util.Map<java.util.UUID, Integer> glowing = new java.util.HashMap<>();

    private Pit(Brain brain, BlockPos bottom) {
        this(brain, bottom, false);
    }

    private Pit(Brain brain, BlockPos bottom, boolean fights) {
        super(brain);
        this.bottom = bottom;
        this.fights = fights;
    }

    /** To fight from in there. */
    static Pit fightFrom(Brain brain) {
        return new Pit(brain, brain.pit(), true);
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
            LivingEntity close = brain.closeBlaze();
            if (close != null && !inside && brain.fighter.fight(close)) return State.BUSY;
            if (close != null && inside) return hit(close);
            if (!there && !inside) return ticks() > GETTING_IN || brain.walker.go(new Goals.At(bottom), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            // It comes up from below, out of their sight, and closes the way behind it.
            inside = true;
            brain.walker.legs.stay(Vec3.atBottomCenterOf(bottom));
            BlockPos hole = hole();
            if (hole != null) return ticks() - closingSince > GETTING_IN ? State.FAILED : closingSince > 0 && underFire() ? shield() : close(hole);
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
        if (openSince > 0) return peek ? closeForAMoment() : watchWindow();
        var food = brain.bestFood();
        int full = brain.bot.getFoodData().getFoodLevel();
        if (food != null && full < 20) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
            return State.BUSY;
        }
        // Without food it does not get any better in here.
        if (brain.bot.getHealth() < HEALED && full >= 18) return State.BUSY;
        return fights && brain.bot.getHealth() > CLOSE_BELOW ? openWindow() : State.DONE;
    }

    /** At the height of its head, towards the side where the open is closest. */
    private State openWindow() {
        if (window == null) {
            int closest = WINDOW_DEPTH + 1;
            for (Direction side : Direction.Plane.HORIZONTAL) {
                for (int away = 1; away < closest; away++) {
                    BlockPos pos = bottom.above().relative(side, away);
                    if (brain.bot.level().getBlockState(pos).is(net.minecraft.world.level.block.Blocks.SPAWNER)) break;
                    if (brain.memory().kind(pos.getX(), pos.getY(), pos.getZ()) != Cells.OPEN) continue;
                    closest = away;
                    window = side;
                }
            }
            if (window == null) {
                brain.note("  no side for a window");
                brain.noWindow();
                return State.DONE;
            }
        }
        for (int away = 1; away <= WINDOW_DEPTH; away++) {
            BlockPos pos = bottom.above().relative(window, away);
            if (!isFull(pos)) continue;
            if (away > 1 && brain.memory().kind(pos.relative(window.getOpposite()).getX(), pos.getY(), pos.relative(window.getOpposite()).getZ()) == Cells.OPEN && opened(away)) break;
            return brain.hands.dig(pos, brain.memory()) == Hands.Result.FAILED ? noUse() : State.BUSY;
        }
        // The lower half as well: then they come right up to it, and the rods land in front of its feet.
        for (int away = 1; away < WINDOW_DEPTH; away++) {
            BlockPos low = bottom.relative(window, away);
            if (isFull(bottom.above().relative(window, away)) || !isFull(low.below())) break;
            if (isFull(low)) return brain.hands.dig(low, brain.memory()) == Hands.Result.FAILED ? noUse() : State.BUSY;
        }
        brain.note("  opens a window " + window);
        openSince = brain.bot.tickCount;
        return State.BUSY;
    }

    /** Whether the open begins before this block already. */
    private boolean opened(int away) {
        BlockPos before = bottom.above().relative(window, away - 1);
        for (Direction side : Direction.values()) if (side.getAxis() != window.getAxis() && !isFull(before.relative(side))) return true;
        return false;
    }

    private State noUse() {
        brain.noWindow();
        return State.DONE;
    }

    /** Behind its shield, which covers all of the window, it waits for them to come close enough. */
    private State watchWindow() {
        if (brain.bot.getHealth() < CLOSE_BELOW) {
            openSince = 0;
            in = false; // closes it, eats and heals
            closingSince = ticks();
            brain.note("  closes the window, health " + Math.round(brain.bot.getHealth()));
            return State.BUSY;
        }
        Vec3 eye = brain.bot.getEyePosition(), out = eye.add(Vec3.atLowerCornerOf(window.getUnitVec3i()).scale(4));
        LivingEntity target = null;
        for (LivingEntity body : brain.bot.level().getEntitiesOfClass(net.minecraft.world.entity.monster.Blaze.class, brain.bot.getBoundingBox().inflate(12), LivingEntity::isAlive)) {
            if (brain.bot.hasLineOfSight(body) && (target == null || body.distanceTo(brain.bot) < target.distanceTo(brain.bot))) target = body;
        }
        int rods = 0;
        for (var item : brain.bot.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, brain.bot.getBoundingBox().inflate(ROD_RANGE), item -> Want.BLAZE_ROD.matches.test(item.getItem()) && brain.bot.hasLineOfSight(item))) rods += item.getItem().getCount();
        if (rods > 0 && rodsSince == 0) rodsSince = brain.bot.tickCount;
        // It goes out for them when nothing is left that shoots at it, when that is all it needs, or before they are gone.
        boolean calm = target == null || target.distanceTo(brain.bot) > CALM;
        calmTicks = calm ? calmTicks + 1 : 0;
        if (rods > 0 && (calmTicks > CALM_TICKS || brain.count(Want.BLAZE_ROD) + rods >= RODS || rodsSince > 0 && brain.bot.tickCount - rodsSince > RODS_LAST) && brain.bot.getHealth() >= FIT) {
            brain.note("  goes out for " + rods + " rods");
            return State.DONE;
        }
        if (brain.bot.tickCount - openSince > NOBODY_CAME) {
            brain.note("  nobody comes to the window");
            return rods > 0 ? State.DONE : noUse();
        }
        Vec3 spot = null;
        for (LivingEntity body : brain.bot.level().getEntitiesOfClass(net.minecraft.world.entity.monster.Blaze.class, brain.bot.getBoundingBox().inflate(4), LivingEntity::isAlive)) {
            Vec3 part = visiblePart(body);
            // The one that is hurt most goes first.
            if (part == null || spot != null && body.getHealth() >= target.getHealth()) continue;
            spot = part;
            target = body;
        }
        boolean near = spot != null;
        if (near || target == null) lookedSince = brain.bot.tickCount;
        // From farther away, in between their shots.
        if (target != null && !near && !underFire() && brain.throwSnowball()) {
            openSince = lookedSince = brain.bot.tickCount;
            return State.BUSY;
        }
        if (brain.bot.tickCount - lookedSince > LOOK_TICKS && !underFire() && brain.hands.spareBlocks() > 0) {
            peek = true;
            shutAt = 0;
            return State.BUSY;
        }
        if (target != null) {
            brain.hands.select(Want::isWeapon);
            brain.hands.lookAt(spot != null ? spot : target.getBoundingBox().getCenter(), 1);
            if (brain.fighter.strike(target)) {
                openSince = brain.bot.tickCount;
                return State.BUSY;
            }
        } else {
            brain.hands.lookAt(out, 3);
        }
        brain.hands.block();
        return State.BUSY;
    }

    /** The closest part of it that is within reach and not behind the edge of the window. */
    private Vec3 visiblePart(LivingEntity body) {
        Vec3 eye = brain.bot.getEyePosition(), best = null;
        AABB box = body.getBoundingBox().deflate(0.08);
        for (int x = 0; x <= 2; x++) for (int y = 0; y <= 4; y++) for (int z = 0; z <= 2; z++) {
            Vec3 part = new Vec3(box.minX + box.getXsize() * x / 2, box.minY + box.getYsize() * y / 4, box.minZ + box.getZsize() * z / 2);
            double distance = part.distanceTo(eye);
            if (distance > Hands.HIT_REACH - 0.1 || best != null && distance >= best.distanceTo(eye)) continue;
            if (brain.bot.level().clip(new net.minecraft.world.level.ClipContext(eye, part, net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, brain.bot)).getType() == net.minecraft.world.phys.HitResult.Type.MISS) best = part;
        }
        return best;
    }

    /** They cannot see it now, and come. */
    private State closeForAMoment() {
        BlockPos pos = bottom.above().relative(window);
        if (shutAt == 0) {
            if (isFull(pos)) shutAt = brain.bot.tickCount;
            else return close(pos);
        }
        if (brain.bot.tickCount - shutAt < SHUT_TICKS) return State.BUSY;
        if (isFull(pos)) return brain.hands.dig(pos, brain.memory()) == Hands.Result.FAILED ? noUse() : State.BUSY;
        peek = false;
        lookedSince = brain.bot.tickCount;
        return State.BUSY;
    }

    /** Shots are coming or about to: no time to put the shield down. After a while it has to risk it. */
    private boolean underFire() {
        boolean fire = false;
        for (var blaze : brain.bot.level().getEntitiesOfClass(net.minecraft.world.entity.monster.Blaze.class, brain.bot.getBoundingBox().inflate(16), LivingEntity::isAlive)) {
            if (!blaze.isOnFire() || !brain.bot.hasLineOfSight(blaze)) glowing.remove(blaze.getUUID());
            else fire |= brain.bot.tickCount - glowing.computeIfAbsent(blaze.getUUID(), id -> brain.bot.tickCount) > GLOWS_BEFORE;
        }
        fire |= !brain.bot.level().getEntitiesOfClass(net.minecraft.world.entity.projectile.hurtingprojectile.SmallFireball.class, brain.bot.getBoundingBox().inflate(6)).isEmpty();
        underFireTicks = fire ? underFireTicks + 1 : 0;
        return fire && underFireTicks < MOST_WAITING;
    }

    private State shield() {
        Vec3 eye = brain.bot.getEyePosition();
        brain.hands.lookAt(eye.add(Vec3.atLowerCornerOf(window.getUnitVec3i()).scale(4)), 3);
        brain.hands.block();
        return State.BUSY;
    }

    private State hit(LivingEntity body) {
        brain.hands.select(Want::isWeapon);
        brain.hands.lookAt(body.getBoundingBox().getCenter(), 1.5);
        brain.fighter.strike(body);
        return State.BUSY;
    }

    /** No block goes where a blaze is, so that has to be hit out of the way first. */
    private State close(BlockPos pos) {
        for (LivingEntity body : brain.bot.level().getEntitiesOfClass(LivingEntity.class, new AABB(pos), body -> body != brain.bot && body.isAlive())) {
            return hit(body);
        }
        // Netherrack is gone again in no time.
        boolean soft = peek && brain.hands.count(stack -> stack.is(net.minecraft.world.item.Items.NETHERRACK)) > 0;
        return brain.hands.place(pos, stack -> soft ? stack.is(net.minecraft.world.item.Items.NETHERRACK) : Hands.isSpare(stack), brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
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
