package dev.speedrunner;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Gets the bot to a goal: plans, walks, digs and builds its way there, and plans again as it sees more. */
final class Walker implements Route.Tools {
    enum Result { MOVING, ARRIVED, BLOCKED }

    private static final int PLAN_INTERVAL = 15;
    /** How long to stare at a place on the route that cannot be made out before giving up on it. */
    private static final int STARE_TICKS = 25;
    private static final int AVOID_TICKS = 600;
    private static final int SETTLE_TICKS = 40;
    private static final int LAVA_HEIGHT = 12, KNOWN_LAVA_HEIGHT = -42;
    private static final float SAFE_HEALTH = 13;
    private static final int RETRY_TICKS = 10;

    private final BotPlayer bot;
    private final Hands hands;
    final Legs legs;
    private final Long2LongOpenHashMap avoid = new Long2LongOpenHashMap();

    private List<AreaEffectCloud> clouds = List.of();
    private Route.Goal goal;
    private Route.Step from;
    private Route.Step unknown;
    private int stared, settling;
    private int nextPlan;
    /** From this many blocks on it is quicker than sneaking. */
    private static final int LONG_BRIDGE = 3, MOST_CLUTCH = 40;

    private GodBridge bridge;
    private BlockPos noFooting;
    private boolean active, mayDig, bridges = true;
    private boolean maze;
    private Vec3 spot;
    private int spotSince, lastGo, closestSince, broken;
    private Route.Goal closestTo;
    private double closest;
    /** Ticks on the same spot after which it is not getting there. */
    private static final int NOWHERE = 240, NO_CLOSER = 800;

    Walker(BotPlayer bot, Hands hands) {
        this.bot = bot;
        this.hands = hands;
        legs = new Legs(bot);
    }

    /** Clouds to go around, for this tick. */
    void clouds(List<AreaEffectCloud> clouds) {
        this.clouds = clouds;
    }

    private boolean isPoisoned(long pos) {
        for (AreaEffectCloud cloud : clouds) {
            double x = BlockPos.getX(pos) + 0.5 - cloud.getX(), z = BlockPos.getZ(pos) + 0.5 - cloud.getZ(), reach = cloud.getRadius() + 1.2;
            if (x * x + z * z < reach * reach && Math.abs(BlockPos.getY(pos) - cloud.getY()) < 3) return true;
        }
        return false;
    }

    /** For this tick, it is in a maze: no bridges, and getting farther away from the goal does not mean that something is wrong. */
    void inMaze() {
        bridges = false;
        maze = true;
    }

    /** For this tick, only over ground that is there. */
    void withoutBridges() {
        bridges = false;
    }

    void begin() {
        bridges = true;
        maze = false;
        clouds = List.of();
        if (!active && goal != null) stop();
        active = false;
    }

    void stop() {
        goal = null;
        unknown = null;
        from = null;
        nextPlan = 0;
        legs.stop();
    }

    /** What it is trying to do right now, to find out why a run got stuck. */
    String describe() {
        Route.Step next = legs.nextStep();
        return "now " + bot.position() + (bot.isInWater() ? " in water" : "") + (bot.horizontalCollision ? " bumping" : "") + ", from " + legs.previousStep() + " to " + next + " of " + legs.stepsLeft() + ", unknown " + unknown
                + ", keys " + bot.zza + " " + bot.xxa + (bot.onGround() ? ", on ground" : "") + ", yaw " + Mth.wrapDegrees(bot.getYRot()) + " pitch " + bot.getXRot()
                + ", " + hands.describe() + ", focus " + hands.focus() + ", crosshair " + hands.crosshair().getBlockPos() + ", stared " + stared + ", goal " + goal;
    }

    void forgetObstacles() {
        avoid.clear();
    }

    Vec3 unknownPlace() {
        return unknown != null && legs.arrived() ? unknown.pos() : null;
    }

    @Override
    public double digTicks(char cell) {
        return hands.digTicks(cell);
    }

    @Override
    public int spareBlocks() {
        return bridges ? hands.spareBlocks() : 0;
    }

    @Override
    public int gambleAbove() {
        // Only when it can land in its own water.
        boolean canClutch = hands.count(Want.WATER_BUCKET.matches) > 0;
        int height = bot.brain().memory().isPractised() ? KNOWN_LAVA_HEIGHT : LAVA_HEIGHT;
        return canClutch && bot.level().dimension() != Level.NETHER && bot.getHealth() > SAFE_HEALTH ? height : Integer.MAX_VALUE;
    }

    @Override
    public int clutchDrop() {
        boolean fit = hands.count(Want.WATER_BUCKET.matches) > 0 && bot.getHealth() > SAFE_HEALTH && bot.getRemainingFireTicks() <= 0;
        return fit && bot.level().dimension() != Level.NETHER ? MOST_CLUTCH : 0;
    }

    /** Has to be called every tick for as long as the bot should keep going. */
    Result go(Route.Goal goal, boolean mayDig, Memory memory) {
        active = true;
        this.mayDig = mayDig;
        if (!goal.equals(this.goal)) {
            if (this.goal == null || !legs.crossingGap()) {
                this.goal = goal;
                nextPlan = 0;
            }
        }
        boolean settled = bot.onGround() || bot.isInWater();
        if (settled) {
            Route.Step here = start(memory);
            if (goal.reached(here.x(), here.y(), here.z())) {
                legs.stop();
                return Result.ARRIVED;
            }
        }
        // Planning anew over and over can keep it on one spot, busy but getting nowhere.
        if (spot == null || spot.distanceTo(bot.position()) > 1.5 || bot.tickCount - lastGo > 5) {
            spot = bot.position();
            spotSince = bot.tickCount;
        }
        if (hands.broken() != broken) {
            broken = hands.broken();
            spotSince = bot.tickCount;
        }
        double left = goal.ticksFrom(bot.getBlockX(), bot.getBlockY(), bot.getBlockZ());
        if (!goal.equals(closestTo) || left < closest - 5) {
            closestTo = goal;
            closest = left;
            closestSince = bot.tickCount;
        }
        if (bridge != null && bot.tickCount - lastGo > 1) bridge = null; // something else came first
        lastGo = bot.tickCount;
        if (bridge != null) {
            if (bridge.run() == Activity.State.BUSY) return Result.MOVING;
            bridge = null;
            nextPlan = 0;
            legs.stop();
        }
        if (!hands.isGettingThrough() && (bot.tickCount - spotSince > NOWHERE || !maze && bot.tickCount - closestSince > NO_CLOSER)) {
            closestTo = null;
            for (Route.Step step : new Route.Step[] {legs.nextStep(), unknown}) if (step != null) avoid.put(step.key(), bot.tickCount + AVOID_TICKS);
            legs.stop();
            unknown = null;
            spot = null;
            nextPlan = 0;
            return Result.BLOCKED;
        }
        if (legs.stuck()) {
            Route.Step step = legs.nextStep();
            if (step != null) avoid.put(step.key(), bot.tickCount + AVOID_TICKS);
            legs.stop();
            nextPlan = 0;
        }
        boolean working = work(memory);
        if (settled && !working && !legs.crossingGap() && (bot.tickCount >= nextPlan || legs.arrived() && unknown == null)) {
            if (!plan(memory, mayDig)) return Result.BLOCKED;
            working = work(memory);
        }
        if (!working) stare(memory);
        return Result.MOVING;
    }

    private boolean plan(Memory memory, boolean mayDig) {
        nextPlan = bot.tickCount + PLAN_INTERVAL;
        from = start(memory);
        List<Route.Step> route = maze ? Route.planMaze(memory, from, goal, this::isAvoided) : Route.plan(memory, from, goal, mayDig ? this : null, this::isAvoided);
        int known = 0;
        while (known < route.size() && !route.get(known).guess()) known++;
        unknown = known < route.size() ? route.get(known) : null;
        legs.follow(route.subList(0, known), from);
        if (!route.isEmpty()) return true;
        nextPlan = bot.tickCount + RETRY_TICKS;
        return false;
    }

    private boolean isAvoided(long key) {
        return avoid.get(key) > bot.tickCount || isPoisoned(key);
    }

    /** Digs what is in the way of the next step, and builds its floor. Says whether there was anything to do. */
    private boolean work(Memory memory) {
        Route.Step next = legs.nextStep(), previous = legs.previousStep();
        if (next == null) next = unknown;
        legs.hold(null);
        if (next == null || previous == null) return false;
        if (previous.pos().subtract(bot.position()).horizontalDistance() > 1.3) return false;
        if (next.move() == Route.Move.DROP) {
            // Looking down with the bucket in its hand before it steps off.
            bot.brain().dropTo(next.pos());
            hands.lookAt(next.pos(), 2);
            hands.select(Want.WATER_BUCKET.matches);
            return false;
        }
        BlockPos obstacle = Route.obstacle(memory, previous, next);
        boolean pillar = next.place() && next.x() == previous.x() && next.z() == previous.z();
        if (obstacle != null && !mayDig) { // it turned out to be closed here
            nextPlan = 0;
            legs.stop();
            unknown = null;
            return false;
        }
        if ((obstacle != null || next.place() && !pillar) && standInWater(memory, previous, next)) return true;
        if (obstacle != null) {
            legs.hold(previous.pos());
            Vec3 off = previous.pos().subtract(bot.position());
            if (off.horizontalDistance() > 0.6 || Math.abs(off.y) > 1.1) return ++settling < SETTLE_TICKS;
            settling = 0;
            check(hands.dig(obstacle, memory), next);
            return true;
        }
        if (!next.place()) return false;
        BlockPos floor = new BlockPos(next.x(), next.y() - 1, next.z());
        if (memory.kind(floor.getX(), floor.getY(), floor.getZ()) == Cells.SOLID) return false;
        if (pillar) {
            legs.hold(previous.pos());
            Vec3 off = bot.position().subtract(previous.pos());
            hands.lookAt(Vec3.atCenterOf(floor.below()).add(0, 0.5, 0), 2);
            // On the run, if it comes down on the block it puts there.
            Vec3 drift = off.add(bot.getDeltaMovement().multiply(4, 0, 4));
            if (off.horizontalDistance() < 0.3 || off.horizontalDistance() < 0.5 && drift.horizontalDistance() < 0.6) legs.jump();
            if (++settling > SETTLE_TICKS) { // something is above that it does not know about
                settling = 0;
                check(Hands.Result.FAILED, next);
                return false;
            }
            if (off.horizontalDistance() < 0.45 && bot.getY() >= next.y()) {
                Hands.Result result = hands.place(floor, Hands::isSpare, memory);
                if (result == Hands.Result.DONE) settling = 0;
                check(result, next);
            }
        } else {
            int blocks = Math.min(legs.bridgeAhead(memory), hands.spareBlocks());
            if (blocks >= LONG_BRIDGE && bot.onGround() && BlockPos.containing(bot.position()).equals(BlockPos.containing(previous.pos()))) {
                bridge = new GodBridge(bot.brain(), Direction.getNearest(next.x() - previous.x(), 0, next.z() - previous.z(), Direction.NORTH), blocks);
                bot.brain().note("  " + bridge);
                return true;
            }
            legs.lean(next.pos());
            check(hands.place(floor, Hands::isSpare, memory), next);
        }
        return true;
    }

    /** Bobbing in deep water, digging takes forever and starts over with every bob, so it puts a block under its feet first. */
    private boolean standInWater(Memory memory, Route.Step here, Route.Step next) {
        BlockPos below = new BlockPos(here.x(), here.y() - 1, here.z());
        if (next.y() < here.y() || bot.onGround() || below.equals(noFooting) || hands.spareBlocks() == 0 || bot.isEyeInFluid(FluidTags.WATER)) return false;
        if (memory.kind(here.x(), here.y(), here.z()) != Cells.WATER || memory.kind(below.getX(), below.getY(), below.getZ()) != Cells.WATER) return false;
        legs.hold(here.pos());
        if (bot.getY() >= here.y() && hands.place(below, Hands::isSpare, memory) == Hands.Result.FAILED) noFooting = below;
        return true;
    }

    private void check(Hands.Result result, Route.Step step) {
        if (result != Hands.Result.FAILED) return;
        avoid.put(step.key(), bot.tickCount + AVOID_TICKS);
        nextPlan = 0;
        legs.stop();
        unknown = null;
    }

    /** At the end of what it knows, it looks at the place it needs to know about, and gives up on it if that does not help. */
    private void stare(Memory memory) {
        if (unknown == null || !legs.arrived()) {
            stared = 0;
            return;
        }
        if (unknown.move() == Route.Move.DROP) legs.lean(unknown.pos()); // sneaking, it can lean out and see straight down
        if (memory.kind(unknown.x(), unknown.y(), unknown.z()) != Cells.UNKNOWN && memory.kind(unknown.x(), unknown.y() - 1, unknown.z()) != Cells.UNKNOWN) {
            nextPlan = 0;
            unknown = null;
        } else if (++stared > STARE_TICKS) {
            avoid.put(unknown.key(), bot.tickCount + AVOID_TICKS);
            stared = 0;
            nextPlan = 0;
            unknown = null;
        }
    }

    /** Where it stands now. Near an edge the block below its middle may be empty, so it takes the closest one with a floor. */
    Route.Step start(Memory memory) {
        int y = Ground.feetCell(bot.getY());
        while (bot.isInWater() && memory.kind(bot.getBlockX(), y + 1, bot.getBlockZ()) == Cells.WATER) y++;
        // Bobbing on the water, it is sometimes a little above it.
        if (!bot.onGround() && memory.kind(bot.getBlockX(), y, bot.getBlockZ()) == Cells.OPEN && memory.kind(bot.getBlockX(), y - 1, bot.getBlockZ()) == Cells.WATER) y--;
        Route.Step best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int x = Mth.floor(bot.getX() - 0.3); x <= Mth.floor(bot.getX() + 0.3); x++) {
            for (int z = Mth.floor(bot.getZ() - 0.3); z <= Mth.floor(bot.getZ() + 0.3); z++) {
                double floor = Route.floor(memory, x, y, z);
                double distance = Math.hypot(x + 0.5 - bot.getX(), z + 0.5 - bot.getZ());
                if (Double.isNaN(floor) || distance >= bestDistance) continue;
                bestDistance = distance;
                best = new Route.Step(x, y, z, floor, memory.kind(x, y, z) == Cells.WATER ? Route.Move.SWIM : Route.Move.WALK, false, false);
            }
        }
        return best != null ? best : new Route.Step(bot.getBlockX(), y, bot.getBlockZ(), bot.getY(), bot.isInWater() ? Route.Move.SWIM : Route.Move.WALK, false, false);
    }
}
