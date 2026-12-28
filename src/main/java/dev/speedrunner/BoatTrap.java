package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Catches an enderman that is after it in a boat. In there it cannot walk or teleport, and from a few steps away the axe reaches
 * it while it does not reach the bot. Afterwards the boat comes along again.
 */
final class BoatTrap extends Activity {
    /** From the middle of the boat: it reaches 1.8 blocks to every side, so more than that at an angle, and the axe a little more than 3. */
    private static final double SAFE = 2.75, SLACK = 0.12, BEHIND = 1.5, NEXT_TO_IT = 1.9, AFTER_IT = 48, CLOSE = 7;
    private static final int LOST = 100, STARING = 160, PLACING = 100, SEARCH = 9;

    private final EnderMan enderman;
    private AbstractBoat boat;
    private boolean caught;
    private final BlockPos spot;
    private boolean near;
    private int lastSeen, stared, placing;

    private BoatTrap(Brain brain, EnderMan enderman, BlockPos spot) {
        super(brain);
        this.enderman = enderman;
        this.spot = spot;
    }

    /** With one after it already. Null when the ground right here is not flat enough. */
    static BoatTrap here(Brain brain, EnderMan enderman) {
        return canUse(brain) && isFlat(brain, brain.bot.blockPosition()) ? new BoatTrap(brain, enderman, brain.bot.blockPosition()) : null;
    }

    /** Level ground two blocks around it, and nothing in the way on it. */
    private static boolean isFlat(Brain brain, BlockPos pos) {
        Memory memory = brain.memory();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (Math.abs(dx) + Math.abs(dz) == 4) continue;
                if (memory.kind(pos.getX() + dx, pos.getY() - 1, pos.getZ() + dz) != Cells.SOLID) return false;
                for (int y = 0; y <= 2; y++) if (memory.kind(pos.getX() + dx, pos.getY() + y, pos.getZ() + dz) != Cells.OPEN) return false;
            }
        }
        return true;
    }

    /** Below this it goes back under its roof instead. */
    private static final float GIVE_UP = 12;
    private static final double OTHERS = 16, REACHED = 3.5;
    private static final int DUEL_FOR = 20;
    private int reached = -1;

    private static BlockPos flatSpot(Brain brain) {
        for (BlockPos pos : BlockPos.withinManhattan(brain.bot.blockPosition(), SEARCH, 3, SEARCH)) {
            if (!brain.isSkipped(pos.asLong()) && isFlat(brain, pos)) return pos.immutable();
        }
        return null;
    }

    static boolean canUse(Brain brain) {
        // It only holds one of them.
        if (brain.bot.level().getEntitiesOfClass(EnderMan.class, brain.bot.getBoundingBox().inflate(OTHERS), e -> e.isAlive() && e.isCreepy() && brain.bot.hasLineOfSight(e)).size() > 1) return false;
        return brain.count(Want.BOAT) > 0 && brain.count(Want::isWeapon) > 0 && brain.bot.onGround() && !brain.bot.isInWater();
    }

    /** The closest one it sees that it could catch, or null. */
    static BoatTrap next(Brain brain, double range) {
        if (!canUse(brain)) return null;
        EnderMan best = null;
        for (Memory.Sighting sighting : brain.memory().creatures().values()) {
            if (!(brain.visible(sighting) instanceof EnderMan enderman) || !enderman.isAlive() || enderman.distanceTo(brain.bot) > range || brain.isIgnored(sighting.id())) continue;
            if (best == null || enderman.distanceTo(brain.bot) < best.distanceTo(brain.bot)) best = enderman;
        }
        BlockPos spot = best == null ? null : flatSpot(brain);
        return spot == null ? null : new BoatTrap(brain, best, spot);
    }

    @Override
    void failed() {
        brain.ignore(enderman.getUUID());
        brain.skip(spot);
    }

    boolean holds() {
        return true;
    }

    @Override
    int limit() {
        return 700;
    }

    @Override
    State tick() {
        if (boat != null && !boat.isAlive()) {
            boat = null;
            if (!enderman.isAlive()) return State.DONE;
        }
        if (!enderman.isAlive()) return boat == null ? State.DONE : takeBack();
        if (enderman.getVehicle() instanceof AbstractBoat in) {
            if (!caught) brain.note("  an enderman is in the boat");
            caught = true;
            boat = in;
            lastSeen = ticks();
            return fight();
        }
        Shelter shelter = brain.shelter();
        if (brain.bot.getHealth() < GIVE_UP && enderman.isCreepy() && shelter != null && shelter.isClose()) return State.FAILED;
        if (enderman.distanceTo(brain.bot) < AFTER_IT && brain.bot.hasLineOfSight(enderman)) lastSeen = ticks();
        // It got to it before the boat was there.
        if (enderman.distanceTo(brain.bot) < REACHED && brain.bot.hurtTime > 0) reached = ticks();
        if (reached >= 0 && ticks() - reached < DUEL_FOR && brain.fighter.duelEnderman()) {
            reached = ticks();
            return State.BUSY;
        }
        if (ticks() - lastSeen > LOST) return boat == null ? State.DONE : takeBack();
        if (boat != null) return lure();
        if (!near) {
            // On flat ground first: once it is angry it is there in no time.
            near = enderman.isCreepy() || brain.bot.position().subtract(Vec3.atBottomCenterOf(spot)).horizontalDistance() < 0.8 && brain.bot.onGround();
            return near ? State.BUSY : brain.walker.go(new Goals.At(spot), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
        }
        brain.walker.legs.stay(brain.bot.position());
        brain.hands.select(stack -> stack.is(ItemTags.BOATS));
        if (!enderman.isCreepy()) return stare();
        // It goes down right at its feet, so that it is in there at once.
        if (enderman.distanceTo(brain.bot) < CLOSE) return ++placing > PLACING ? State.FAILED : putDown();
        brain.hands.lookAt(enderman.position().add(0, 0.4, 0), 4);
        return State.BUSY;
    }

    /** It has to see that it is being looked at. */
    private State stare() {
        brain.hands.lookAt(enderman.getEyePosition(), 0.2);
        return ++stared > STARING ? State.FAILED : State.BUSY;
    }

    /** In front of its feet, on the side it comes from. */
    private State putDown() {
        Vec3 way = flat(enderman.position().subtract(brain.bot.position()));
        brain.walker.legs.stay(brain.bot.position());
        if (!brain.hands.select(stack -> stack.is(ItemTags.BOATS))) return State.FAILED;
        brain.hands.lookAt(brain.bot.position().add(way.scale(BEHIND)), 4);
        var ground = brain.hands.crosshair();
        double far = ground.getLocation().subtract(brain.bot.position()).horizontalDistance();
        if (ground.getType() == HitResult.Type.MISS || far < 1 || far > 2.6 || ground.getLocation().y > brain.bot.getY() + 0.6) return State.BUSY;
        brain.hands.use();
        for (AbstractBoat near : brain.bot.level().getEntitiesOfClass(AbstractBoat.class, brain.bot.getBoundingBox().inflate(4), near -> near.isAlive() && near.getPassengers().isEmpty())) boat = near;
        return State.BUSY;
    }

    /** Keeps the boat between them until it walks into it. */
    private State lure() {
        Vec3 way = flat(boat.position().subtract(enderman.position()));
        step(boat.position().add(way.scale(NEXT_TO_IT)));
        if (enderman.distanceTo(brain.bot) < 3) hit();
        else brain.hands.lookAt(enderman.position().add(0, 1.2, 0), 4);
        return State.BUSY;
    }

    private State fight() {
        Vec3 away = flat(brain.bot.position().subtract(boat.position()));
        double far = brain.bot.position().subtract(boat.position()).horizontalDistance();
        if (Math.abs(far - SAFE) > SLACK) step(boat.position().add(away.scale(SAFE)));
        else brain.walker.legs.stay(brain.bot.position());
        hit();
        return State.BUSY;
    }

    private void hit() {
        brain.hands.select(Want::isWeapon);
        AABB box = enderman.getBoundingBox().deflate(0.05);
        Vec3 eye = brain.bot.getEyePosition();
        brain.hands.lookAt(new Vec3(Math.clamp(eye.x, box.minX, box.maxX), Math.clamp(eye.y, box.minY, box.maxY), Math.clamp(eye.z, box.minZ, box.maxZ)), 1.5);
        brain.fighter.strike(enderman);
    }

    /** One hit with an axe breaks it, and it drops as an item. */
    private State takeBack() {
        if (boat.distanceTo(brain.bot) > 12) return State.DONE;
        if (boat.distanceTo(brain.bot) > 2.6) {
            step(boat.position());
            return State.BUSY;
        }
        brain.walker.legs.stay(brain.bot.position());
        brain.hands.select(Want::isWeapon);
        brain.hands.lookAt(boat.getBoundingBox().getCenter(), 2);
        if (brain.bot.getAttackStrengthScale(0.5f) > 0.9 && brain.hands.crosshairOn(boat, Hands.HIT_REACH)) brain.hands.hit(boat);
        return State.BUSY;
    }

    /** That way, but not off an edge. */
    private void step(Vec3 to) {
        Vec3 way = to.subtract(brain.bot.position()).multiply(1, 0, 1);
        if (way.length() > 0.1) brain.walker.legs.push(way.normalize(), false, false);
    }

    private static Vec3 flat(Vec3 way) {
        Vec3 level = way.multiply(1, 0, 1);
        return level.lengthSqr() < 1.0E-4 ? new Vec3(1, 0, 0) : level.normalize();
    }

    @Override
    public String toString() {
        return "catch an enderman in a boat";
    }
}
