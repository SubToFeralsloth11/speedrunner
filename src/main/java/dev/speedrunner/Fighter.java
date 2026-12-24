package dev.speedrunner;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Creeper;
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

    private final Brain brain;
    private final BotPlayer bot;
    private final Hands hands;
    private final Legs legs;
    private int waiting;
    private int hits, crits;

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
        Vec3 eye = bot.getEyePosition();
        AABB box = target.getBoundingBox();
        Vec3 closest = new Vec3(Mth.clamp(eye.x, box.minX, box.maxX), Mth.clamp(eye.y, box.minY, box.maxY), Mth.clamp(eye.z, box.minZ, box.maxZ));
        double distance = closest.distanceTo(eye);
        Vec3 away = target.position().subtract(bot.position());
        boolean flying = target instanceof Blaze;
        if (flying ? distance > BLAZE_RANGE : distance > 6 || Math.abs(away.y) > 2.5) return false;

        hands.select(Want::isWeapon);
        Vec3 middle = box.getCenter();
        Vec3 aim = new Vec3(middle.x, Mth.clamp(eye.y, box.minY + 0.2, box.maxY - 0.15), middle.z).add(target.getDeltaMovement().multiply(1, 0, 1));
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

    /** It hovers and shoots, so there is no waiting for the best moment: get under it behind the shield, and hit whenever it is in reach. */
    private void fightBlaze(LivingEntity blaze, Vec3 way, double across, double distance, boolean canHit, double ticksLeft) {
        if (canHit) {
            hits++;
            if (!bot.onGround() && bot.getDeltaMovement().y < 0) crits++;
            hands.hit(blaze);
            return;
        }
        boolean high = blaze.getY() > bot.getY() + 1.2;
        boolean jump = bot.onGround() && high && ticksLeft < 5 && across < 2.5 && distance < Hands.HIT_REACH + 1.3;
        // The shield comes down just in time to be able to hit.
        boolean covered = (distance > 4.5 || ticksLeft > 6) && hands.block();
        legs.push(across > 1.2 ? way : Vec3.ZERO, !covered && distance > 4, jump);
    }
}
