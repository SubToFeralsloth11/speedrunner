package dev.speedrunner;

import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Follows a route by pressing the movement keys: W, A, S, D, space and sprint. */
final class Legs {
    private static final double BODY = 0.28;
    private static final int LOOK_AHEAD_STEPS = 12;
    private static final double LANDING_ROOM = 4.5;
    /** Going down this many steps from full speed is about how far it slides after letting go. */
    private static final double SLIDE = 2.5;
    private static final int STUCK_TICKS = 30;

    private final BotPlayer bot;
    private final RandomSource random = RandomSource.create();
    private List<Route.Step> route = List.of();
    private int next;
    private double closest;
    private int ticksWithoutProgress;
    private boolean hopping;
    private int hopSwitch;

    Legs(BotPlayer bot) {
        this.bot = bot;
    }

    void follow(List<Route.Step> route) {
        this.route = route;
        next = 0;
        closest = Double.MAX_VALUE;
    }

    void stop() {
        follow(List.of());
        ticksWithoutProgress = 0;
    }

    boolean arrived() {
        return next >= route.size();
    }

    Route.Step nextStep() {
        return arrived() ? null : route.get(next);
    }

    boolean stuck() {
        return ticksWithoutProgress > STUCK_TICKS;
    }

    boolean crossingGap() {
        return !arrived() && route.get(next).move() == Route.Move.GAP;
    }

    /** Where to look while running: some way along the route. */
    Vec3 lookPoint() {
        Vec3 from = bot.position();
        for (int i = next; i < route.size(); i++) {
            Vec3 point = route.get(i).pos();
            if (i == route.size() - 1 || point.subtract(from).horizontalDistance() > 5) return point;
            if (route.get(i).move() == Route.Move.GAP) return point;
        }
        return null;
    }

    void tick(Memory memory) {
        bot.xxa = 0;
        bot.zza = 0;
        boolean jump = bot.isInWater(), sprint = false;
        skipReached();
        if (!arrived()) {
            countProgress();
            Vec3 target = target(memory), way = target.subtract(bot.position());
            double length = way.horizontalDistance();
            Vec3 along = length < 1e-4 ? Vec3.ZERO : new Vec3(way.x / length, 0, way.z / length);
            boolean gap = crossingGap();
            pressTowards(along, gap);
            if (bot.onGround() && !bot.isInWater()) {
                if (gap) {
                    jump = readyToLeap(along) || bot.horizontalCollision;
                } else if (aboutToFall(memory)) {
                    bot.zza = bot.xxa = 0;
                    pressTowards(bot.getDeltaMovement().multiply(-1, 0, -1).normalize(), true);
                } else {
                    jump = stepAhead(memory, along) || hop(memory, along, length);
                }
            }
            sprint = bot.zza > 0 && bot.getFoodData().getFoodLevel() > 6 && !bot.isInWater()
                    && (!bot.horizontalCollision || bot.minorHorizontalCollision);
        }
        bot.setJumping(jump);
        if (sprint != bot.isSprinting()) bot.setSprinting(sprint);
    }

    private void skipReached() {
        Vec3 pos = bot.position();
        // Cutting a corner can pass several steps at once.
        for (int i = Math.min(route.size() - 1, next + LOOK_AHEAD_STEPS); i >= next; i--) {
            Route.Step step = route.get(i);
            Vec3 offset = step.pos().subtract(pos);
            boolean leapNext = i + 1 < route.size() && route.get(i + 1).move() == Route.Move.GAP;
            double close = leapNext ? 0.3 : 0.7;
            if (offset.horizontalDistance() > close || Math.abs(offset.y) > 1.3 || !bot.onGround() && !bot.isInWater()) continue;
            next = i + 1;
            closest = Double.MAX_VALUE;
            ticksWithoutProgress = 0;
            return;
        }
    }

    private void countProgress() {
        double distance = route.get(next).pos().subtract(bot.position()).horizontalDistance();
        if (distance < closest - 0.05) {
            closest = distance;
            ticksWithoutProgress = 0;
        } else {
            ticksWithoutProgress++;
        }
    }

    /** The farthest step it can walk to in a straight line. */
    private Vec3 target(Memory memory) {
        int last = next;
        while (last + 1 < route.size() && last - next < LOOK_AHEAD_STEPS && route.get(last).move() == Route.Move.WALK
                && route.get(last + 1).move() == Route.Move.WALK) last++;
        if (last + 1 < route.size() && route.get(last + 1).move() == Route.Move.GAP && last > next && last - next < 3) return route.get(next).pos();
        for (; last > next; last--) {
            if (Ground.straight(memory, bot.position(), route.get(last).pos(), BODY, false)) break;
        }
        return route.get(last).pos();
    }

    /** Holds the one or two keys that point closest to where it wants to go. */
    private void pressTowards(Vec3 along, boolean backwardsToo) {
        if (along.lengthSqr() < 1e-4) return;
        double yaw = Math.toDegrees(Math.atan2(-along.x, along.z));
        double angle = Mth.wrapDegrees(yaw - bot.getYRot());
        int eighth = (int) Math.round(angle / 45);
        if (Math.abs(eighth) > 2 && !backwardsToo && bot.onGround()) return; // turn round first
        double forward = Math.cos(eighth * Math.PI / 4), left = -Math.sin(eighth * Math.PI / 4);
        bot.zza = Math.abs(forward) < 0.1 ? 0 : (float) Math.signum(forward);
        bot.xxa = Math.abs(left) < 0.1 ? 0 : (float) Math.signum(left);
    }

    /** At the edge, and moving the right way. */
    private boolean readyToLeap(Vec3 along) {
        Vec3 takeOff = next == 0 ? null : route.get(next - 1).pos();
        if (takeOff == null) return true;
        return bot.position().subtract(takeOff).dot(along) > 0.35;
    }

    /** It would slide off something high, or into something bad, even if it let go now. */
    private boolean aboutToFall(Memory memory) {
        Vec3 slide = bot.getDeltaMovement().multiply(SLIDE, 0, SLIDE);
        if (slide.horizontalDistance() < 0.1) return false;
        Vec3 spot = bot.position().add(slide);
        return !Ground.safeBelow(memory, spot);
    }

    /** A block to jump on is right in front. */
    private boolean stepAhead(Memory memory, Vec3 along) {
        if (bot.horizontalCollision && !bot.minorHorizontalCollision) return true;
        double reach = 0.55 + bot.getDeltaMovement().horizontalDistance() * 2;
        Vec3 spot = bot.position().add(along.scale(reach));
        double floor = Ground.floorNear(memory, spot.x, bot.getY(), spot.z);
        return !Double.isNaN(floor) && floor - bot.getY() > Route.STEP_HEIGHT;
    }

    /** Sprint-jumping, in bursts like the player does, wherever the ground ahead is level and clear. */
    private boolean hop(Memory memory, Vec3 along, double length) {
        if (--hopSwitch < 0) {
            hopping = !hopping;
            hopSwitch = hopping ? 60 + random.nextInt(100) : 10 + random.nextInt(40);
        }
        if (!hopping || !bot.isSprinting() || bot.getDeltaMovement().horizontalDistance() < 0.12) return false;
        return length >= LANDING_ROOM && Ground.straight(memory, bot.position(), bot.position().add(along.scale(LANDING_ROOM)), BODY, true);
    }
}
