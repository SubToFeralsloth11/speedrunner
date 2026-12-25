package dev.speedrunner;

import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;

/**
 * Turns the head the way a hand on a mouse does: in flicks that speed up and slow down, land slightly off, and are followed
 * by a correction. Flick lengths come from 4,100 turns in the player's recordings.
 */
final class Mouse {
    /** The turn of one mouse count at the player's sensitivity of 50%. */
    private static final double COUNT = 0.15;
    /** Median ticks per flick for turns of these many degrees; the slow quarter takes about 1.5 times as long. */
    private static final double[] ANGLES = {3, 6, 17, 37, 70, 130, 250}, TICKS = {1, 2, 4, 5, 6, 8, 14};
    private static final double RESTART_ANGLE = 25, MOST_FOLLOW = 20;

    private final RandomSource random = RandomSource.create();
    private double flickYaw, flickPitch, aimedYaw, aimedPitch;
    private int flickLength, flickTick, rest;

    /** Moves the view for one tick. The hand leaves an error smaller than {@code slack} degrees alone. */
    void turn(BotPlayer bot, double yaw, double pitch, double slack) {
        double yawError = Mth.wrapDegrees(yaw - bot.getYRot()), pitchError = Mth.clamp(pitch, -90, 90) - bot.getXRot();
        if (flickTick < flickLength && Math.hypot(Mth.wrapDegrees(yaw - aimedYaw), pitch - aimedPitch) > RESTART_ANGLE) flickLength = 0;
        if (flickTick >= flickLength) {
            double size = Math.hypot(yawError, pitchError);
            if (rest > 0) rest--;
            else if (size > slack) start(yaw, pitch, yawError, pitchError, size);
        }
        double turnYaw = 0, turnPitch = 0;
        if (flickTick < flickLength) {
            double part = progress(flickTick + 1) - progress(flickTick);
            turnYaw = flickYaw * part;
            turnPitch = flickPitch * part;
            if (++flickTick == flickLength) rest = random.nextInt(4);
        } else if (random.nextInt(3) == 0) { // the hand is never quite still
            turnYaw = random.nextGaussian() * 0.3;
            turnPitch = random.nextGaussian() * 0.15;
        }
        bot.setYRot((float) (bot.getYRot() + Math.round(turnYaw / COUNT) * COUNT));
        bot.setXRot((float) Mth.clamp(bot.getXRot() + Math.round(turnPitch / COUNT) * COUNT, -90, 90));
    }

    /** Follows a view that hardly changes, count by count. Only big turns take several ticks. */
    void follow(BotPlayer bot, double yaw, double pitch) {
        flickLength = 0;
        double turnYaw = Mth.clamp(Mth.wrapDegrees(yaw - bot.getYRot()), -MOST_FOLLOW, MOST_FOLLOW), turnPitch = Mth.clamp(pitch - bot.getXRot(), -MOST_FOLLOW, MOST_FOLLOW);
        bot.setYRot((float) (bot.getYRot() + Math.round(turnYaw / COUNT) * COUNT));
        bot.setXRot((float) Mth.clamp(bot.getXRot() + Math.round(turnPitch / COUNT) * COUNT, -90, 90));
    }

    private void start(double yaw, double pitch, double yawError, double pitchError, double size) {
        double ticks = TICKS[TICKS.length - 1];
        for (int i = 0; i < ANGLES.length; i++) {
            if (size > ANGLES[i]) continue;
            ticks = i == 0 ? TICKS[0] : Mth.lerp((size - ANGLES[i - 1]) / (ANGLES[i] - ANGLES[i - 1]), TICKS[i - 1], TICKS[i]);
            break;
        }
        flickLength = Math.max(1, (int) Math.round(ticks * Math.exp(random.nextGaussian() * 0.4)));
        flickTick = 0;
        double miss = 1 + random.nextGaussian() * 0.05;
        flickYaw = yawError * miss;
        flickPitch = pitchError * miss + random.nextGaussian() * size * 0.02;
        aimedYaw = yaw;
        aimedPitch = pitch;
    }

    /** Smooth start and stop, fastest a little before the middle. */
    private double progress(int tick) {
        double t = Math.pow((double) tick / flickLength, 0.8);
        return t * t * t * (10 + t * (6 * t - 15));
    }
}
