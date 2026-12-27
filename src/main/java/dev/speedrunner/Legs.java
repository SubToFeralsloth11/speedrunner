package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Follows a route by pressing the movement keys: W, A, S, D, space and sprint. */
final class Legs {
    private static final double BODY = 0.28;
    private static final double LOW_LANDING = 1.6;
    private static final int LOOK_AHEAD_STEPS = 12;
    private static final double LANDING_ROOM = 4.5;
    /** Going down this many steps from full speed is about how far it slides after letting go. */
    private static final double SLIDE = 2.5, HOP_DRIFT = 5;
    private static final double RUN_UP = 1.3, LEAP_SPEED = 0.15, LONG_RUN_UP = 1.9, LONG_LEAP_SPEED = 0.14;
    private static final int ENOUGH_AIR = 180;
    private static final int STUCK_TICKS = 45;
    private static final double SNEAK_SPEED = 0.3;

    private final BotPlayer bot;
    private final RandomSource random = RandomSource.create();
    private List<Route.Step> route = List.of();
    private int next;
    private int ticksWithoutProgress;
    private Route.Step start;
    private Vec3 hold, lean, push, heading, anchor = Vec3.ZERO;
    private int runUps;
    private boolean linedUp, backing, brave, sink, jumpNow, pushJump, pushSprint;
    private boolean flat;
    private boolean hopping;
    private int hopSwitch;

    Legs(BotPlayer bot) {
        this.bot = bot;
    }

    void follow(List<Route.Step> route, Route.Step start) {
        this.route = route;
        this.start = start;
        next = 0;
    }

    void stop() {
        follow(List.of(), null);
        hold = null;
        ticksWithoutProgress = 0;
    }

    boolean arrived() {
        return next >= route.size();
    }

    int stepsLeft() {
        return route.size() - next;
    }

    Route.Step nextStep() {
        return arrived() ? null : route.get(next);
    }

    /** The step it is on, or came from. */
    Route.Step previousStep() {
        return next == 0 ? start : route.get(next - 1);
    }

    /** Stays at this point, for example to dig. Null goes on. */
    void hold(Vec3 point) {
        hold = point;
        lean = null;
        jumpNow = false;
    }

    /** How many blocks in a row it has to put down from here on, straight ahead at this height. */
    int bridgeAhead(Memory memory) {
        Route.Step from = previousStep();
        if (from == null || next >= route.size()) return 0;
        int dx = route.get(next).x() - from.x(), dz = route.get(next).z() - from.z(), blocks = 0;
        if (Math.abs(dx) + Math.abs(dz) != 1) return 0;
        for (int i = next; i < route.size(); i++, blocks++) {
            Route.Step step = route.get(i);
            if (!step.place() || step.y() != from.y() || step.x() != from.x() + dx * (blocks + 1) || step.z() != from.z() + dz * (blocks + 1)) break;
            if (memory.kind(step.x(), step.y() - 1, step.z()) == Cells.SOLID || Route.blocks(memory.kind(step.x(), step.y(), step.z())) || Route.blocks(memory.kind(step.x(), step.y() + 1, step.z()))) break;
        }
        return blocks;
    }

    /** Stays here without any route. */
    void stay(Vec3 point) {
        stop();
        hold(point);
    }

    void jump() {
        jumpNow = true;
    }

    /** Sneaks towards this point without falling off the edge. */
    void lean(Vec3 point) {
        lean = point;
    }

    /** Ignores the route for one tick and goes this way, for fights. */
    void push(Vec3 way, boolean sprint, boolean jump) {
        brave = false;
        flat = false;
        push = way;
        pushSprint = sprint;
        pushJump = jump;
    }

    /** Goes this way for one tick, also over an edge. */
    void stepOff(Vec3 way) {
        push(way, false, false);
        brave = true;
    }

    /** Like that, and it does not climb onto anything on the way either. */
    void slide(Vec3 way) {
        stepOff(way);
        flat = true;
    }

    void alsoJump() {
        pushJump = true;
    }

    /** Lets itself go down in water instead of swimming up. */
    void sink(boolean sink) {
        this.sink = sink;
    }

    boolean stuck() {
        return ticksWithoutProgress > STUCK_TICKS;
    }

    /** The way to press for a jump that takes all its speed: back to the start of the run-up, stand still in the middle, and then straight ahead. */
    private Vec3 lineUp() {
        Vec3 takeOff = previousStep().pos(), ahead = nextStep().pos().subtract(takeOff).multiply(1, 0, 1).normalize();
        Vec3 off = bot.position().subtract(takeOff).multiply(1, 0, 1), begin = ahead.scale(-LONG_RUN_UP).subtract(off);
        double past = off.dot(ahead);
        Vec3 aside = off.subtract(ahead.scale(past));
        if (linedUp && (aside.length() > 0.3 || past > 0.55 && bot.getDeltaMovement().dot(ahead) < LONG_LEAP_SPEED)) {
            linedUp = false;
            if (++runUps > 4) ticksWithoutProgress = STUCK_TICKS + 1; // it does not work from here
        }
        if (!linedUp && begin.length() < 0.25 && bot.getDeltaMovement().horizontalDistance() < 0.05) linedUp = true;
        if (linedUp) return ahead.subtract(aside).normalize();
        return begin.length() < 0.1 ? Vec3.ZERO : begin.normalize();
    }

    private boolean wideGap() {
        Route.Step from = previousStep(), to = nextStep();
        return from != null && to != null && Math.abs(to.x() - from.x()) + Math.abs(to.z() - from.z()) > 2;
    }

    private boolean faces(Vec3 way) {
        double yaw = Math.toDegrees(Math.atan2(-way.x, way.z));
        return Math.abs(Mth.wrapDegrees(yaw - bot.getYRot())) < 35;
    }

    private boolean longGap() {
        Route.Step from = previousStep(), to = nextStep();
        return from != null && to != null && Math.abs(to.x() - from.x()) + Math.abs(to.z() - from.z()) > 3;
    }

    boolean crossingGap() {
        return !arrived() && route.get(next).move() == Route.Move.GAP;
    }

    /** Where to look while running: some way along the route. */
    Vec3 lookPoint() {
        Vec3 from = bot.position();
        Vec3 now = heading == null ? Vec3.ZERO : heading.subtract(from).multiply(1, 0, 1).normalize();
        for (int i = next; i < route.size(); i++) {
            Vec3 point = route.get(i).pos();
            if (i == route.size() - 1 || point.subtract(from).horizontalDistance() > 5) {
                // Where the route bends away, the next stretch comes first.
                return heading != null && now.dot(point.subtract(from).multiply(1, 0, 1).normalize()) < 0.6 ? heading : point;
            }
            if (route.get(i).move() == Route.Move.GAP) return point;
        }
        return null;
    }

    void tick(Memory memory, boolean sneak) {
        bot.xxa = 0;
        bot.zza = 0;
        skipReached(memory);
        boolean jump = bot.isInWater() && !sink && !canStandInWater(memory), sprint = false;
        sink = false;
        if (push != null) {
            if (!brave && memory.perilous()) push = awayFromLedges(memory, push);
            pressTowards(push, true);
            // Sneaking, it cannot step off.
            if (!brave && bot.onGround() && !bot.isInWater() && !Ground.safeBelow(memory, bot.position().add(bot.getDeltaMovement().scale(SLIDE)).add(push.scale(0.5)))) sneak = true;
            if (pushJump && !brave && bot.onGround() && !safeToHop(memory, push)) pushJump = false;
            jump |= pushJump || !flat && push.lengthSqr() > 0 && bot.onGround() && stepAhead(memory, push);
            sprint = pushSprint && bot.zza > 0 && canSprint();
            push = null;
        } else if (lean != null || hold != null) {
            Vec3 way = (lean != null ? lean : hold).subtract(bot.position()).multiply(1, 0, 1);
            if (way.length() > (lean != null ? 0.1 : 0.2)) pressTowards(way.normalize(), true);
            jump |= jumpNow;
            // Leaning out over an edge, it must not let go of the key.
            if (!jump && bot.onGround() && !Ground.safeBelow(memory, bot.position().add(bot.getDeltaMovement().multiply(SLIDE, 0, SLIDE)))) sneak = true;
            ticksWithoutProgress = 0;
        } else if (!arrived()) {
            countProgress();
            Vec3 target = target(memory);
            heading = target;
            Vec3 way = target.subtract(bot.position());
            double length = way.horizontalDistance();
            Vec3 along = length < 1e-4 ? Vec3.ZERO : new Vec3(way.x / length, 0, way.z / length);
            boolean gap = crossingGap();
            boolean longGap = gap && longGap();
            // Backwards or sideways there is no sprinting, and then it falls short. It turns first, away from the edge.
            boolean turning = gap && !longGap && bot.onGround() && wideGap() && !faces(along);
            if (turning) along = previousStep().pos().subtract(along.scale(0.3)).subtract(bot.position()).multiply(1, 0, 1);
            if (turning) along = along.length() < 0.12 ? Vec3.ZERO : along.normalize();
            else if (longGap && bot.onGround()) along = lineUp();
            else if (gap && bot.onGround() && needsRunUp(memory, along)) along = along.scale(-1);
            boolean overshoots = !gap && memory.perilous() && !bot.onGround() && !bot.isInWater()
                    && !Ground.safeBelow(memory, bot.position().add(bot.getDeltaMovement().multiply(HOP_DRIFT, 0, HOP_DRIFT)));
            if (overshoots) along = route.get(next).pos().subtract(bot.position().add(bot.getDeltaMovement().multiply(HOP_DRIFT, 0, HOP_DRIFT))).multiply(1, 0, 1).normalize();
            boolean drop = route.get(next).move() == Route.Move.DROP;
            pressTowards(along, gap || overshoots || drop);
            if (drop) {
                // Slowly over the edge, and only once it looks down.
                if (bot.getXRot() < 55 && length < 0.9) bot.zza = bot.xxa = 0;
                ticksWithoutProgress = Math.min(ticksWithoutProgress, STUCK_TICKS - 20);
            } else if (bot.onGround() && !bot.isInWater()) {
                if (turning) {
                    sneak = true;
                } else if (gap) {
                    jump = longGap ? linedUp && readyToLeap(along) : !backing && (readyToLeap(along) || bot.horizontalCollision);
                } else if (aboutToFall(memory)) {
                    bot.zza = bot.xxa = 0;
                    sneak = true;
                    pressTowards(bot.getDeltaMovement().multiply(-1, 0, -1).normalize(), true);
                } else {
                    jump = stepAhead(memory, along) || hop(memory, along, length);
                }
            }
            sprint = !drop && (!longGap || linedUp || !bot.onGround()) && bot.zza > 0 && canSprint();
        }
        bot.setShiftKeyDown(sneak || lean != null);
        if (bot.isShiftKeyDown()) {
            bot.zza *= SNEAK_SPEED;
            bot.xxa *= SNEAK_SPEED;
        }
        bot.setJumping(jump);
        if (sprint != bot.isSprinting()) bot.setSprinting(sprint);
    }

    /** In a fight it keeps some distance from drops, because it may be knocked back. */
    private Vec3 awayFromLedges(Memory memory, Vec3 way) {
        Vec3 away = Vec3.ZERO;
        for (int i = 0; i < 8; i++) {
            Vec3 side = Vec3.directionFromRotation(0, i * 45);
            if (!Ground.safeBelow(memory, bot.position().add(side.scale(1.2)))) away = away.subtract(side);
            else if (!Ground.safeBelow(memory, bot.position().add(side.scale(2.4)))) away = away.subtract(side.scale(0.4));
        }
        if (away.length() < 0.5) return way;
        Vec3 both = way.add(away.normalize());
        return both.length() < 0.3 ? Vec3.ZERO : both.normalize();
    }

    /** In shallow water it stands on the bottom, where digging is not slowed down, unless it has to get out. */
    private boolean canStandInWater(Memory memory) {
        if (lean != null) return false;
        // Under water it can still dig from the bottom for as long as its air lasts.
        if (bot.isEyeInFluid(FluidTags.WATER) && (hold == null || bot.getAirSupply() < ENOUGH_AIR)) return false;
        if (memory.kind(bot.getBlockX(), bot.getBlockY() - 1, bot.getBlockZ()) != Cells.SOLID) return false;
        return hold != null || arrived() || route.get(next).y() <= bot.getBlockY();
    }

    private boolean canSprint() {
        return bot.getFoodData().getFoodLevel() > 6 && !bot.isInWater() && !bot.isUsingItem()
                && (!bot.horizontalCollision || bot.minorHorizontalCollision);
    }

    private void skipReached(Memory memory) {
        Vec3 pos = bot.position();
        // Cutting a corner can pass several steps at once.
        int last = Math.min(route.size() - 1, next + LOOK_AHEAD_STEPS);
        for (int i = next; i <= last; i++) {
            Route.Step step = route.get(i);
            // Without its floor it is not there yet.
            if (step.place() && memory.kind(step.x(), step.y() - 1, step.z()) != Cells.SOLID) last = i - 1;
        }
        for (int i = last; i >= next; i--) {
            Route.Step step = route.get(i);
            Vec3 offset = step.pos().subtract(pos);
            boolean leapNext = i + 1 < route.size() && route.get(i + 1).move() == Route.Move.GAP;
            // The last step has to be reached properly: something is going to be done from there.
            double close = leapNext ? 0.3 : i == route.size() - 1 ? 0.35 : 0.7;
            if (offset.horizontalDistance() > close || Math.abs(offset.y) > (bot.isInWater() ? 1.3 : 0.7) || !bot.onGround() && !bot.isInWater()) continue;
            next = i + 1;
            return;
        }
    }

    private void countProgress() {
        if (!crossingGap()) {
            runUps = 0;
            linedUp = false;
        }
        if (anchor.distanceTo(bot.position()) > 0.9) {
            anchor = bot.position();
            ticksWithoutProgress = 0;
        } else {
            ticksWithoutProgress++;
        }
    }

    /** The farthest step it can walk to in a straight line. */
    private Vec3 target(Memory memory) {
        int last = next;
        while (last + 1 < route.size() && last - next < LOOK_AHEAD_STEPS && route.get(last).move() == Route.Move.WALK
                && route.get(last + 1).move() == Route.Move.WALK && !route.get(last + 1).place()) last++;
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

    /** Too slow for the jump: it goes back a bit first, if there is room for that. */
    private boolean needsRunUp(Memory memory, Vec3 along) {
        Route.Step takeOff = previousStep();
        if (takeOff == null) return backing = false;
        double past = bot.position().subtract(takeOff.pos()).dot(along), speed = bot.getDeltaMovement().dot(along);
        if (backing) {
            boolean room = Ground.safeBelow(memory, bot.position().add(along.scale(-0.7)))
                    && Ground.straight(memory, bot.position(), bot.position().add(along.scale(-0.7)), BODY, false);
            if (past < -RUN_UP || !room) backing = false;
        } else if (past > 0.2 && speed < LEAP_SPEED && ++runUps <= 3) {
            backing = true;
        }
        return backing;
    }

    /** At the edge, and moving the right way. */
    private boolean readyToLeap(Vec3 along) {
        // The start counts as well: without it, a route that begins with a jump had it jump right away, wherever it stood.
        if (previousStep() == null) return true;
        Vec3 takeOff = previousStep().pos();
        // The body stands on the edge until 0.8 past the middle, and the tick after this one must not be too late.
        return bot.position().subtract(takeOff).dot(along) + Math.max(0.1, bot.getDeltaMovement().dot(along) * 1.3) > 0.7;
    }

    /** Wherever a jump may take it, there is ground. */
    private boolean safeToHop(Memory memory, Vec3 way) {
        Vec3 drift = bot.position().add(bot.getDeltaMovement().multiply(HOP_DRIFT, 0, HOP_DRIFT));
        return Ground.safeBelow(memory, drift) && Ground.safeBelow(memory, drift.add(way)) && Ground.safeBelow(memory, bot.position().add(way.scale(0.6)));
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

    /** Right under a ceiling a jump is over in no time, and each one gives a new push, so it jumps all the time. */
    private boolean underLowCeiling(Memory memory, Vec3 along) {
        if (!bot.isSprinting() || !bot.onGround()) return false;
        for (double ahead = 0; ahead <= LOW_LANDING; ahead += LOW_LANDING / 2) {
            BlockPos head = BlockPos.containing(bot.position().add(along.scale(ahead)).add(0, 2.1, 0));
            if (memory.kind(head.getX(), head.getY(), head.getZ()) != Cells.SOLID) return false;
        }
        Vec3 landing = bot.position().add(along.scale(LOW_LANDING));
        return Ground.safeBelow(memory, landing) && Ground.straight(memory, bot.position(), landing, BODY, false);
    }

    /** Sprint-jumping, in bursts like the player does, wherever the ground ahead is level and clear. */
    private boolean hop(Memory memory, Vec3 along, double length) {
        if (--hopSwitch < 0) {
            hopping = !hopping;
            hopSwitch = hopping ? 60 + random.nextInt(100) : 10 + random.nextInt(40);
        }
        if (underLowCeiling(memory, along)) return true;
        if (!hopping || !bot.isSprinting() || bot.getDeltaMovement().horizontalDistance() < 0.12) return false;
        return length >= LANDING_ROOM && Ground.straight(memory, bot.position(), bot.position().add(along.scale(LANDING_ROOM)), BODY, true);
    }
}
