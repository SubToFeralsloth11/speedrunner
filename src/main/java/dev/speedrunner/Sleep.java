package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;

/** Sleeps in this bed until it is day. In the dark monsters kill it again and again, and this takes five seconds. */
final class Sleep extends Activity {
    private static final int FALLING_ASLEEP = 160, CLICK_EVERY = 12, MOST_CLICKS = 4;
    private static final double BESIDE = 2.4;

    private final BlockPos bed;
    private final int limit;
    private int asleep, clicks, clickedAt = -CLICK_EVERY;

    Sleep(Brain brain, BlockPos bed) {
        super(brain);
        this.bed = bed;
        limit = 1200 + bed.distManhattan(brain.bot.blockPosition()) * 10;
    }

    @Override
    int limit() {
        return limit;
    }

    @Override
    State tick() {
        if (brain.bot.isSleeping()) {
            brain.walker.stop();
            // With other players in the world, all of them have to sleep.
            return ++asleep > FALLING_ASLEEP ? giveUp("nobody else sleeps") : State.BUSY;
        }
        if (!brain.strategy().canSleepNow()) {
            if (asleep > 0) brain.note("  slept until the morning");
            return State.DONE;
        }
        if (asleep > 0) return giveUp("something woke it up");
        if (!brain.bot.level().getBlockState(bed).is(BlockTags.BEDS)) return giveUp("the bed is gone");
        if (!bed.closerToCenterThan(brain.bot.position(), BESIDE)) {
            return brain.walker.go(new Goals.Near(bed, BESIDE), true, brain.memory()) == Walker.Result.BLOCKED ? giveUp("no way to the bed") : State.BUSY;
        }
        if (ticks() - clickedAt < CLICK_EVERY) return State.BUSY;
        Hands.Result click = brain.hands.interact(bed);
        if (click == Hands.Result.FAILED) return giveUp("cannot reach the bed");
        if (click == Hands.Result.DONE) {
            clickedAt = ticks();
            if (++clicks > MOST_CLICKS) return giveUp("there are monsters close by");
        }
        return State.BUSY;
    }

    /** Not a failure: it goes on with what it was doing, and tries again a little later. */
    private State giveUp(String why) {
        brain.note("  cannot sleep, " + why);
        brain.strategy().sleepLater();
        return State.DONE;
    }

    @Override
    void end() {
        if (brain.bot.isSleeping()) brain.bot.stopSleepInBed(true, true);
    }

    @Override
    void failed() {
        brain.strategy().sleepLater();
    }

    @Override
    public String toString() {
        return "sleep in the bed at " + bed.toShortString();
    }
}
