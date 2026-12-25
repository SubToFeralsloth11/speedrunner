package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndPortalFrameBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** What there is to do in the room with the End portal. */
final class Stronghold {
    private Stronghold() {}

    /** The nearest part of the frame that it saw and that has no eye yet. */
    static BlockPos emptyFrame(Brain brain) {
        Memory memory = brain.memory();
        return memory.findLandmark(brain.bot.blockPosition(), block -> block == Blocks.END_PORTAL_FRAME, pos -> brain.isSkipped(pos) || hasEye(memory, BlockPos.of(pos)));
    }

    private static boolean hasEye(Memory memory, BlockPos pos) {
        BlockState state = Cells.state(memory.cell(pos.getX(), pos.getY(), pos.getZ()));
        return state.hasProperty(EndPortalFrameBlock.HAS_EYE) && state.getValue(EndPortalFrameBlock.HAS_EYE);
    }

    static final class PutEye extends Activity {
        private final BlockPos frame;
        private boolean closer;

        PutEye(Brain brain, BlockPos frame) {
            super(brain);
            this.frame = frame;
        }

        @Override
        int limit() {
            return 600;
        }

        @Override
        State tick() {
            return switch (brain.walker.go(closer ? new Goals.Near(frame.above(), 1.9) : new Goals.Reach(frame), true, brain.memory())) {
                case MOVING -> State.BUSY;
                case BLOCKED -> State.FAILED;
                case ARRIVED -> {
                    if (!brain.hands.select(Want.ENDER_EYE.matches)) yield State.FAILED;
                    if (brain.hands.interact(frame) == Hands.Result.FAILED) {
                        if (closer) yield State.FAILED;
                        closer = true; // something is in the way
                    }
                    BlockState state = brain.bot.level().getBlockState(frame);
                    brain.memory().remember(frame.getX(), frame.getY(), frame.getZ(), state);
                    yield hasEye(brain.memory(), frame) ? State.DONE : State.BUSY;
                }
            };
        }

        @Override
        void failed() {
            brain.skip(frame);
        }

        @Override
        public String toString() {
            return "put an eye in " + frame.toShortString();
        }
    }

    /** Jumps into the portal. */
    static final class StepIn extends Activity {
        private static final double CLOSE = 3;

        private final BlockPos portal;

        StepIn(Brain brain, BlockPos portal) {
            super(brain);
            this.portal = portal;
        }

        @Override
        int limit() {
            return 900;
        }

        @Override
        State tick() {
            Vec3 way = Vec3.atCenterOf(portal).subtract(brain.bot.position());
            if (way.horizontalDistance() > CLOSE || Math.abs(way.y) > CLOSE) {
                return brain.walker.go(new Goals.Near(portal, CLOSE), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            }
            brain.hands.lookAt(Vec3.atCenterOf(portal), 5);
            brain.walker.legs.stepOff(way.multiply(1, 0, 1).normalize());
            brain.walker.legs.alsoJump();
            return State.BUSY;
        }

        @Override
        public String toString() {
            return "jump into the End portal";
        }
    }

    /** Waits in its Nether portal until it is back in the Overworld. */
    static final class GoBack extends Activity {
        private final BlockPos portal;

        GoBack(Brain brain, BlockPos portal) {
            super(brain);
            this.portal = portal;
        }

        @Override
        int limit() {
            return 6000;
        }

        @Override
        State tick() {
            if (brain.bot.level().getBlockState(brain.bot.blockPosition()).is(Blocks.NETHER_PORTAL)) {
                brain.walker.legs.stay(Vec3.atBottomCenterOf(brain.bot.blockPosition()));
                return State.BUSY;
            }
            return brain.walker.go(new Goals.At(portal), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
        }

        @Override
        public String toString() {
            return "go back through the portal";
        }
    }
}
