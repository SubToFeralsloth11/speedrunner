package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractCraftingMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** The things the bot knows how to do. */
final class Activities {
    private Activities() {}

    /** Digs one remembered block. What falls out is picked up separately. */
    static final class Mine extends Activity {
        /** To get there, digging all the way. */
        private static final int TICKS_PER_BLOCK = 30;

        private final BlockPos pos;

        private int swimming;

        private final int limit;

        Mine(Brain brain, BlockPos pos) {
            super(brain);
            this.pos = pos;
            limit = 1200 + pos.distManhattan(brain.bot.blockPosition()) * TICKS_PER_BLOCK;
        }

        @Override
        int limit() {
            return limit;
        }

        @Override
        State tick() {
            Memory memory = brain.memory();
            byte kind = memory.kind(pos.getX(), pos.getY(), pos.getZ());
            // A thin layer of snow does not get in the way, but it is there.
            boolean snow = Cells.state(memory.cell(pos.getX(), pos.getY(), pos.getZ())).is(Blocks.SNOW);
            if ((kind == Cells.OPEN || kind == Cells.WATER) && !snow) return State.DONE;
            return switch (brain.walker.go(new Goals.Reach(pos), true, memory)) {
                case MOVING -> State.BUSY;
                case BLOCKED -> State.FAILED;
                // Digging while swimming takes forever.
                case ARRIVED -> brain.bot.isInWater() && ++swimming > 40 ? State.FAILED : switch (brain.hands.dig(pos, memory)) {
                    case WORKING -> State.BUSY;
                    case DONE -> State.DONE;
                    case FAILED -> State.FAILED;
                };
            };
        }

        @Override
        void failed() {
            brain.skipAround(pos);
        }

        @Override
        public String toString() {
            return "mine " + pos.toShortString();
        }
    }

    /** Walks over a dropped item it has seen. */
    static final class PickUp extends Activity {
        private final Memory.Sighting item;

        PickUp(Brain brain, Memory.Sighting item) {
            super(brain);
            this.item = item;
        }

        @Override
        int limit() {
            return Hands.isSpare(item.item()) ? 120 : 300;
        }

        @Override
        State tick() {
            Memory.Sighting now = brain.memory().creatures().get(item.id());
            if (now == null) return State.DONE;
            // It often has it before it could see it go, and would wait for something that is in its pocket.
            if (now.pos().distanceTo(brain.bot.position()) < 2 && brain.bot.level().getEntity(item.id()) == null) return State.DONE;
            return switch (brain.walker.go(new Goals.Near(BlockPos.containing(now.pos()), 1.1), true, brain.memory())) {
                case MOVING -> State.BUSY;
                case BLOCKED -> State.FAILED;
                case ARRIVED -> {
                    Vec3 way = now.pos().subtract(brain.bot.position()).multiply(1, 0, 1);
                    boolean above = now.pos().y > brain.bot.getY() + 0.9;
                    if (way.length() > 0.3 || above) brain.walker.legs.push(way.length() > 0.3 ? way.normalize() : Vec3.ZERO, false, above);
                    brain.hands.lookAt(now.pos(), 6);
                    yield State.BUSY;
                }
            };
        }

        @Override
        void end() {
            // Something picked up is gone, also when it did not see that happen.
            if (brain.bot.level().getEntity(item.id()) == null && item.pos().distanceTo(brain.bot.position()) < 3) brain.memory().creatures().remove(item.id());
        }

        @Override
        void failed() {
            Entity there = brain.bot.level().getEntity(item.id());
            brain.note("  not picked up: " + (there == null ? "it is gone" : "it lies at " + there.position() + ", " + there.distanceTo(brain.bot) + " away, free slot " + brain.bot.getInventory().getFreeSlot()));
            // Something worth having gets a second try, from where it stands then.
            if (Hands.isSpare(item.item()) || !brain.missed(item.id())) brain.ignore(item.id());
        }

        @Override
        public String toString() {
            return "pick up " + item.name();
        }
    }

    /** Goes after a creature and kills it. */
    static final class Hunt extends Activity {
        private static final int SEARCH_TICKS = 30, DROP_TICKS = 26, MOST_LIGHTING = 100;
        private static final double LIGHT_REACH = 3.5, LEAVE_ALONE = 5.5;

        private final UUID id;
        private final String name;
        private int searching, waited, lighting;
        private Vec3 body;

        Hunt(Brain brain, Memory.Sighting prey) {
            super(brain);
            id = prey.id();
            name = prey.name();
        }

        @Override
        int limit() {
            return 900;
        }

        @Override
        State tick() {
            if (body != null) {
                // What it drops only appears once the body is gone.
                brain.hands.lookAt(body, 5);
                return ++waited > DROP_TICKS ? State.DONE : State.BUSY;
            }
            Memory.Sighting last = brain.memory().creatures().get(id);
            if (last == null) {
                brain.lookAround(); // it got away
                return State.DONE;
            }
            Entity entity = brain.visible(last);
            if (entity instanceof LivingEntity prey && !prey.isAlive()) {
                brain.memory().creatures().remove(id);
                body = prey.position();
                return State.BUSY;
            }
            if (entity instanceof Animal prey && setOnFire(prey)) return State.BUSY;
            if (entity instanceof LivingEntity prey && brain.fighter.fight(prey)) return State.BUSY;
            boolean hovers = last.type() == EntityTypes.BLAZE;
            if (hovers) brain.walker.withoutBridges();
            return switch (brain.walker.go(new Goals.Near(BlockPos.containing(last.pos()), hovers ? 3.2 : 2), true, brain.memory())) {
                case MOVING -> State.BUSY;
                case BLOCKED -> State.FAILED;
                case ARRIVED -> {
                    // It should be right here. Looking at the spot settles it.
                    brain.hands.lookAt(last.pos().add(0, 0.5, 0), 4);
                    yield ++searching > SEARCH_TICKS ? State.FAILED : State.BUSY;
                }
            };
        }

        /** An animal that burns when it dies drops its meat cooked. */
        private boolean setOnFire(Animal prey) {
            var level = brain.bot.level();
            BlockPos feet = prey.blockPosition(), ground = feet.below();
            double away = prey.distanceTo(brain.bot);
            if (lighting > MOST_LIGHTING || prey.isOnFire() || prey.isInWaterOrRain() || away > LEAVE_ALONE || Math.abs(prey.getY() - brain.bot.getY()) > 2.5 || !brain.hands.select(Want.FLINT_AND_STEEL.matches)) return false;
            if (away > LIGHT_REACH || !prey.onGround() || feet.equals(brain.bot.blockPosition()) || !level.getBlockState(feet).isAir() || !level.getBlockState(ground).isFaceSturdy(level, ground, Direction.UP)) {
                // Until it burns it does not get hit, or it would die with raw meat.
                lighting++;
                Vec3 way = prey.position().subtract(brain.bot.position()).multiply(1, 0, 1).normalize();
                brain.walker.legs.push(away > LIGHT_REACH - 0.5 ? way : away < 1.5 ? way.scale(-1) : Vec3.ZERO, away > LIGHT_REACH, false);
                brain.hands.lookAt(Vec3.atCenterOf(ground).add(0, 0.5, 0), 2);
                return true;
            }
            lighting++;
            brain.walker.legs.stay(brain.bot.position());
            brain.hands.interact(ground, Vec3.atCenterOf(ground).add(0, 0.5, 0));
            return true;
        }

        @Override
        void failed() {
            brain.ignore(id);
        }

        @Override
        public String toString() {
            return "hunt " + name;
        }
    }

    /** Stands still and eats. */
    static final class Eat extends Activity {
        private int start = -1;

        Eat(Brain brain) {
            super(brain);
        }

        @Override
        int limit() {
            return 60;
        }

        @Override
        State tick() {
            if (start >= 0 && !brain.hands.isUsing()) return State.DONE;
            ItemStack best = brain.bestFood();
            if (best == null || !brain.hands.select(stack -> stack == best)) return State.FAILED;
            brain.hands.holdUse();
            if (start < 0 && brain.hands.isUsing()) start = ticks();
            return State.BUSY;
        }

        @Override
        void end() {
            brain.bot.stopUsingItem();
        }

        @Override
        public String toString() {
            return "eat";
        }
    }

    /** Runs in one direction to see new places, over the ground or at a certain depth. */
    static final class Explore extends Activity {
        private static final int DISTANCE = 48, SEA_LEVEL = 62, MOUNTAIN = 24;
        private static final double REACH = 8;

        private final Integer height;
        private final boolean dig, climbs;
        private Route.Goal goal;

        /** Without a height it stays on the surface. */
        Explore(Brain brain, Integer height, boolean dig) {
            super(brain);
            this.height = height;
            this.dig = dig;
            climbs = height != null && height > brain.bot.getBlockY() + 20;
        }

        @Override
        int limit() {
            return climbs ? 5000 : height != null ? 3200 : dig ? 1200 : 500; // digging takes a while
        }

        @Override
        State tick() {
            if (goal == null) goal = choose();
            return switch (brain.walker.go(goal, dig, brain.memory())) {
                case MOVING -> State.BUSY;
                case ARRIVED -> State.DONE;
                case BLOCKED -> State.FAILED;
            };
        }

        /** Ground it has not been on, preferring to keep going roughly the same way. */
        private Route.Goal choose() {
            BotPlayer bot = brain.bot;
            Memory memory = brain.memory();
            Vec3 best = null;
            double bestScore = Double.MAX_VALUE;
            BlockPos landmark = brain.landmark();
            if (landmark != null) brain.heading = Math.toDegrees(Math.atan2(bot.getX() - landmark.getX(), landmark.getZ() - bot.getZ()));
            for (int i = 0; i < 16; i++) {
                double yaw = i * 22.5 + brain.random.nextDouble() * 20;
                Vec3 way = Vec3.directionFromRotation(0, (float) yaw);
                double score = Math.abs(Mth.wrapDegrees(yaw - brain.heading)) / 45 + brain.random.nextDouble() * 2;
                if (brain.headingBlocked) score = brain.random.nextDouble() * 2 + (Math.abs(Mth.wrapDegrees(yaw - brain.heading)) < 40 ? 6 : 0);
                for (int far = 8; far <= DISTANCE; far += 8) {
                    if (memory.kind(Mth.floor(bot.getX() + way.x * far), SEA_LEVEL, Mth.floor(bot.getZ() + way.z * far)) == Cells.WATER) score += 1.5;
                    score += Math.min(6, memory.visits(Mth.floor(bot.getX() + way.x * far), Mth.floor(bot.getZ() + way.z * far)) / 40.0);
                }
                if (score >= bestScore) continue;
                bestScore = score;
                best = way;
            }
            brain.heading = Math.toDegrees(Math.atan2(-best.x, best.z));
            brain.headingBlocked = false;
            double distance = landmark == null ? DISTANCE : Math.clamp(Vec3.atCenterOf(landmark).subtract(bot.position()).horizontalDistance(), REACH + 4, DISTANCE);
            BlockPos far = BlockPos.containing(bot.position().add(best.scale(distance)));
            return height == null ? new Goals.Towards(far.getX(), far.getZ(), brain.surfaceHeight() + MOUNTAIN, REACH) : new Goals.Level(far.getX(), far.getZ(), height, REACH);
        }

        @Override
        void failed() {
            brain.headingBlocked = true;
        }

        @Override
        public String toString() {
            return height == null ? "explore" : "explore at height " + height;
        }
    }

    /** Goes to a goal. */
    static class Go extends Activity {
        private final Route.Goal goal;
        private final boolean dig;
        private final int limit;
        private final BlockPos giveUpOn;

        Go(Brain brain, Route.Goal goal, boolean dig, int limit) {
            this(brain, goal, dig, limit, null);
        }

        /** When it cannot get there, it leaves the last place alone for a while. */
        Go(Brain brain, Route.Goal goal, boolean dig, int limit, BlockPos giveUpOn) {
            super(brain);
            this.giveUpOn = giveUpOn;
            this.goal = goal;
            this.dig = dig;
            this.limit = limit;
        }

        @Override
        int limit() {
            return limit;
        }

        @Override
        State tick() {
            return switch (brain.walker.go(goal, dig, brain.memory())) {
                case MOVING -> State.BUSY;
                case ARRIVED -> State.DONE;
                case BLOCKED -> State.FAILED;
            };
        }

        @Override
        void failed() {
            if (giveUpOn != null) brain.skip(giveUpOn);
        }

        @Override
        public String toString() {
            return "go to " + goal;
        }
    }

    /** Goes somewhere to see what is there, and does not come back to it soon. */
    static final class LookInto extends Activity {
        private final BlockPos pos;

        LookInto(Brain brain, BlockPos pos) {
            super(brain);
            this.pos = pos;
        }

        @Override
        int limit() {
            return 1600;
        }

        @Override
        State tick() {
            return switch (brain.walker.go(new Goals.Near(pos, 5), true, brain.memory())) {
                case MOVING -> State.BUSY;
                case ARRIVED -> {
                    brain.skip(pos);
                    brain.lookAround();
                    yield State.DONE;
                }
                case BLOCKED -> State.FAILED;
            };
        }

        @Override
        void failed() {
            brain.skip(pos);
        }

        @Override
        public String toString() {
            return "look into " + pos.toShortString();
        }
    }

    /** Keeps looking round for a while, until there is something to do. */
    static final class Watch extends Activity {
        private final int time;

        Watch(Brain brain, int time) {
            super(brain);
            this.time = time;
        }

        @Override
        State tick() {
            if (ticks() == 1) brain.lookAround();
            return ticks() > time ? State.DONE : State.BUSY;
        }

        @Override
        public String toString() {
            return "watch";
        }
    }

    /** Waits for its health to come back. */
    static final class Rest extends Activity {
        private static final float RESTED = 17;
        private static final int CLOSE_IN_TICKS = 160;

        Rest(Brain brain) {
            super(brain);
        }

        @Override
        int limit() {
            return Integer.MAX_VALUE;
        }

        @Override
        State tick() {
            // Nowhere in the Nether is safe for that long.
            if (brain.memory().perilous() && ticks() < CLOSE_IN_TICKS && brain.closeIn(brain.memory(), brain.bot.position())) return State.BUSY;
            if (ticks() == 1) brain.lookAround();
            return brain.bot.getHealth() >= RESTED || brain.bot.getFoodData().getFoodLevel() < 18 ? State.DONE : State.BUSY;
        }

        @Override
        public String toString() {
            return "rest";
        }
    }

    /** Straight to a place far away that it knows, also through water. Something in the way it goes around. */
    static final class Travel extends Activity {
        private static final int LEG = 56, TOP = 24;

        private final Route.Goal goal;
        private final BlockPos place;
        private final boolean digs;

        Travel(Brain brain, BlockPos place) {
            super(brain);
            Vec3 way = Vec3.atCenterOf(place).subtract(brain.bot.position()).multiply(1, 0, 1);
            double far = Math.min(LEG, way.length());
            int failures = brain.failures();
            // Every time it does not work a little more to the side, once left and once right.
            if (failures > 0) way = way.yRot((float) Math.toRadians((failures % 2 == 0 ? 1 : -1) * Math.min(100, 25 * ((failures + 1) / 2))));
            BlockPos leg = BlockPos.containing(brain.bot.position().add(way.normalize().scale(far)));
            digs = failures > 1;
            // With digging it would end up in a tunnel, so then it has to stay near the surface.
            goal = digs ? new Goals.Level(leg.getX(), leg.getZ(), Math.max(63, brain.bot.getBlockY()), 8) : new Goals.Towards(leg.getX(), leg.getZ(), brain.surfaceHeight() + TOP, 8);
            this.place = place;
        }

        @Override
        int limit() {
            return 700;
        }

        @Override
        State tick() {
            return switch (brain.walker.go(goal, digs, brain.memory())) {
                case MOVING -> State.BUSY;
                case ARRIVED -> State.DONE;
                case BLOCKED -> State.FAILED;
            };
        }

        @Override
        public String toString() {
            return "travel to " + place.toShortString();
        }
    }

    /** Cuts a face into a pumpkin with shears. */
    static final class Carve extends Activity {
        private final BlockPos pumpkin;

        Carve(Brain brain, BlockPos pumpkin) {
            super(brain);
            this.pumpkin = pumpkin;
        }

        @Override
        int limit() {
            return 2400;
        }

        @Override
        State tick() {
            return switch (brain.walker.go(new Goals.Reach(pumpkin), true, brain.memory())) {
                case MOVING -> State.BUSY;
                case BLOCKED -> State.FAILED;
                case ARRIVED -> {
                    if (!brain.hands.select(Want.SHEARS.matches) || brain.hands.interact(pumpkin) == Hands.Result.FAILED) yield State.FAILED;
                    BlockState state = brain.bot.level().getBlockState(pumpkin);
                    brain.memory().remember(pumpkin.getX(), pumpkin.getY(), pumpkin.getZ(), state);
                    yield state.is(Blocks.PUMPKIN) ? State.BUSY : State.DONE;
                }
            };
        }

        @Override
        void failed() {
            brain.skip(pumpkin);
        }

        @Override
        public String toString() {
            return "carve the pumpkin at " + pumpkin.toShortString();
        }
    }

    /** Builds a pillar and steps off it. The landing itself is a reflex, which any long fall sets off. */
    static final class Clutch extends Activity {
        static final int HEIGHT = 12, BLOCKS = HEIGHT + 2;

        private final int before;
        private final BlockPos top;
        private boolean up;

        Clutch(Brain brain, int before) {
            super(brain);
            this.before = before;
            top = brain.bot.blockPosition().above(HEIGHT);
        }

        @Override
        int limit() {
            return 900;
        }

        @Override
        State tick() {
            if (brain.clutches() > before) return State.DONE;
            if (!up) {
                switch (brain.walker.go(new Goals.At(top), true, brain.memory())) {
                    case MOVING: return State.BUSY;
                    case BLOCKED: return State.FAILED;
                    default: up = true;
                }
            }
            if (brain.bot.getY() < top.getY() - 3) return State.FAILED;
            Vec3 way = Vec3.directionFromRotation(0, brain.bot.getYRot());
            brain.hands.lookAt(brain.bot.getEyePosition().add(way.scale(2)).add(0, -3, 0), 5);
            brain.walker.legs.stepOff(way);
            return State.BUSY;
        }

        @Override
        public String toString() {
            return "clutch";
        }
    }

    /** Fills a bucket from a source it has seen. */
    static final class Fill extends Activity {
        private final BlockPos pos;
        private static final int IN_THE_WAY = 12, TOO_LONG = 160;

        private final Want filled;
        private Vec3 shore;
        private int blocked, trying;

        Fill(Brain brain, BlockPos pos, Want filled) {
            super(brain);
            this.pos = pos;
            this.filled = filled;
        }

        @Override
        int limit() {
            return 2400;
        }

        @Override
        State tick() {
            if (ticks() > 1 && brain.count(filled) > 0) return State.DONE;
            return switch (brain.walker.go(new Goals.Shore(pos), true, brain.memory())) {
                case MOVING -> {
                    shore = null;
                    blocked = 0;
                    yield State.BUSY;
                }
                case BLOCKED -> State.FAILED;
                case ARRIVED -> {
                    if (blocked <= IN_THE_WAY && !brain.hands.select(Want.BUCKET.matches)) yield State.FAILED;
                    if (shore == null) shore = brain.bot.position();
                    brain.walker.legs.stay(shore); // a current may push it, even into lava
                    Vec3 eye = brain.bot.getEyePosition(), point = nearestSource(eye);
                    if (++trying > TOO_LONG) yield State.FAILED;
                    brain.hands.lookAt(point, 1);
                    Vec3 end = eye.add(brain.bot.getViewVector(1).scale(Hands.REACH));
                    BlockHitResult hit = brain.bot.level().clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, brain.bot));
                    if (hit.getType() != HitResult.Type.MISS) {
                        if (!brain.bot.level().getFluidState(hit.getBlockPos()).isEmpty()) brain.hands.use();
                        else if (hit.getBlockPos().equals(pos)) yield State.FAILED; // it has turned to stone
                        else if (++blocked > IN_THE_WAY) {
                            // Something is in the way. Above the pool it can be dug away, and beside it that would let it out.
                            if (hit.getBlockPos().getY() <= pos.getY()) yield State.FAILED;
                            if (brain.hands.dig(hit.getBlockPos().immutable(), brain.memory()) == Hands.Result.FAILED) yield State.FAILED;
                        }
                    }
                    yield State.BUSY;
                }
            };
        }

        /** Any source of the pool will do, so it takes the one it can see best. */
        private Vec3 nearestSource(Vec3 eye) {
            var level = brain.bot.level();
            var fluid = level.getFluidState(pos).getType();
            Vec3 best = Vec3.atCenterOf(pos).add(0, 0.35, 0);
            double bestDistance = Double.MAX_VALUE;
            for (BlockPos next : BlockPos.betweenClosed(BlockPos.containing(eye).offset(-4, -4, -4), BlockPos.containing(eye).offset(4, 1, 4))) {
                if (!level.getFluidState(next).isSource() || level.getFluidState(next).getType() != fluid) continue;
                Vec3 middle = Vec3.atCenterOf(next).add(0, 0.2, 0);
                double distance = middle.distanceTo(eye);
                if (distance >= bestDistance || distance > Hands.REACH - 0.3) continue;
                BlockHitResult hit = level.clip(new ClipContext(eye, middle, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, brain.bot));
                if (hit.getType() == HitResult.Type.MISS || level.getFluidState(hit.getBlockPos()).getType() != fluid) continue;
                best = middle;
                bestDistance = distance;
            }
            return best;
        }

        @Override
        void failed() {
            brain.skip(pos);
            brain.memory().forgetWater(pos);
        }

        @Override
        public String toString() {
            return "fill bucket at " + pos.toShortString();
        }
    }

    /** Opens a table or furnace, placing one first if none is close, and works in its window one click at a time. */
    abstract static class Workshop extends Activity {
        private static final int CLICK_INTERVAL = 2;
        private static final int CLOSE = 24, HIDES = 20;
        /** A new table is quicker than going back farther than this. */
        static final int TABLE_CLOSE = 8;

        private final Block block;
        private final Want item;
        private BlockPos spot;
        private boolean placed;
        private Vec3 cramped;
        private Route.Goal land;
        /** Where to stand to click it, once it did not work from anywhere in reach. */
        private BlockPos side;
        private int sides;
        private int nextClick;

        Workshop(Brain brain, Block block, Want item) {
            super(brain);
            this.block = block;
            this.item = item;
        }

        abstract boolean isOpen(AbstractContainerMenu menu);

        /** Whether something here would be in front of what it still needs. */
        boolean hides(BlockPos pos) {
            return false;
        }

        /** Says whether the window is open. */
        final State open() {
            AbstractContainerMenu menu = brain.bot.containerMenu;
            if (isOpen(menu)) return State.DONE;
            Memory memory = brain.memory();
            if (spot == null || placed && !memory.remembers(spot, block)) {
                spot = memory.findLandmark(brain.bot.blockPosition(), b -> b == block, brain::isSkipped);
                placed = spot != null;
                if (spot == null || spot.distManhattan(brain.bot.blockPosition()) > (item == Want.TABLE ? TABLE_CLOSE : CLOSE)) {
                    spot = freeSpot(memory);
                    placed = false;
                }
                if (spot == null && cramped == null) {
                    cramped = brain.bot.position();
                    // Out at sea it heads for the land where it started.
                    BlockPos start = brain.bot.level().getRespawnData().pos();
                    if (brain.bot.isInWater() && brain.bot.level().dimension() == net.minecraft.world.level.Level.OVERWORLD) land = new Goals.Towards(start.getX(), start.getZ(), brain.surfaceHeight() + 24, 8);
                }
                if (spot == null) return brain.walker.go(land != null ? land : new Goals.Away(cramped, 4), true, memory) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            }
            if (!placed) {
                if (memory.kind(spot.getX(), spot.getY(), spot.getZ()) == Cells.SOLID && !memory.remembers(spot, block)) {
                    if (brain.hands.dig(spot, memory) == Hands.Result.FAILED) {
                        brain.skip(spot);
                        spot = null;
                    }
                    return State.BUSY;
                }
                Hands.Result result = brain.hands.place(spot, item.matches, memory);
                if (result == Hands.Result.DONE) placed = true;
                if (result == Hands.Result.FAILED) {
                    brain.skip(spot);
                    spot = null;
                }
                return State.BUSY;
            }
            switch (brain.walker.go(side == null ? new Goals.Reach(spot) : new Goals.At(side), true, memory)) {
                case MOVING: return State.BUSY;
                case BLOCKED:
                    if (side != null && tryAnotherSide(memory)) return State.BUSY;
                    brain.skip(spot);
                    return State.FAILED;
                default:
            }
            if (brain.hands.interact(spot) == Hands.Result.FAILED && !tryAnotherSide(memory)) {
                brain.skip(spot);
                return State.FAILED;
            }
            return State.BUSY;
        }

        /** Something is in front of it, like the next furnace. Goes to stand right next to it on a side that is free. */
        private boolean tryAnotherSide(Memory memory) {
            while (sides < 4) {
                BlockPos next = spot.relative(Direction.from2DDataValue(sides++));
                for (int down = 0; down <= 1; down++) {
                    BlockPos place = next.below(down);
                    if (Double.isNaN(Route.floor(memory, place.getX(), place.getY(), place.getZ()))) continue;
                    side = place;
                    return true;
                }
            }
            return false;
        }

        final BlockPos spot() {
            return spot;
        }

        /** Closes this one and goes to one it placed before. */
        final void moveTo(BlockPos other) {
            if (other.equals(spot)) return;
            brain.bot.doCloseContainer();
            side = brain.stoodAt(other); // from there it worked before
            sides = 0;
            spot = other;
            placed = true;
        }

        /** Closes this one and puts down the next. */
        final void placeAnother() {
            brain.bot.doCloseContainer();
            side = null;
            sides = 0;
            spot = freeSpot(brain.memory());
            placed = false;
        }

        /** Somewhere next to the bot with a floor. In a narrow tunnel it is a block in the wall, which is dug out first. */
        private BlockPos freeSpot(Memory memory) {
            BlockPos feet = BlockPos.containing(brain.bot.position().add(0, 0.2, 0));
            BlockPos best = null;
            double bestScore = Double.MAX_VALUE;
            Vec3 view = Vec3.directionFromRotation(0, brain.bot.getYRot());
            for (BlockPos pos : BlockPos.betweenClosed(feet.offset(-3, -1, -3), feet.offset(3, 1, 3))) {
                if (brain.isSkipped(pos.asLong())) continue;
                byte kind = memory.kind(pos.getX(), pos.getY(), pos.getZ()), floor = memory.kind(pos.getX(), pos.getY() - 1, pos.getZ());
                boolean open = (kind == Cells.OPEN || kind == Cells.WATER) && floor == Cells.SOLID && !Route.blocks(memory.kind(pos.getX(), pos.getY() + 1, pos.getZ()));
                boolean wall = kind == Cells.SOLID && pos.distManhattan(feet) <= 2 && pos.getY() >= feet.getY() && (pos.getX() != feet.getX() || pos.getZ() != feet.getZ())
                        && !Cells.isLandmark(Cells.state(memory.cell(pos.getX(), pos.getY(), pos.getZ()))) && !memory.isWet(pos);
                if (!open && !wall) continue;
                Vec3 way = Vec3.atCenterOf(pos).subtract(brain.bot.position()).multiply(1, 0, 1);
                if (open && (way.length() < 1.3 || !brain.hands.canPlace(pos))) continue;
                double score = Math.abs(way.length() - (wall ? 1 : 2)) - way.normalize().dot(view) + (wall ? 5 : 0) + (hides(pos) ? HIDES : 0);
                if (score < bestScore) {
                    bestScore = score;
                    best = pos.immutable();
                }
            }
            return best;
        }

        final boolean mayClick() {
            if (ticks() < nextClick) return false;
            nextClick = ticks() + CLICK_INTERVAL;
            return true;
        }

        final void click(int slot, int button, ContainerInput input) {
            brain.bot.containerMenu.clicked(slot, button, input, brain.bot);
        }

        @Override
        void end() {
            if (brain.bot.containerMenu != brain.bot.inventoryMenu) brain.bot.doCloseContainer();
            else brain.bot.inventoryMenu.removed(brain.bot); // interrupted halfway, things are still in its crafting squares
        }
    }

    /** Crafts by putting the ingredients in the grid, with the same clicks a player would use. */
    static final class Craft extends Workshop {
        private record Click(int slot, int button, ContainerInput input) {}

        private final Want result;
        private final int times;
        private Deque<Click> clicks;
        private int before;

        Craft(Brain brain, Want result, int times) {
            super(brain, Blocks.CRAFTING_TABLE, Want.TABLE);
            this.result = result;
            this.times = Math.min(times, 16);
        }

        @Override
        boolean isOpen(AbstractContainerMenu menu) {
            return result.needsTable() ? menu instanceof AbstractCraftingMenu && menu != brain.bot.inventoryMenu : menu == brain.bot.inventoryMenu;
        }

        @Override
        State tick() {
            if (!result.needsTable() && brain.bot.containerMenu != brain.bot.inventoryMenu) brain.bot.doCloseContainer();
            State open = open();
            if (open != State.DONE) return open;
            brain.walker.legs.stop();
            if (!mayClick()) return State.BUSY;
            if (clicks == null) {
                if (!brain.hands.makeRoom()) return State.FAILED;
                before = brain.count(result);
                clicks = plan((AbstractCraftingMenu) brain.bot.containerMenu, times);
                // With different kinds of wood it has to go one at a time.
                if (clicks == null) clicks = plan((AbstractCraftingMenu) brain.bot.containerMenu, 1);
                if (clicks == null) return State.FAILED;
            }
            Click click = clicks.poll();
            if (click == null) return brain.count(result) > before ? State.DONE : State.FAILED;
            click(click.slot, click.button, click.input);
            return State.BUSY;
        }

        private Deque<Click> plan(AbstractCraftingMenu menu, int times) {
            Map<Want, Deque<Integer>> cells = new HashMap<>();
            for (int row = 0; row < result.recipe.length; row++) {
                for (int column = 0; column < result.recipe[row].length(); column++) {
                    char letter = result.recipe[row].charAt(column);
                    if (letter == ' ') continue;
                    int slot = menu.getInputGridSlots().get(row * menu.getGridWidth() + column).index;
                    for (int i = 0; i < times; i++) cells.computeIfAbsent(Want.ingredient(letter), key -> new ArrayDeque<>()).add(slot);
                }
            }
            Deque<Click> plan = new ArrayDeque<>();
            for (Map.Entry<Want, Deque<Integer>> entry : cells.entrySet()) {
                Deque<Integer> targets = entry.getValue();
                ItemStack kind = null;
                for (Slot slot : menu.slots) {
                    if (targets.isEmpty()) break;
                    ItemStack stack = slot.getItem();
                    if (slot.container != brain.bot.getInventory() || !entry.getKey().matches.test(stack)) continue;
                    // Different kinds of planks do not stack in one cell.
                    if (times > 1 && kind != null && !ItemStack.isSameItem(kind, stack)) continue;
                    kind = stack;
                    plan.add(new Click(slot.index, 0, ContainerInput.PICKUP));
                    for (int left = stack.getCount(); left > 0 && !targets.isEmpty(); left--) plan.add(new Click(targets.poll(), 1, ContainerInput.PICKUP));
                    plan.add(new Click(slot.index, 0, ContainerInput.PICKUP));
                }
                if (!targets.isEmpty()) return null;
            }
            plan.add(new Click(menu.getResultSlot().index, 0, ContainerInput.QUICK_MOVE));
            return plan;
        }

        @Override
        void end() {
            // An unfinished recipe goes back into the inventory.
            if (clicks != null && !clicks.isEmpty() && result.needsTable()) brain.bot.doCloseContainer();
            if (brain.bot.containerMenu == brain.bot.inventoryMenu) {
                for (Slot slot : brain.bot.inventoryMenu.getInputGridSlots()) if (slot.hasItem()) click(slot.index, 0, ContainerInput.QUICK_MOVE);
            }
            super.end();
        }

        @Override
        public String toString() {
            return "craft " + result + (times > 1 ? " x" + times : "");
        }
    }

    /** Breaks a furnace that it cannot open because something is in front of it. Everything in it drops out. */
    static final class BreakFurnace extends Activity {
        private final BlockPos furnace;
        private boolean closer;

        BreakFurnace(Brain brain, BlockPos furnace) {
            super(brain);
            this.furnace = furnace;
        }

        @Override
        int limit() {
            return 600;
        }

        @Override
        State tick() {
            if (brain.bot.blockPosition().closerThan(furnace, 5) && !brain.bot.level().getBlockState(furnace).is(Blocks.FURNACE)) {
                brain.emptied(furnace);
                return State.DONE;
            }
            BlockPos stood = brain.stoodAt(furnace);
            Walker.Result there = brain.walker.go(!closer && stood != null ? new Goals.At(stood) : new Goals.Reach(furnace), true, brain.memory());
            if (there == Walker.Result.BLOCKED) return State.FAILED;
            if (there == Walker.Result.ARRIVED && brain.hands.dig(furnace, brain.memory()) == Hands.Result.FAILED) {
                if (closer) return State.FAILED;
                closer = true;
            }
            return State.BUSY;
        }

        @Override
        void failed() {
            brain.emptied(furnace); // it cannot be had
        }

        @Override
        public String toString() {
            return "break the furnace at " + furnace.toShortString();
        }
    }

    /** Shares the ore out over a few furnaces, and collects it when it is done. */
    static final class Smelt extends Workshop {
        private static final int ITEM_TICKS = 200, MOST_FURNACES = 3;

        private final Predicate<ItemStack> raw;
        private final int count;
        private final List<BlockPos> furnaces = new ArrayList<>();
        private int wanted;
        private int emptied;
        private int loaded;
        /** How many more may go in, however many it has. */
        private int more = Integer.MAX_VALUE;

        Smelt(Brain brain, Predicate<ItemStack> raw, int count) {
            super(brain, Blocks.FURNACE, Want.FURNACE);
            this.raw = raw;
            this.count = count;
        }

        static Smelt atMost(Brain brain, Predicate<ItemStack> raw, int count) {
            Smelt smelt = new Smelt(brain, raw, count);
            smelt.more = count;
            return smelt;
        }

        /** Goes back to furnaces it had to leave, and takes out what is in them. */
        static Smelt again(Brain brain, List<BlockPos> left) {
            Smelt smelt = new Smelt(brain, Want.RAW_IRON.matches, 8 * left.size());
            smelt.furnaces.addAll(left);
            smelt.wanted = left.size();
            smelt.moveTo(left.getFirst());
            return smelt;
        }

        /** How many furnaces pay off for this many items. */
        static int furnacesFor(int items) {
            return Mth.clamp((items + 1) / 3, 1, MOST_FURNACES);
        }

        @Override
        int limit() {
            return 900 + count * ITEM_TICKS;
        }

        @Override
        boolean isOpen(AbstractContainerMenu menu) {
            return menu instanceof AbstractFurnaceMenu;
        }

        @Override
        State tick() {
            if (wanted == 0) wanted = Math.min(furnacesFor(Math.min(more, brain.hands.count(raw))), Math.max(1, brain.count(Want.FURNACE)));
            State open = open();
            if (open != State.DONE) return open;
            brain.walker.legs.stop();
            if (!mayClick()) return State.BUSY;
            AbstractFurnaceMenu menu = (AbstractFurnaceMenu) brain.bot.containerMenu;
            return furnaces.size() < wanted ? load(menu) : collect(menu);
        }

        @Override
        boolean hides(BlockPos pos) {
            AABB body = new AABB(pos);
            for (BlockPos furnace : furnaces) {
                BlockPos stood = brain.stoodAt(furnace);
                Vec3 middle = Vec3.atCenterOf(furnace);
                if (body.clip(brain.bot.getEyePosition(), middle).isPresent()) return true;
                if (stood != null && body.clip(Vec3.atBottomCenterOf(stood).add(0, brain.bot.getEyeHeight(), 0), middle).isPresent()) return true;
            }
            return false;
        }

        private State load(AbstractFurnaceMenu menu) {
            Slot input = menu.getSlot(AbstractFurnaceMenu.INGREDIENT_SLOT), fuel = menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT);
            Slot ore = find(menu, raw);
            int left = Math.min(more, brain.hands.count(raw)), share = (left + wanted - furnaces.size() - 1) / (wanted - furnaces.size());
            if (!input.hasItem() && ore != null) {
                click(ore.index, 0, ContainerInput.PICKUP);
                for (int i = 0; i < share; i++) click(AbstractFurnaceMenu.INGREDIENT_SLOT, 1, ContainerInput.PICKUP);
                click(ore.index, 0, ContainerInput.PICKUP);
                loaded = input.getItem().getCount();
                more -= loaded;
                brain.filled(spot());
                return State.BUSY;
            }
            if (!input.hasItem()) return State.FAILED;
            if (!fuel.hasItem() && !menu.isLit()) {
                Slot slot = findFuel(menu);
                if (slot == null) return takeBack(menu);
                int pieces = fuelFor(slot.getItem(), loaded);
                click(slot.index, 0, ContainerInput.PICKUP);
                for (int i = 0; i < pieces; i++) click(AbstractFurnaceMenu.FUEL_SLOT, 1, ContainerInput.PICKUP);
                click(slot.index, 0, ContainerInput.PICKUP);
                return State.BUSY;
            }
            furnaces.add(spot());
            if (furnaces.size() < wanted) placeAnother();
            else moveTo(furnaces.getFirst());
            return State.BUSY;
        }

        /** Without fuel the ore comes back out, so that it is not left behind. */
        private State takeBack(AbstractFurnaceMenu menu) {
            note("no fuel left");
            click(AbstractFurnaceMenu.INGREDIENT_SLOT, 0, ContainerInput.QUICK_MOVE);
            if (menu.getSlot(AbstractFurnaceMenu.INGREDIENT_SLOT).hasItem()) return State.FAILED; // no room for it
            if (furnaces.size() < wanted) { // still filling them: this one stays empty
                wanted = furnaces.size();
                if (wanted == 0) {
                    brain.emptied(spot());
                    return State.FAILED;
                }
                brain.emptied(spot());
                moveTo(furnaces.getFirst());
            }
            return State.BUSY;
        }

        private void note(String line) {
            brain.note("  " + line + ": " + this);
        }

        private State collect(AbstractFurnaceMenu menu) {
            if (menu.getSlot(AbstractFurnaceMenu.INGREDIENT_SLOT).hasItem()) {
                Slot fuel = menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT);
                if (menu.isLit() || fuel.hasItem()) return State.BUSY;
                Slot more = findFuel(menu); // it ran out early
                if (more == null) return takeBack(menu);
                click(more.index, 0, ContainerInput.PICKUP);
                click(AbstractFurnaceMenu.FUEL_SLOT, 0, ContainerInput.PICKUP);
                return State.BUSY;
            }
            if (menu.getResultSlot().hasItem()) {
                click(AbstractFurnaceMenu.RESULT_SLOT, 0, ContainerInput.QUICK_MOVE);
                return State.BUSY;
            }
            brain.emptied(spot());
            if (++emptied >= furnaces.size()) return State.DONE;
            moveTo(furnaces.get(emptied));
            return State.BUSY;
        }

        private static int fuelFor(ItemStack fuel, int items) {
            double each = Brain.isCoal(fuel) ? 8 : 1.5;
            return Math.min(fuel.getCount(), (int) Math.ceil(items / each));
        }

        private Slot find(AbstractContainerMenu menu, Predicate<ItemStack> what) {
            for (Slot slot : menu.slots) if (slot.container == brain.bot.getInventory() && what.test(slot.getItem())) return slot;
            return null;
        }

        private Slot findFuel(AbstractContainerMenu menu) {
            Slot slot = find(menu, Brain::isCoal);
            if (slot == null) slot = find(menu, Want.PLANKS.matches);
            return slot != null ? slot : find(menu, Want.LOG.matches);
        }

        @Override
        public String toString() {
            return "smelt " + count + " in " + furnaces.size() + " of " + wanted + " furnaces, emptied " + emptied
                    + (brain.bot.containerMenu instanceof AbstractFurnaceMenu menu ? ", in this one " + menu.getSlot(0).getItem() + " " + menu.getSlot(1).getItem() + " " + menu.getSlot(2).getItem() + menu.isLit() : "");
        }
    }
}
