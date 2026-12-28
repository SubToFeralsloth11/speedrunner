package dev.speedrunner;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Melee the way the player fights: jump, and hit on the way down for a critical hit, then stay out of reach while the weapon recharges. */
final class Fighter {
    /** Ticks from a jump until the bot is falling fast enough for a critical hit. */
    private static final double JUMP_LEAD = 7;
    private static final double READY = 0.92;
    private static final int PATIENCE = 14;
    private static final double BLAZE_RANGE = 14;
    /** How far a creeper's fuse has burned when it is too late to run. */
    private static final float LAST_MOMENT = 0.6f;
    /** Found with drills: how far to stay while the weapon recharges, where to start the jump, and how close to get. */
    private static final double SAFE_DISTANCE = 4.5;
    private static final double JUMP_DISTANCE = 4.8;
    private static final double KEEP = 2.8;
    private static final float DESPERATE = 9;
    private static final double UNDER_IT = 2, LEGS = 1.1, DUEL = 5, REACHED = 3.5;
    /** Ticks between two of their hits, and how long after one it is safe to lower the shield. */
    private static final int SWING = 20, OPENING = 9, FORGOTTEN = 40;

    private final Brain brain;
    private final BotPlayer bot;
    private final Hands hands;
    private final Legs legs;
    private int waiting;
    private int hits, crits;
    /** For duels: who it is with, when that one last swung at it, and since when it goes on. */
    private LivingEntity rival;
    private int swung, since;

    Fighter(Brain brain) {
        this.brain = brain;
        bot = brain.bot;
        hands = brain.hands;
        legs = brain.walker.legs;
    }

    int hits() {
        return hits;
    }

    int crits() {
        return crits;
    }

    /** Fights this creature for one tick. False when it is too far away or out of the way to reach directly. */
    boolean fight(LivingEntity target) {
        if (target instanceof EnderMan enderman && enderman.isCreepy() && duel(target)) return true;
        Vec3 eye = bot.getEyePosition();
        AABB box = target.getBoundingBox();
        Vec3 closest = new Vec3(Mth.clamp(eye.x, box.minX, box.maxX), Mth.clamp(eye.y, box.minY, box.maxY), Mth.clamp(eye.z, box.minZ, box.maxZ));
        double distance = closest.distanceTo(eye);
        Vec3 away = target.position().subtract(bot.position());
        boolean flying = target instanceof Blaze;
        if (flying ? distance > BLAZE_RANGE : distance > 6 || Math.abs(away.y) > 2.5) return false;

        // Over a gap or behind a railing it takes a real route to get to.
        if (flying && away.horizontalDistance() > UNDER_IT
                && !Ground.straight(brain.memory(), bot.position(), bot.position().add(away.multiply(1, 0, 1).normalize().scale(away.horizontalDistance() - UNDER_IT)), 0.3, false)) return false;
        hands.select(Want::isWeapon);
        Vec3 middle = box.getCenter();
        // Looked in the eyes from close by, an enderman teleports away.
        double top = target instanceof EnderMan ? box.minY + LEGS : box.maxY - 0.15;
        Vec3 aim = new Vec3(middle.x, Mth.clamp(eye.y, box.minY + 0.2, top), middle.z).add(target.getDeltaMovement().multiply(1, 0, 1));
        hands.lookAt(aim, 2.5);

        Vec3 way = away.multiply(1, 0, 1).lengthSqr() < 1e-3 ? Vec3.ZERO : away.multiply(1, 0, 1).normalize();
        double charge = bot.getAttackStrengthScale(0.5f);
        double ticksLeft = (1 - charge) * bot.getCurrentItemAttackStrengthDelay();
        boolean inReach = hands.crosshairOn(target, Hands.HIT_REACH);
        boolean falling = !bot.onGround() && bot.getDeltaMovement().y < 0 && bot.fallDistance > 0;

        if (target instanceof Creeper creeper && creeper.getSwellDir() > 0 && !(inReach && charge > READY)) {
            if (creeper.getSwelling(1) > LAST_MOMENT && hands.block()) {
                legs.push(Vec3.ZERO, false, false);
                return true;
            }
            // Backwards while it is about to be able to hit again, and otherwise turn and run.
            boolean turn = ticksLeft > 6 && distance < 6;
            if (turn) hands.lookAt(eye.subtract(way.scale(5)), 20);
            legs.push(way.scale(-1), turn, false);
            return true;
        }
        if (target instanceof Creeper && inReach && charge > READY) {
            // No time for a critical hit: every blow also knocks it out of range.
            hits++;
            hands.hit(target);
            return true;
        }
        if (inReach && charge > READY) {
            // Hurt badly, it takes the hit it can get.
            boolean canJump = bot.getHealth() > DESPERATE && !bot.isInWater() && !bot.onClimbable();
            if (falling && !bot.isSprinting() || !canJump || ++waiting > PATIENCE) {
                if (falling && !bot.isSprinting() && canJump) crits++;
                hits++;
                waiting = 0;
                hands.hit(target);
                return true;
            }
        } else if (!inReach) {
            waiting = 0;
        }
        boolean shooter = Brain.isShooter(target.getType());
        boolean charging = ticksLeft > JUMP_LEAD + 3;
        if (charging && !shooter && distance < 4.5 && hands.block()) {
            // Behind the shield it does not have to run.
            legs.push(distance < 1.5 ? way.scale(-1) : Vec3.ZERO, false, false);
        } else if (charging && !shooter) {
            legs.push(distance < SAFE_DISTANCE ? way.scale(-1) : Vec3.ZERO, false, false);
        } else {
            boolean jump = bot.onGround() && ticksLeft <= JUMP_LEAD && distance < JUMP_DISTANCE;
            // In the air it holds back, to hit from as far away as it can.
            Vec3 press = distance > KEEP ? way : distance < KEEP - 0.8 ? way.scale(-1) : Vec3.ZERO;
            legs.push(press, distance > JUMP_DISTANCE, jump);
        }
        return true;
    }

    /** Fights an angry enderman that has reached it, from behind the shield. False when there is none. */
    boolean duelEnderman() {
        EnderMan closest = null;
        for (EnderMan enderman : bot.level().getEntitiesOfClass(EnderMan.class, bot.getBoundingBox().inflate(REACHED), e -> e.isAlive() && e.isCreepy() && !e.isPassenger())) {
            if (bot.hasLineOfSight(enderman) && (closest == null || enderman.distanceToSqr(bot) < closest.distanceToSqr(bot))) closest = enderman;
        }
        return closest != null && duel(closest);
    }

    /**
     * Behind the shield, and a hit right after each of theirs: they need a second between two. False without a shield, or when it is
     * too far away.
     */
    boolean duel(LivingEntity target) {
        double distance = target.position().subtract(bot.position()).horizontalDistance();
        if (bot.getOffhandItem().getItem() != Items.SHIELD || distance > DUEL || Math.abs(target.getY() - bot.getY()) > 2.5) return false;
        if (target != rival || bot.tickCount - since > FORGOTTEN) {
            rival = target;
            swung = bot.tickCount - SWING;
        }
        since = bot.tickCount;
        if (target.swinging && target.swingTime <= 1) swung = bot.tickCount;
        hands.select(Want::isWeapon);
        AABB box = target.getBoundingBox();
        double top = target instanceof EnderMan ? box.minY + LEGS : box.maxY - 0.15;
        hands.lookAt(new Vec3(box.getCenter().x, Mth.clamp(bot.getEyeY(), box.minY + 0.2, top), box.getCenter().z), 2.5);
        int ago = bot.tickCount - swung;
        boolean open = ago <= OPENING || ago > SWING * 2;
        Vec3 way = target.position().subtract(bot.position()).multiply(1, 0, 1);
        legs.push(distance > KEEP && way.lengthSqr() > 1e-3 ? way.normalize() : Vec3.ZERO, false, false);
        if (open && strike(target)) {
            if (ago > SWING * 2) swung = bot.tickCount - SWING;
            return true;
        }
        hands.block();
        return true;
    }

    /** Hits it right now if it can, without going for a critical hit. */
    boolean strike(LivingEntity target) {
        if (!Want.isWeapon(bot.getMainHandItem()) || bot.getAttackStrengthScale(0.5f) <= READY || !hands.crosshairOn(target, Hands.HIT_REACH)) return false;
        hits++;
        hands.hit(target);
        return true;
    }
}
