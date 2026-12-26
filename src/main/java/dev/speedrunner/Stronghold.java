package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.core.Direction;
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

    /** The middle of the frame once every part that it knows has an eye, or null. From below it does not see that it is open. */
    static BlockPos opened(Brain brain) {
        Memory memory = brain.memory();
        BlockPos frame = memory.findLandmark(brain.bot.blockPosition(), block -> block == Blocks.END_PORTAL_FRAME, pos -> false);
        if (frame == null) return null;
        int parts = 0, x = 0, z = 0;
        for (BlockPos pos : BlockPos.betweenClosed(frame.offset(-4, 0, -4), frame.offset(4, 0, 4))) {
            BlockState state = Cells.state(memory.cell(pos.getX(), pos.getY(), pos.getZ()));
            if (!state.is(Blocks.END_PORTAL_FRAME)) continue;
            if (!hasEye(memory, pos)) return null;
            parts++;
            x += pos.getX();
            z += pos.getZ();
        }
        return parts < 12 ? null : new BlockPos(Math.round(x / 12f), frame.getY(), Math.round(z / 12f));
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
        private static final double CLOSE = 3, ON_THE_FRAME = -0.2;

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
            // From next to the frame it has to get on top of that first.
            if (way.y > ON_THE_FRAME) return brain.walker.go(new Goals.Near(portal.above(), 2.4), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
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
        private static final int WAIT = 110, OUTSIDE = 30;

        private final BlockPos portal;
        private int waited, outUntil;
        private boolean otherSide;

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
            boolean within = brain.bot.level().getBlockState(brain.bot.blockPosition()).is(Blocks.NETHER_PORTAL);
            waited = within ? waited + 1 : waited;
            if (waited > WAIT) {
                // Just out of it, a portal only works again after stepping outside.
                waited = -1;
                outUntil = ticks() + OUTSIDE;
            }
            if (ticks() < outUntil) return brain.walker.go(new Goals.Away(Vec3.atBottomCenterOf(portal), 3), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            if (within) {
                brain.walker.legs.stay(Vec3.atBottomCenterOf(brain.bot.blockPosition()));
                return State.BUSY;
            }
            BlockPos here = brain.bot.blockPosition();
            if (!portal.closerThan(here, 14)) return go(new Goals.Near(portal, 8));
            var level = brain.bot.level();
            BlockPos bottom = portal;
            while (level.getBlockState(bottom.below()).is(Blocks.NETHER_PORTAL)) bottom = bottom.below();
            if (!level.getBlockState(bottom).is(Blocks.NETHER_PORTAL)) return State.FAILED;
            // From the front, because close to it may also be behind a wall.
            Direction out = level.getBlockState(bottom).getValue(NetherPortalBlock.AXIS) == Direction.Axis.X ? Direction.SOUTH : Direction.EAST;
            BlockPos one = bottom.relative(out), other = bottom.relative(out.getOpposite());
            BlockPos front = one.distSqr(here) <= other.distSqr(here) != otherSide ? one : other;
            Vec3 way = Vec3.atBottomCenterOf(bottom).subtract(brain.bot.position());
            if (way.horizontalDistance() < 1.6 && Math.abs(way.y) < 1.3 && (here.equals(front) || here.equals(front.above()) || here.equals(front.below()))) {
                // The last step it has to take by itself: no route leads into a portal.
                brain.hands.lookAt(Vec3.atCenterOf(bottom), 5);
                brain.walker.legs.stepOff(way.multiply(1, 0, 1).normalize());
                if (way.y > 0.5) brain.walker.legs.alsoJump();
                return State.BUSY;
            }
            State state = go(new Goals.At(front));
            if (state != State.FAILED || otherSide) return state;
            otherSide = true;
            return State.BUSY;
        }

        private State go(Route.Goal goal) {
            return brain.walker.go(goal, true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
        }

        @Override
        public String toString() {
            return "go back through the portal";
        }
    }
}
