package dev.speedrunner;

import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Counts along with blazes: one glows for three seconds, shoots three times, and pauses for five. That way it can have its
 * shield up in time, also for one behind its back.
 */
final class Volleys {
    /** Ticks of glowing before the shield goes up, until the last shot, and from that shot until it glows again. */
    private static final int SHIELD_UP = 46, LAST_SHOT = 74, PAUSE = 100, MARGIN = 6, ATTENTION = 12, REACTION = 6;
    private static final double RANGE = 36, TICKS_PER_BLOCK = 1.8, ARMS_LENGTH = 4.5;
    private static final int JUST_NOW = 40;

    private static final class Rhythm {
        int start, seen = -100;
        boolean glowing;
    }

    private final Brain brain;
    private final BotPlayer bot;
    private final Map<UUID, Rhythm> rhythms = new HashMap<>();

    Volleys(Brain brain) {
        this.brain = brain;
        bot = brain.bot;
    }

    /** Holds up the shield towards shots that are about to come. Says whether it does. */
    boolean block(Memory memory) {
        Memory.Sighting danger = watch(memory);
        if (danger == null) return false;
        if (somethingCloser(memory)) return false;
        if (brain.visible(danger) instanceof Blaze blaze && brain.fighter.strike(blaze)) return true;
        if (danger.pos().distanceTo(bot.position()) < 5) brain.hands.select(Want::isWeapon);
        if (!brain.hands.block()) return false;
        brain.hands.lookAt(danger.pos().add(0, 0.9, 0), 4);
        if (bot.onGround()) brain.walker.legs.stay(bot.position());
        return true;
    }

    /** Something else at arm's length hurts more than a fireball, and the shield would face the wrong way. */
    private boolean somethingCloser(Memory memory) {
        for (Memory.Sighting sighting : memory.creatures().values()) {
            if (sighting.type() == EntityTypes.BLAZE || !(brain.visible(sighting) instanceof LivingEntity creature) || !(creature instanceof Enemy) || !creature.isAlive()) continue;
            if (!Brain.isLeftAlone(creature.getType()) && creature.distanceTo(bot) < ARMS_LENGTH) return true;
        }
        LivingEntity attacker = bot.getLastHurtByMob();
        return attacker != null && attacker.isAlive() && !(attacker instanceof Blaze) && bot.tickCount - bot.getLastHurtByMobTimestamp() < JUST_NOW && attacker.distanceTo(bot) < ARMS_LENGTH;
    }

    /** The closest blaze that is about to shoot at it, or did just now. */
    private Memory.Sighting watch(Memory memory) {
        int now = bot.tickCount;
        Memory.Sighting worst = null;
        for (Memory.Sighting sighting : memory.creatures().values()) {
            if (sighting.type() != EntityTypes.BLAZE) continue;
            double distance = sighting.pos().distanceTo(bot.position());
            if (distance > RANGE) continue;
            Rhythm rhythm = rhythms.computeIfAbsent(sighting.id(), id -> new Rhythm());
            if (brain.visible(sighting) instanceof Blaze blaze) {
                // Without having seen it start, it may shoot any moment.
                if (blaze.isOnFire() && !rhythm.glowing) rhythm.start = now - rhythm.seen <= ATTENTION ? now : Math.min(now, now - SHIELD_UP + REACTION);
                else if (!blaze.isOnFire() && rhythm.glowing) rhythm.start = now - LAST_SHOT;
                rhythm.glowing = blaze.isOnFire();
                rhythm.seen = now;
            }
            if (rhythm.start == 0) continue;
            int since = now - rhythm.start, landed = LAST_SHOT + MARGIN + (int) (distance * TICKS_PER_BLOCK);
            // Out of its sight it waits with the shots until it sees its target again.
            if (since > LAST_SHOT + PAUSE) since -= LAST_SHOT + PAUSE;
            else if (rhythm.glowing) since = Math.min(since, LAST_SHOT);
            if (since < SHIELD_UP || since > landed || !clear(sighting)) continue;
            if (worst == null || distance < worst.pos().distanceTo(bot.position())) worst = sighting;
        }
        if (now % 1200 == 0) rhythms.keySet().removeIf(id -> !memory.creatures().containsKey(id));
        return worst;
    }

    private boolean clear(Memory.Sighting blaze) {
        Vec3 from = blaze.pos().add(0, 0.9, 0);
        return bot.level().clip(new ClipContext(from, bot.getEyePosition(), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot)).getType() == HitResult.Type.MISS;
    }
}
