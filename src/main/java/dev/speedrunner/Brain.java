package dev.speedrunner;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Decides where to go and what to look at. For now it explores, or goes where it is told. */
final class Brain {
    private static final int PLAN_INTERVAL = 15;
    private static final int EXPLORE_DISTANCE = 48;
    private static final double GOAL_REACH = 0, EXPLORE_REACH = 6;
    /** How long to stare at a place on the route that cannot be made out before giving up on it. */
    private static final int STARE_TICKS = 25;
    private static final int AVOID_TICKS = 1200;
    /** How long it keeps exploring in one direction. */
    private static final int HEADING_TICKS = 600;
    /** The player looks 27 degrees down while running, 10 to 48 at the extremes. */
    private static final double RUN_PITCH = 27, RUN_PITCH_SPREAD = 11;

    private final BotPlayer bot;
    private final Eyes eyes;
    private final Legs legs;
    private final Mouse mouse = new Mouse();
    private final RandomSource random = RandomSource.create();
    private final Map<ResourceKey<Level>, Memory> memories = new HashMap<>();
    private final Long2LongOpenHashMap avoid = new Long2LongOpenHashMap();

    private BlockPos goal;
    private BlockPos exploreTarget;
    private int exploreUntil;
    private Route.Step unknown;
    private int stared;
    private int nextPlan;
    private double pitch = RUN_PITCH;
    private int nextPitch;
    private Vec3 glance;
    private int glanceUntil, nextGlance;
    private int lookAroundUntil;
    private double lookAroundYaw;
    private ResourceKey<Level> dimension;
    private Vec3 lastPos;

    Brain(BotPlayer bot) {
        this.bot = bot;
        eyes = new Eyes(bot);
        legs = new Legs(bot);
    }

    Memory memory() {
        return memories.computeIfAbsent(bot.level().dimension(), key -> new Memory());
    }

    /** Null goes back to exploring. */
    void goTo(BlockPos goal) {
        this.goal = goal;
        nextPlan = 0;
        avoid.clear();
    }

    BlockPos goal() {
        return goal;
    }

    void tick() {
        Memory memory = memory();
        if (lastPos == null || dimension != bot.level().dimension() || lastPos.distanceTo(bot.position()) > 8) arrive();
        dimension = bot.level().dimension();
        lastPos = bot.position();

        eyes.look(memory);
        memory.visit(bot.getBlockX(), bot.getBlockZ());
        if (bot.tickCount % 100 == 0) memory.forgetFarPlaces(bot.blockPosition());

        if (bot.tickCount < lookAroundUntil) legs.stop();
        else decide(memory);
        aim(memory);
        legs.tick(memory);
    }

    /** Somewhere new: stop and look around first. */
    private void arrive() {
        legs.stop();
        exploreTarget = null;
        unknown = null;
        nextPlan = 0;
        lookAround();
    }

    private void lookAround() {
        lookAroundUntil = bot.tickCount + 45;
        lookAroundYaw = bot.getYRot();
    }

    private void decide(Memory memory) {
        if (goal != null && goal.distToCenterSqr(bot.position().add(0, 0.5, 0)) < 1.5) goTo(null);
        if (legs.stuck()) {
            Route.Step step = legs.nextStep();
            if (step != null) avoid.put(step.key(), bot.tickCount + AVOID_TICKS);
            legs.stop();
            nextPlan = 0;
        }
        boolean settled = bot.onGround() || bot.isInWater();
        if (settled && !legs.crossingGap() && (bot.tickCount >= nextPlan || legs.arrived())) plan(memory);
        stare(memory);
    }

    private void plan(Memory memory) {
        nextPlan = bot.tickCount + PLAN_INTERVAL;
        BlockPos target = goal;
        double reach = GOAL_REACH;
        if (target == null) {
            boolean near = exploreTarget != null && Math.hypot(exploreTarget.getX() - bot.getX(), exploreTarget.getZ() - bot.getZ()) < EXPLORE_REACH + 4;
            if (exploreTarget == null || near || bot.tickCount > exploreUntil) chooseExploreTarget(memory);
            target = exploreTarget.atY(bot.getBlockY());
            reach = EXPLORE_REACH;
        }
        List<Route.Step> route = Route.plan(memory, start(memory), target, reach, this::isAvoided);
        int known = 0;
        while (known < route.size() && !route.get(known).guess()) known++;
        unknown = known < route.size() ? route.get(known) : null;
        legs.follow(route.subList(0, known));
        if (route.isEmpty()) {
            // Nowhere to go from here. Look again, and try another way.
            exploreTarget = null;
            nextPlan = bot.tickCount + 40;
            lookAround();
        }
    }

    private boolean isAvoided(long key) {
        return avoid.get(key) > bot.tickCount;
    }

    /** Where it stands now. Near an edge the block below its middle may be empty, so it takes the closest one with a floor. */
    private Route.Step start(Memory memory) {
        int y = Mth.floor(bot.getY() + 0.01);
        while (bot.isInWater() && memory.kind(bot.getBlockX(), y + 1, bot.getBlockZ()) == Cells.WATER) y++;
        Route.Step best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int x = Mth.floor(bot.getX() - 0.3); x <= Mth.floor(bot.getX() + 0.3); x++) {
            for (int z = Mth.floor(bot.getZ() - 0.3); z <= Mth.floor(bot.getZ() + 0.3); z++) {
                double floor = Route.floor(memory, x, y, z);
                double distance = Math.hypot(x + 0.5 - bot.getX(), z + 0.5 - bot.getZ());
                if (Double.isNaN(floor) || distance >= bestDistance) continue;
                bestDistance = distance;
                best = new Route.Step(x, y, z, floor, bot.isInWater() ? Route.Move.SWIM : Route.Move.WALK, false);
            }
        }
        return best != null ? best : new Route.Step(bot.getBlockX(), y, bot.getBlockZ(), bot.getY(), Route.Move.WALK, false);
    }

    /** Heads for ground it has not been on, preferring to keep going roughly the same way. */
    private void chooseExploreTarget(Memory memory) {
        BlockPos bestTarget = null;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < 16; i++) {
            double yaw = i * 22.5 + random.nextDouble() * 20;
            Vec3 way = Vec3.directionFromRotation(0, (float) yaw);
            double score = Math.abs(Mth.wrapDegrees(yaw - bot.getYRot())) / 45 + random.nextDouble() * 2;
            if (exploreTarget == null) score = random.nextDouble() * 2; // the last way was no good
            for (int far = 16; far <= EXPLORE_DISTANCE; far += 16) {
                score += Math.min(6, memory.visits(Mth.floor(bot.getX() + way.x * far), Mth.floor(bot.getZ() + way.z * far)) / 20.0);
            }
            if (score >= bestScore) continue;
            bestScore = score;
            bestTarget = BlockPos.containing(bot.position().add(way.scale(EXPLORE_DISTANCE)));
        }
        exploreTarget = bestTarget;
        exploreUntil = bot.tickCount + HEADING_TICKS;
    }

    /** At the end of what it knows, it looks at the place it needs to know about, and gives up on it if that does not help. */
    private void stare(Memory memory) {
        if (unknown == null || !legs.arrived()) {
            stared = 0;
            return;
        }
        if (memory.kind(unknown.x(), unknown.y(), unknown.z()) != Cells.UNKNOWN && memory.kind(unknown.x(), unknown.y() - 1, unknown.z()) != Cells.UNKNOWN) {
            nextPlan = 0;
        } else if (++stared > STARE_TICKS) {
            avoid.put(unknown.key(), bot.tickCount + AVOID_TICKS);
            stared = 0;
            nextPlan = 0;
        }
    }

    private void aim(Memory memory) {
        if (bot.tickCount < lookAroundUntil) {
            int left = lookAroundUntil - bot.tickCount;
            mouse.turn(bot, lookAroundYaw + (left > 32 ? 95 : left > 18 ? 190 : left > 6 ? 280 : 360), 15, 8);
            return;
        }
        Vec3 point = legs.lookPoint();
        if (legs.crossingGap()) {
            mouse.turn(bot, yawTo(point), 35, 2);
            return;
        }
        if (point == null || unknown != null && legs.arrived()) {
            if (unknown != null) mouse.turn(bot, yawTo(unknown.pos()), pitchTo(unknown.pos()), 3);
            return;
        }
        chooseGlance(memory);
        double yaw = yawTo(point);
        if (glance != null) {
            double glanceYaw = yawTo(glance);
            // Only as far to the side as it can while still running.
            mouse.turn(bot, yaw + Mth.clamp(Mth.wrapDegrees(glanceYaw - yaw), -65, 65), Mth.clamp(pitchTo(glance), -40, 45), 6);
            return;
        }
        if (bot.tickCount >= nextPitch) {
            pitch = Mth.clamp(RUN_PITCH + random.nextGaussian() * RUN_PITCH_SPREAD, 5, 50);
            nextPitch = bot.tickCount + 25 + random.nextInt(60);
        }
        mouse.turn(bot, yaw, pitch, 4 + random.nextInt(4));
    }

    /** Now and then it looks at something new it noticed, or just to the side. */
    private void chooseGlance(Memory memory) {
        if (glance != null && bot.tickCount >= glanceUntil) glance = null;
        Vec3 curiosity = memory.takeCuriosity();
        if (glance != null || bot.tickCount < nextGlance) return;
        if (curiosity != null) {
            glance = curiosity;
        } else if (random.nextInt(60) == 0) {
            double side = bot.getYRot() + (random.nextBoolean() ? 1 : -1) * (35 + random.nextInt(40));
            glance = bot.getEyePosition().add(Vec3.directionFromRotation(5, (float) side).scale(30));
        } else {
            return;
        }
        glanceUntil = bot.tickCount + 10 + random.nextInt(10);
        nextGlance = glanceUntil + 40 + random.nextInt(60);
    }

    private double yawTo(Vec3 point) {
        Vec3 way = point.subtract(bot.getEyePosition());
        return Math.toDegrees(Math.atan2(-way.x, way.z));
    }

    private double pitchTo(Vec3 point) {
        Vec3 way = point.subtract(bot.getEyePosition());
        return -Math.toDegrees(Math.atan2(way.y, way.horizontalDistance()));
    }
}
