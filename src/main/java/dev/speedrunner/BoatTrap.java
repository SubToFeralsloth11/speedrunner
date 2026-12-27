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
    /** From the middle of the boat: it reaches about 1.8 blocks, and the axe a little more than 3. */
    private static final double SAFE = 2.35, SLACK = 0.18, BEHIND = 1.5, AFTER_IT = 48, CLOSE = 7;
    private static final int LOST = 100, STARING = 160;

    private final EnderMan enderman;
    private AbstractBoat boat;
    private boolean caught;
    private int lastSeen, stared;

    BoatTrap(Brain brain, EnderMan enderman) {
        super(brain);
        this.enderman = enderman;
    }

    static boolean canUse(Brain brain) {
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
        return best == null ? null : new BoatTrap(brain, best);
    }

    @Override
    void failed() {
        brain.ignore(enderman.getUUID());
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
        if (enderman.distanceTo(brain.bot) < AFTER_IT && brain.bot.hasLineOfSight(enderman)) lastSeen = ticks();
        if (ticks() - lastSeen > LOST) return boat == null ? State.DONE : takeBack();
        if (boat == null && !enderman.isCreepy()) return stare();
        // The boat only goes down once it is close, or it would come from another side.
        if (boat == null && enderman.distanceTo(brain.bot) > CLOSE) {
            brain.walker.legs.stay(brain.bot.position());
            brain.hands.select(stack -> stack.is(ItemTags.BOATS));
            brain.hands.lookAt(enderman.position().add(0, 1.2, 0), 4);
            return State.BUSY;
        }
        return boat == null ? putDown() : lure();
    }

    /** It has to see that it is being looked at. */
    private State stare() {
        brain.walker.legs.stay(brain.bot.position());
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
        step(boat.position().add(way.scale(BEHIND + 0.4)));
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
