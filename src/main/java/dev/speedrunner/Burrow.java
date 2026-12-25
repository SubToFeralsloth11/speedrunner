package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Hunts endermen from a burrow: it looks some of them in the eyes and waits for them at the end of a tunnel two blocks high. They
 * are three blocks tall, so they get stuck in front of it, where it can hit their legs and they cannot reach it.
 *
 * <p>Seen from the side, with the ground at 0, it stands at 5:
 * <pre>
 *   0 _
 *     1|_         ____ ground
 *        2|_     |
 *           3 4 5|
 * </pre>
 */
final class Burrow extends Activity {
    private static final int LENGTH = 5, DEPTH = 3, SEARCH = 14, REUSE = 26, USES = 30, IN_VAIN = 6;
    private static final double SEEN_FROM = 48;
    private static final float HEALED = 18;
    private static final int LURE_TICKS = 1200, NOBODY_CAME = 700, AFTER_THE_LAST = 60;

    private enum Phase { DIG, LURE, WAIT }

    private final BlockPos start;
    private final Direction way;
    private Phase phase = Phase.DIG;
    private int uses;
    private boolean arrived;
    private int since, dug, lastFight;

    private Burrow(Brain brain, BlockPos start, Direction way) {
        super(brain);
        this.start = start;
        this.way = way;
    }

    /** The nearest place for one, or null. The last one is good for a few times. */
    static Burrow near(Brain brain) {
        Memory memory = brain.memory();
        Burrow last = brain.burrow();
        if (last != null && last.isGood()) {
            Burrow again = new Burrow(brain, last.start, last.way);
            again.uses = last.uses + 1;
            brain.burrow(again);
            return again;
        }
        for (BlockPos pos : BlockPos.withinManhattan(brain.bot.blockPosition(), SEARCH, 5, SEARCH)) {
            if (memory.kind(pos.getX(), pos.getY(), pos.getZ()) != Cells.OPEN || memory.kind(pos.getX(), pos.getY() - 1, pos.getZ()) != Cells.SOLID || brain.isSkipped(pos.asLong())) continue;
            for (Direction way : Direction.Plane.HORIZONTAL) {
                Burrow burrow = new Burrow(brain, pos.immutable(), way);
                if (burrow.fits(memory)) return burrow;
            }
        }
        return null;
    }

    /** The place this many steps along. */
    private BlockPos step(int step) {
        return start.relative(way, step).below(Math.min(step, DEPTH));
    }

    private boolean fits(Memory memory) {
        for (int i = 0; i <= LENGTH + 1; i++) {
            BlockPos ground = start.relative(way, i).below();
            if (memory.kind(ground.getX(), ground.getY(), ground.getZ()) != Cells.SOLID) return false;
            if (i <= DEPTH && memory.kind(ground.getX(), ground.getY() + 1, ground.getZ()) != Cells.OPEN) return false;
            for (int side = -1; side <= 1; side++) {
                for (int down = 0; down <= DEPTH + 1; down++) {
                    BlockPos pos = ground.relative(way.getClockWise(), side).below(down);
                    byte kind = memory.kind(pos.getX(), pos.getY(), pos.getZ());
                    if (kind == Cells.DANGER || kind == Cells.WATER || kind == Cells.OPEN) return false;
                }
            }
        }
        return true;
    }

    /** What has to go for it, in this order. The stairs are open above, and the end has a roof. */
    private List<BlockPos> cells() {
        List<BlockPos> cells = new ArrayList<>();
        for (int i = 1; i <= LENGTH; i++) {
            BlockPos feet = step(i);
            int top = i <= DEPTH ? start.getY() - 1 : feet.getY() + 1;
            for (int y = top; y >= feet.getY(); y--) cells.add(feet.atY(y));
        }
        return cells;
    }

    /** Whether it is still worth going back to this one. */
    boolean isGood() {
        return uses < USES && start.closerThan(brain.bot.blockPosition(), REUSE);
    }

    /** Whether it stays where it is, whatever comes close. */
    boolean holds() {
        return phase == Phase.WAIT;
    }

    @Override
    int limit() {
        return 12000;
    }

    @Override
    State tick() {
        return switch (phase) {
            case DIG -> dig();
            case LURE -> lure();
            case WAIT -> await();
        };
    }

    private void go(Phase next) {
        phase = next;
        since = ticks();
    }

    private State dig() {
        Memory memory = brain.memory();
        List<BlockPos> cells = cells();
        while (dug < cells.size() && brain.bot.level().getBlockState(cells.get(dug)).getCollisionShape(brain.bot.level(), cells.get(dug)).isEmpty()) dug++;
        if (dug >= cells.size()) {
            if (uses == 0) brain.burrow(this);
            brain.note("  in the burrow, time " + (uses + 1));
            go(Phase.LURE);
            return State.BUSY;
        }
        BlockPos cell = cells.get(dug);
        if (dug == 0 && !arrived) {
            if (stand(start, memory)) arrived = true;
            return ticks() - since > 600 ? State.FAILED : State.BUSY;
        }
        int step = Math.abs(cell.getX() - start.getX()) + Math.abs(cell.getZ() - start.getZ());
        if (!stand(step(step - 1), memory)) return ticks() - since > 1200 ? State.FAILED : State.BUSY;
        return brain.hands.dig(cell, memory) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
    }

    /** Goes to stand there. Says whether it does. */
    private boolean stand(BlockPos place, Memory memory) {
        Vec3 middle = Vec3.atBottomCenterOf(place);
        if (brain.bot.position().distanceTo(middle) < 0.45) {
            brain.walker.legs.stay(middle);
            return true;
        }
        if (brain.walker.go(new Goals.At(place), !arrived, memory) == Walker.Result.ARRIVED) brain.walker.legs.stay(middle);
        return false;
    }

    private State lure() {
        Memory memory = brain.memory();
        // The first one is here in no time.
        boolean hit = brain.bot.getLastHurtByMob() instanceof EnderMan && brain.bot.tickCount - brain.bot.getLastHurtByMobTimestamp() < 100;
        if (angry(memory) > 0 || hit) {
            go(Phase.WAIT);
            lastFight = ticks();
            brain.note("  " + angry(memory) + " angry endermen");
            return State.BUSY;
        }
        if (ticks() - since > LURE_TICKS) {
            uses += IN_VAIN; // new ones keep coming, but not everywhere
            return State.DONE;
        }
        if (!stand(start, memory)) return State.BUSY;
        EnderMan next = null;
        for (Memory.Sighting sighting : memory.creatures().values()) {
            if (sighting.type() != EntityTypes.ENDERMAN || !(brain.visible(sighting) instanceof EnderMan enderman) || !enderman.isAlive() || enderman.isCreepy()) continue;
            if (enderman.distanceTo(brain.bot) > SEEN_FROM || !brain.bot.hasLineOfSight(enderman)) continue;
            if (next == null || enderman.distanceTo(brain.bot) < next.distanceTo(brain.bot)) next = enderman;
        }
        if (next != null) brain.hands.lookAt(next.getEyePosition(), 0.2);
        else brain.hands.lookAt(brain.bot.getEyePosition().add(Vec3.directionFromRotation(0, (ticks() - since) * 6)), 8);
        return State.BUSY;
    }

    private int angry(Memory memory) {
        int count = 0;
        for (Memory.Sighting sighting : memory.creatures().values()) {
            if (sighting.type() == EntityTypes.ENDERMAN && brain.bot.level().getEntity(sighting.id()) instanceof EnderMan enderman && enderman.isAlive()
                    && enderman.isCreepy() && enderman.distanceTo(brain.bot) < SEEN_FROM) count++;
        }
        return count;
    }

    private State await() {
        Memory memory = brain.memory();
        boolean there = stand(step(LENGTH), memory);
        EnderMan closest = null;
        for (EnderMan enderman : brain.bot.level().getEntitiesOfClass(EnderMan.class, brain.bot.getBoundingBox().inflate(4.5), enderman -> enderman.isAlive() && brain.bot.hasLineOfSight(enderman))) {
            if (closest == null || enderman.distanceTo(brain.bot) < closest.distanceTo(brain.bot)) closest = enderman;
        }
        if (there) {
            brain.hands.select(Want::isWeapon);
            // Without looking up, which would make more of them angry.
            Vec3 front = Vec3.atBottomCenterOf(step(DEPTH)).add(0, 1, 0);
            brain.hands.lookAt(closest != null ? closest.position().add(0, 0.9, 0) : front, 2);
            if (closest != null && brain.fighter.strike(closest)) lastFight = ticks();
        }
        if (closest != null) return ticks() - lastFight > NOBODY_CAME * 2 ? State.DONE : State.BUSY;
        // It is safe in here, so this is the place to eat and heal.
        var food = brain.bestFood();
        boolean hurt = brain.bot.getHealth() < HEALED;
        if (there && food != null && brain.bot.getFoodData().getFoodLevel() < (hurt ? 20 : 15)) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
            return State.BUSY;
        }
        if (there && hurt && brain.bot.getFoodData().getFoodLevel() >= 18) return State.BUSY;
        // Out there with an angry one around it would have to fight in the open.
        int quiet = ticks() - lastFight;
        return quiet > NOBODY_CAME || quiet > AFTER_THE_LAST && angry(memory) == 0 ? State.DONE : State.BUSY;
    }

    @Override
    void failed() {
        brain.skipAround(start);
    }

    @Override
    public String toString() {
        return "hunt endermen from a burrow";
    }
}
