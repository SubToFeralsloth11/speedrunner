package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * Straight down from its hole next to a spawner of blazes, inside the tower that stands on. Closed in at the bottom it is so far
 * away that the game takes the blazes out of the world. Then it builds itself back up, and was never out in the open.
 */
final class Shaft extends Activity {
    /** Most of them are gone after this long. */
    static final int LONG_ENOUGH = 2400;

    private final BlockPos hole;
    private final int bottom, top;
    private int step = Integer.MIN_VALUE;

    /** From this hole down to that height, and then up to the other one. */
    Shaft(Brain brain, BlockPos hole, int bottom, int top) {
        super(brain);
        this.hole = hole;
        this.bottom = bottom;
        this.top = top;
    }

    /** Whether the bot is in it, at whatever height. */
    static boolean isIn(BlockPos at, BlockPos hole, int bottom) {
        return at.getX() == hole.getX() && at.getZ() == hole.getZ() && at.getY() <= hole.getY() + 2 && at.getY() >= bottom;
    }

    @Override
    int limit() {
        return 9000;
    }

    /** Nothing gets at it in here. */
    boolean holds() {
        return isIn(brain.bot.blockPosition(), hole, bottom);
    }

    @Override
    boolean runsAway() {
        return true;
    }

    @Override
    State tick() {
        BlockPos at = brain.bot.blockPosition();
        if (!isIn(at, hole, bottom)) return brain.walker.go(new Goals.At(hole), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
        brain.walker.legs.stay(Vec3.atBottomCenterOf(new BlockPos(hole.getX(), at.getY(), hole.getZ())));
        if (brain.strategy().away > LONG_ENOUGH) return up(at);
        if (at.getY() > bottom) return down(at);
        brain.strategy().away++;
        var food = brain.bestFood();
        int full = brain.bot.getFoodData().getFoodLevel();
        if (food != null && (full < 18 || full < 20 && brain.bot.getHealth() < brain.bot.getMaxHealth())) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
        }
        return State.BUSY;
    }

    private State down(BlockPos at) {
        if (!brain.bot.onGround()) return State.BUSY;
        // The shaft is closed as soon as it fits in below that.
        BlockPos lid = at.above(2);
        if (at.getY() <= hole.getY() && at.getY() > hole.getY() - 3 && !isFull(lid)) return of(brain.hands.place(lid, Hands::isSpare, brain.memory()));
        return of(brain.hands.dig(at.below(), brain.memory()));
    }

    private State up(BlockPos at) {
        if (at.getY() >= top && brain.bot.onGround()) return State.DONE;
        if (brain.bot.onGround()) {
            BlockPos over = at.above(2);
            if (isFull(over)) return of(brain.hands.dig(over, brain.memory()));
            step = at.getY();
            brain.walker.legs.jump();
        }
        BlockPos pos = new BlockPos(hole.getX(), step, hole.getZ());
        if (step == Integer.MIN_VALUE || isFull(pos)) return State.BUSY;
        // It only fits once its feet are above it. Until then it is looking down at the place already.
        if (brain.bot.getY() >= step + 1) return of(brain.hands.place(pos, Hands::isSpare, brain.memory()));
        brain.hands.select(Hands::isSpare);
        brain.hands.lookAt(Vec3.atBottomCenterOf(pos), 1);
        return State.BUSY;
    }

    private static State of(Hands.Result result) {
        return result == Hands.Result.FAILED ? State.FAILED : State.BUSY;
    }

    private boolean isFull(BlockPos pos) {
        return !brain.bot.level().getBlockState(pos).getCollisionShape(brain.bot.level(), pos).isEmpty();
    }

    @Override
    public String toString() {
        return "wait inside the tower until the blazes are gone";
    }
}
