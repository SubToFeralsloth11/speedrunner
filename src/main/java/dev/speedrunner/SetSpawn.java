package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** Puts a bed down where it stands: to start again from here when it dies, or only to sleep in it. */
final class SetSpawn extends Activity {
    private static final int AROUND = 5;

    private final BlockPos stand;
    private final Direction way;
    private final BlockPos foot, head;
    private boolean camp;

    private SetSpawn(Brain brain, BlockPos stand, Direction way) {
        super(brain);
        this.stand = stand;
        this.way = way;
        foot = stand.relative(way);
        head = foot.relative(way);
    }

    /** The easiest place for one close by, or null when there is none. */
    static SetSpawn here(Brain brain) {
        ServerLevel level = brain.bot.level();
        BlockPos at = brain.bot.blockPosition();
        SetSpawn best = null;
        double bestCost = Double.MAX_VALUE;
        for (BlockPos near : BlockPos.withinManhattan(at, AROUND, 1, AROUND)) {
            if (near.distManhattan(at) >= bestCost) break;
            if (!level.getBlockState(near).getCollisionShape(level, near).isEmpty() || !level.getBlockState(near.above()).getCollisionShape(level, near.above()).isEmpty()
                    || !level.getFluidState(near).isEmpty() || level.getBlockState(near).is(Blocks.NETHER_PORTAL) || !level.getBlockState(near.below()).isFaceSturdy(level, near.below(), Direction.UP)) continue;
            BlockPos stand = near.immutable();
            for (Direction way : Direction.Plane.HORIZONTAL) {
                SetSpawn bed = new SetSpawn(brain, stand, way);
                int digs = bed.digs();
                double cost = digs == Integer.MAX_VALUE ? Double.MAX_VALUE : stand.distManhattan(at) + digs * 3;
                if (cost < bestCost) {
                    best = bed;
                    bestCost = cost;
                }
            }
        }
        return best;
    }

    /** Only for the night, or null when there is no place for it. */
    static SetSpawn camp(Brain brain) {
        SetSpawn bed = here(brain);
        if (bed != null) bed.camp = true;
        return bed;
    }

    static boolean isSetNear(BotPlayer bot, BlockPos place, double range) {
        var spawn = bot.getRespawnConfig();
        return spawn != null && spawn.respawnData().dimension() == bot.level().dimension() && spawn.respawnData().pos().closerThan(place, range);
    }

    /** How many blocks are in the way of it, or a very large number where it does not fit. */
    private int digs() {
        ServerLevel level = brain.bot.level();
        int digs = 0;
        for (BlockPos pos : new BlockPos[] {foot, head}) {
            var state = level.getBlockState(pos);
            if (!level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP) || !state.getFluidState().isEmpty()) return Integer.MAX_VALUE;
            if (state.is(Blocks.OBSIDIAN) || state.is(Blocks.NETHER_PORTAL)) return Integer.MAX_VALUE;
            for (Direction side : Direction.values()) {
                if (!level.getFluidState(pos.relative(side)).isEmpty() || level.getBlockState(pos.relative(side)).is(Blocks.NETHER_PORTAL)) return Integer.MAX_VALUE;
            }
            if (!state.canBeReplaced()) digs++;
            BlockPos above = pos.above();
            if (!level.getFluidState(above.above()).isEmpty() || level.getBlockState(above).is(Blocks.OBSIDIAN)) return Integer.MAX_VALUE;
            if (isShut(above)) digs++;
        }
        return digs;
    }

    /** The game refuses a bed with a solid block over it. */
    private boolean isShut(BlockPos above) {
        return brain.bot.level().getBlockState(above).isSuffocating(brain.bot.level(), above);
    }

    @Override
    int limit() {
        return 500;
    }

    @Override
    State tick() {
        ServerLevel level = brain.bot.level();
        if (brain.bot.isSleeping()) brain.bot.stopSleepInBed(true, true);
        if (camp && level.getBlockState(foot).is(BlockTags.BEDS)) {
            brain.strategy().camp(foot);
            return State.DONE;
        }
        if (!camp && isSetNear(brain.bot, foot, 3)) {
            brain.milestone("bed next to the portal");
            return State.DONE;
        }
        if (brain.bot.position().distanceTo(Vec3.atBottomCenterOf(stand)) > 0.9) {
            return brain.walker.go(new Goals.At(stand), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
        }
        brain.walker.legs.stay(Vec3.atBottomCenterOf(stand));
        for (BlockPos pos : new BlockPos[] {foot.above(), head.above()}) {
            if (isShut(pos)) return brain.hands.dig(pos, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        }
        if (level.getBlockState(foot).is(BlockTags.BEDS)) return brain.hands.interact(foot) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        for (BlockPos pos : new BlockPos[] {foot, head}) {
            if (!level.getBlockState(pos).canBeReplaced()) return brain.hands.dig(pos, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        }
        return brain.hands.place(foot, Want.BED.matches, brain.memory()) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
    }

    @Override
    void failed() {
        if (camp) brain.strategy().sleepLater();
        else brain.reach("no room for a bed");
    }

    @Override
    public String toString() {
        return (camp ? "put a bed here for the night, " : "put a bed here, ") + way;
    }
}
