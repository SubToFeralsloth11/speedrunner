package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Builds a straight bridge at walking speed: backwards and diagonally, without sneaking. The next block goes against the last one
 * in the moment its feet hang over the edge, which is one or two ticks for every block.
 */
final class GodBridge extends Activity {
    /** How far over the edge it aims at least and at most. Farther out than 0.3 it falls. */
    private static final double LEAST_OVER = 0.02, MOST_OVER = 0.45;
    private static final double AIM_DEPTH = 0.5, READY = 1.5;

    private final Direction way, side;
    private final int length;
    private BlockPos last;
    private Vec3 before;
    private int placed, started = -1;

    GodBridge(Brain brain, Direction way, int length) {
        super(brain);
        this.way = way;
        this.length = length;
        side = way.getClockWise();
        last = BlockPos.containing(brain.bot.position().add(0, -0.5, 0));
        // From the edge of what it stands on.
        while (!isOpen(last.relative(way)) && last.distManhattan(brain.bot.blockPosition()) < 6) last = last.relative(way);
    }

    @Override
    int limit() {
        return 200 + length * 12;
    }

    private boolean isOpen(BlockPos pos) {
        return brain.bot.level().getBlockState(pos).canBeReplaced();
    }

    @Override
    State tick() {
        BotPlayer bot = brain.bot;
        Vec3 now = bot.position(), step = before == null ? Vec3.ZERO : now.subtract(before);
        before = now;
        if (now.y < last.getY() + 0.4) return State.FAILED; // it fell
        if (!brain.hands.select(Hands::isSpare)) return State.FAILED;
        if (started < 0) {
            // First it stands still on the last block and turns its back to the gap.
            brain.walker.legs.stay(Vec3.atBottomCenterOf(last.above()));
            boolean turned = aim(now);
            if (turned && now.subtract(Vec3.atBottomCenterOf(last.above())).horizontalDistance() < 0.3 && step.horizontalDistance() < 0.02) started = ticks();
            return State.BUSY;
        }
        if (placed < length && brain.hands.extend(last, way)) {
            last = last.relative(way);
            placed++;
        }
        if (placed >= length) {
            brain.walker.legs.stay(Vec3.atBottomCenterOf(last.above()));
            if (step.horizontalDistance() > 0.03) return State.BUSY;
            brain.note("  god bridge: " + placed + " blocks in " + (ticks() - started) + " ticks");
            return State.DONE;
        }
        brain.walker.legs.stepOff(Vec3.atLowerCornerOf(way.getUnitVec3i()));
        aim(now.add(step));
        return State.BUSY;
    }

    /** Looks at the side of the last block, from where it will be next. Says whether it already did. */
    private boolean aim(Vec3 from) {
        double edge = Vec3.atCenterOf(last).get(way.getAxis()) * way.getAxisDirection().getStep() + 0.5;
        double over = Mth.clamp(from.get(way.getAxis()) * way.getAxisDirection().getStep() - edge, LEAST_OVER, MOST_OVER);
        Vec3 look = Vec3.atLowerCornerOf(way.getOpposite().getUnitVec3i()).add(Vec3.atLowerCornerOf(side.getUnitVec3i()));
        double yaw = Math.toDegrees(Math.atan2(-look.x, look.z));
        double down = from.y + brain.bot.getEyeHeight() - (last.getY() + 1 - AIM_DEPTH);
        double pitch = Math.toDegrees(Math.atan2(down, over * Math.sqrt(2)));
        boolean there = Math.abs(Mth.wrapDegrees(yaw - brain.bot.getYRot())) < READY && Math.abs(pitch - brain.bot.getXRot()) < READY * 2;
        brain.hands.steady(yaw, pitch);
        return there;
    }

    @Override
    void failed() {
        brain.note("  god bridge: fell or stopped after " + placed + " of " + length + " blocks, at " + brain.bot.position());
    }

    @Override
    public String toString() {
        return "god bridge " + length + " blocks " + way;
    }
}
