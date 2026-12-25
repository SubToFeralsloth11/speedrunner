package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** The steps of casting a portal, once there is a place for it. Each looks at what is already there, so it can go on after a break. */
final class Casting {
    /** So often it may fail before it looks for another place. */
    private static final int TRIES = 4;

    private Casting() {}

    /** Works from the one spot everything can be reached from. */
    private abstract static class AtSite extends Activity {
        final PortalSite site;

        AtSite(Brain brain, PortalSite site) {
            super(brain);
            this.site = site;
        }

        @Override
        int limit() {
            return 3000;
        }

        @Override
        final State tick() {
            Vec3 spot = Vec3.atBottomCenterOf(site.stand);
            if (brain.bot.position().distanceTo(spot) > 0.9) {
                if (brain.walker.go(new Goals.At(site.stand), true, brain.memory()) != Walker.Result.BLOCKED) return State.BUSY;
                if (!brain.bot.level().getBlockState(site.casts().getFirst().block()).is(Blocks.OBSIDIAN)) {
                    // Nothing is cast yet, so another place is just as good.
                    brain.skip(site.stand);
                    brain.portal(null);
                }
                return State.FAILED;
            }
            brain.walker.legs.stay(spot);
            return work(brain.bot.level(), brain.memory());
        }

        abstract State work(ServerLevel level, Memory memory);

        final State of(Hands.Result result) {
            return result == Hands.Result.FAILED ? State.FAILED : State.BUSY;
        }
    }

    /** Digs out the room and the shape of the frame, and closes holes in the wall behind it. */
    static final class Dig extends AtSite {
        Dig(Brain brain, PortalSite site) {
            super(brain, site);
        }

        /** The first thing that is not right yet, or null. */
        static BlockPos next(Brain brain, PortalSite site) {
            ServerLevel level = brain.bot.level();
            for (BlockPos pos : site.room()) {
                if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty() && !level.getBlockState(pos).is(Blocks.OBSIDIAN)) return pos;
            }
            for (PortalSite.Cast cast : site.casts()) {
                BlockPos wall = site.wallBehind(cast.block());
                if (level.getBlockState(wall).getCollisionShape(level, wall).isEmpty()) return wall;
            }
            return null;
        }

        @Override
        State work(ServerLevel level, Memory memory) {
            BlockPos next = next(brain, site);
            if (next == null) return State.DONE;
            if (level.getBlockState(next).getCollisionShape(level, next).isEmpty()) return of(brain.hands.place(next, Hands::isSpare, memory));
            return of(brain.hands.dig(next, memory));
        }

        @Override
        void failed() {
            brain.portal(null);
        }

        @Override
        public String toString() {
            return "dig out a portal";
        }
    }

    /** Puts the water next to one frame block and pours the lava, which turns into obsidian on the spot. */
    static final class Pour extends AtSite {
        private final PortalSite.Cast cast;
        private boolean poured;
        private int dry;
        private String why = "too far away";

        Pour(Brain brain, PortalSite site, PortalSite.Cast cast) {
            super(brain, site);
            this.cast = cast;
        }

        @Override
        int limit() {
            return 700;
        }

        @Override
        State work(ServerLevel level, Memory memory) {
            if (level.getBlockState(cast.block()).is(Blocks.OBSIDIAN)) return State.DONE;
            if (poured) return ticks() > limit() - 20 ? State.FAILED : State.BUSY;
            if (!level.getFluidState(cast.water()).is(FluidTags.WATER) || !level.getFluidState(cast.water()).isSource()) {
                BlockPos other = water(level, site);
                why = other != null ? "cannot scoop up " + other.toShortString() : "cannot pour water at " + cast.water().toShortString();
                if (other != null) return of(brain.hands.scoop(other));
                return of(brain.hands.pour(site.wallBehind(cast.water()), site.ahead.getOpposite(), Want.WATER_BUCKET.matches));
            }
            // Lava next to no water would run into the room.
            if (!touchesWater(level, cast.block())) {
                if (++dry <= 100) return State.BUSY;
                why = "no water reaches it";
                return State.FAILED;
            }
            why = "cannot pour lava";
            Hands.Result result = brain.hands.pour(site.wallBehind(cast.block()), site.ahead.getOpposite(), Want.LAVA_BUCKET.matches);
            poured = brain.count(Want.LAVA_BUCKET) == 0;
            return of(result);
        }

        @Override
        void failed() {
            brain.note("  " + why + ", standing at " + brain.bot.position());
            if (++site.failures < TRIES) return;
            brain.skip(site.stand);
            brain.portal(null);
        }

        private static boolean touchesWater(ServerLevel level, BlockPos pos) {
            for (Direction side : Direction.values()) {
                if (side != Direction.DOWN && level.getFluidState(pos.relative(side)).is(FluidTags.WATER)) return true;
            }
            return false;
        }

        @Override
        public String toString() {
            return "cast obsidian at " + cast.block().toShortString();
        }
    }

    /** Where its water is now, or null. */
    static BlockPos water(ServerLevel level, PortalSite site) {
        for (PortalSite.Cast cast : site.casts()) {
            if (level.getFluidState(cast.water()).is(FluidTags.WATER) && level.getFluidState(cast.water()).isSource()) return cast.water();
        }
        return null;
    }

    /** Takes the water back, or it runs out of the room, and turns the lava to stone that is still needed. */
    static final class TakeWater extends AtSite {
        TakeWater(Brain brain, PortalSite site) {
            super(brain, site);
        }

        @Override
        State work(ServerLevel level, Memory memory) {
            BlockPos water = water(level, site);
            return water == null ? State.DONE : of(brain.hands.scoop(water));
        }

        @Override
        public String toString() {
            return "take the water back";
        }
    }

    /** Takes the water back, lights the portal, and steps in. */
    static final class Enter extends AtSite {
        private int nextTry;

        Enter(Brain brain, PortalSite site) {
            super(brain, site);
        }

        @Override
        State work(ServerLevel level, Memory memory) {
            BlockPos water = water(level, site);
            if (water != null) return of(brain.hands.scoop(water));
            for (BlockPos pos : site.inside()) {
                if (level.getBlockState(pos).is(Blocks.NETHER_PORTAL)) return State.DONE;
                if (!level.getFluidState(pos).isEmpty()) return State.BUSY; // it is still running out
            }
            if (!brain.hands.select(Want.FLINT_AND_STEEL.matches)) return State.FAILED;
            if (ticks() < nextTry) return State.BUSY;
            Hands.Result result = brain.hands.interact(site.threshold());
            if (result == Hands.Result.DONE) nextTry = ticks() + 10; // it lights up right away, or not at all
            return of(result);
        }

        @Override
        void failed() {
            ServerLevel level = brain.bot.level();
            StringBuilder state = new StringBuilder("  NOT LIT: holds " + brain.bot.getMainHandItem() + ", from " + brain.bot.position() + ", aims " + brain.hands.crosshair().getBlockPos().toShortString() + " " + brain.hands.crosshair().getDirection()
                + ", threshold " + site.threshold().toShortString() + ", inside");
            for (BlockPos pos : site.inside()) state.append(' ').append(pos.toShortString()).append('=').append(level.getBlockState(pos).getBlock().getDescriptionId());
            state.append(", frame");
            for (PortalSite.Cast cast : site.casts()) if (!level.getBlockState(cast.block()).is(Blocks.OBSIDIAN)) state.append(' ').append(cast.block().toShortString()).append('=').append(level.getBlockState(cast.block()).getBlock().getDescriptionId());
            brain.note(state.toString());
        }

        @Override
        public String toString() {
            return "light the portal";
        }
    }

    /** Walks into a lit portal and waits there. */
    static final class StepIn extends Activity {
        private final PortalSite site;

        StepIn(Brain brain, PortalSite site) {
            super(brain);
            this.site = site;
        }

        @Override
        int limit() {
            return 1200;
        }

        @Override
        State tick() {
            BotPlayer bot = brain.bot;
            // Just come out of it, it has to leave it for a moment before it works again.
            if (bot.isOnPortalCooldown()) return brain.walker.go(new Goals.At(site.stand), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            Vec3 inside = Vec3.atBottomCenterOf(site.inside().getFirst()), way = inside.subtract(bot.position()).multiply(1, 0, 1);
            if (way.length() > 4) return brain.walker.go(new Goals.At(site.stand), true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            brain.hands.lookAt(inside.add(0, 1.4, 0).add(Vec3.atLowerCornerOf(site.ahead.getUnitVec3i())), 6);
            if (way.length() > 0.25) brain.walker.legs.stepOff(way.normalize());
            return State.BUSY; // it is over once it is somewhere else
        }

        @Override
        public String toString() {
            return "step into the portal";
        }
    }
}
