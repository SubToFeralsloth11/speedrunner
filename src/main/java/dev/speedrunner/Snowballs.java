package dev.speedrunner;

import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Throws snowballs at blazes. Each does three damage to them, from much farther than an axe reaches. */
final class Snowballs {
    /** A hit makes it immune for ten ticks, so it takes turns when there are more. */
    private static final int PAUSE = 4, IMMUNE = 10;
    private static final double SPEED = 1.5, GRAVITY = 0.03, FARTHEST = 18, NEAREST = 2.5, HALF_WIDTH = 0.35;

    private final Brain brain;
    private final BotPlayer bot;
    private final Map<UUID, Integer> thrown = new HashMap<>();
    private int last;

    Snowballs(Brain brain) {
        this.brain = brain;
        bot = brain.bot;
    }

    /** Says whether it did anything this tick. */
    boolean tick(Memory memory) {
        if (brain.count(Want.SNOWBALL) == 0) return false;
        LivingEntity foe = brain.foe();
        if (foe != null && foe.isAlive() && !(foe instanceof Blaze) && foe.distanceTo(bot) < 4.5) return false;
        LivingEntity target = null;
        double best = Double.MAX_VALUE;
        for (Memory.Sighting sighting : memory.creatures().values()) {
            if (sighting.type() != EntityTypes.BLAZE || !(brain.visible(sighting) instanceof LivingEntity blaze) || !blaze.isAlive()) continue;
            double distance = blaze.distanceTo(bot);
            if (distance > FARTHEST) continue;
            if (distance < NEAREST && brain.count(Want::isWeapon) > 0) return false; // the axe is better there
            // The same one until it is dead, apart from the short time that it cannot be hurt.
            double score = distance + (bot.tickCount - thrown.getOrDefault(blaze.getUUID(), -100) < IMMUNE ? 30 : 0) - (blaze.getUUID().equals(brain.lastHit()) ? 4 : 0);
            if (score < best) {
                best = score;
                target = blaze;
            }
        }
        if (target == null || !brain.hands.select(Want.SNOWBALL.matches)) return false;
        double distance = target.distanceTo(bot), time = distance / SPEED;
        Vec3 aim = target.getBoundingBox().getCenter().add(target.getDeltaMovement().scale(time * 0.7)).add(0, GRAVITY * time * time / 2, 0);
        brain.hands.lookAt(aim, 1);
        if (bot.onGround()) brain.walker.legs.stay(bot.position());
        Vec3 way = aim.subtract(bot.getEyePosition()).normalize();
        double off = Math.toDegrees(Math.acos(Math.min(1, way.dot(bot.getViewVector(1)))));
        if (off < Math.toDegrees(Math.atan(HALF_WIDTH / distance)) && bot.tickCount - last >= PAUSE && best < 30) {
            brain.hands.use();
            last = bot.tickCount;
            thrown.put(target.getUUID(), bot.tickCount);
            brain.lastHit(target.getUUID());
        }
        return true;
    }
}
