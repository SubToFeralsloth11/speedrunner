package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Hunts endermen from under a roof of three by three blocks, two blocks high. They are almost three blocks tall, so they do not fit
 * under it and cannot reach the middle from outside, but from there it can hit their legs. It makes them angry by looking at them.
 */
final class Shelter extends Activity {
    /** The post the roof hangs on is at the first of these. Every other piece is put next to one before it, from right below it, going round. */
    private static final int[][] ROOF = {{1, 0}, {0, 0}, {0, 1}, {1, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}};
    static final int BLOCKS = 14;
    private static final int SEARCH = 20, MOST_FIXES = 7, REUSE = 28, HEIGHT = 2;
    private static final double SEEN_FROM = 52;
    /** How far it looks around from a place, in how many directions, and how steeply down. */
    private static final int VIEW = 40, DIRECTIONS = 24, VIEW_STEP = 2, TALL = 3;
    private static final double[] SLOPES = {0.03, -0.06, -0.14, -0.28};
    /** So many blocks of ground in view are worth one block of digging. An enderman in view is worth more. */
    private static final double GROUND = 40, ENDERMAN = 8, MOST_GROUND = 1600, LEAST_GROUND = 300;
    private static final int AT_ONCE = 3, BUILDING = 400, NOBODY = 800, NONE_COMES = 2600, SHOT_LATELY = 60, CLOSE = 12, CHASED = 60, COMING = 14, QUIET = 60, STEP_OUT = 3, PARTNER_FROM = 14, PARTNER_TO = 19, PARTNER_FIXES = 5, SWITCH = 240, SAFE = 3, OUT_FROM = 5, OUT_TO = 9, LOOK_AROUND = 100, REACH_IT = 260, BESIDE = 16, OTHER_LEVEL = 6, TELL = 100;
    /** How long they stay angry at most. */
    private static final int CALM = 780, GONE = 100;
    private static final float HEALED = 17, ENOUGH = 6, CROSSING = 19;
    private static final double UNDER = 1.2;

    private BlockPos middle;
    /** The middle of a second roof. An angry one that is stuck below comes to it once it is far enough away, and then it is under this one. */
    private BlockPos partner;
    private boolean paired, pairing, lookedFromBoth;
    private int pairingSince, switched = -SWITCH;
    private int since, lastSeen, lastClose, lastChased, lastAngry = -CALM;
    private BlockPos bait;
    /** Where it looks out for them from, close enough to run back, and which of those is next. */
    private List<BlockPos> lookouts;
    private int lookout, arrived = -1, stuck;
    private boolean built, left;


    private Shelter(Brain brain, BlockPos middle) {
        super(brain);
        this.middle = middle;
    }

    /** The best place close by, or the last one while that is still good. Null when there is none. */
    static Shelter near(Brain brain) {
        return near(brain, false);
    }

    /** Chased, it goes back to the last one even if that is no good for hunting. */
    static Shelter near(Brain brain, boolean chased) {
        Shelter last = brain.shelter();
        if (last != null && (last.isGood() || chased)) {
            Shelter again = new Shelter(brain, last.middle);
            again.built = last.built && again.isWhole();
            again.left = last.left && !chased;
            again.partner = last.partner;
            again.paired = last.paired;
            again.lookedFromBoth = last.lookedFromBoth;
            // The one that is closer.
            if (chased && again.hasPartner() && again.partner.distSqr(brain.bot.blockPosition()) < again.middle.distSqr(brain.bot.blockPosition())) again.swap();
            brain.shelter(again);
            return again;
        }
        Memory memory = brain.memory();
        BlockPos feet = brain.bot.blockPosition(), best = null;
        double bestCost = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.withinManhattan(feet, SEARCH, 6, SEARCH)) {
            double cost = pos.distManhattan(feet) * 0.4;
            if (chased && cost >= bestCost || brain.isSkipped(pos.asLong())) continue;
            // Endermen do not get up on the giant fungi.
            if (brain.bot.level().getBlockState(pos.below()).is(BlockTags.WART_BLOCKS)) continue;
            int fixes = fixes(memory, pos);
            if (fixes > MOST_FIXES) continue;
            cost += fixes;
            if (!chased) {
                if (nearDanger(memory, pos)) continue;
                if (cost - MOST_GROUND / GROUND - ENDERMAN * AT_ONCE >= bestCost) continue;
                double ground = groundInView(memory, pos);
                if (ground < LEAST_GROUND) continue;
                cost -= Math.min(ground, MOST_GROUND) / GROUND + ENDERMAN * Math.min(AT_ONCE, endermenInView(brain, pos));
            }
            if (cost >= bestCost) continue;
            bestCost = cost;
            best = pos.immutable();
        }
        if (best == null) return null;
        Shelter shelter = new Shelter(brain, best);
        brain.shelter(shelter);
        return shelter;
    }

    /** How many blocks of ground, that endermen can stand on, it would see from there, as far as it knows the place. */
    private static double groundInView(Memory memory, BlockPos middle) {
        double x = middle.getX() + 0.5, y = middle.getY() + 1.62, z = middle.getZ() + 0.5, ground = 0;
        for (int i = 0; i < DIRECTIONS; i++) {
            double angle = Math.PI * 2 * i / DIRECTIONS, dx = Math.cos(angle), dz = Math.sin(angle);
            long seen = 0;
            for (double slope : SLOPES) {
                for (int far = VIEW_STEP; far <= VIEW; far += VIEW_STEP) {
                    int bx = Mth.floor(x + dx * far), by = Mth.floor(y + slope * far), bz = Mth.floor(z + dz * far);
                    if (memory.kind(bx, by, bz) != Cells.OPEN) break;
                    for (int down = 1; down <= TALL; down++) if (memory.kind(bx, by - down, bz) == Cells.SOLID) seen |= 1L << far;
                }
            }
            for (int far = VIEW_STEP; far <= VIEW; far += VIEW_STEP) if ((seen >> far & 1) != 0) ground += far * VIEW_STEP * Math.PI * 2 / DIRECTIONS;
        }
        return ground;
    }

    /** How many of the endermen it saw lately it would see from there. */
    private static int endermenInView(Brain brain, BlockPos middle) {
        int count = 0;
        Vec3 eyes = Vec3.atBottomCenterOf(middle).add(0, 1.62, 0);
        for (Memory.Sighting sighting : brain.memory().creatures().values()) {
            if (sighting.type() != EntityTypes.ENDERMAN) continue;
            Vec3 way = sighting.pos().add(0, 2.5, 0).subtract(eyes);
            double length = way.length();
            if (length > VIEW) continue;
            boolean clear = true;
            for (double far = 1; far < length && clear; far++) {
                BlockPos at = BlockPos.containing(eyes.add(way.scale(far / length)));
                clear = brain.memory().kind(at.getX(), at.getY(), at.getZ()) == Cells.OPEN;
            }
            if (clear) count++;
        }
        return count;
    }

    boolean isGood() {
        return !left && middle.closerThan(brain.bot.blockPosition(), REUSE);
    }

    /** There is nobody here. It is still good to run back to. */
    void leave() {
        left = true;
    }

    /** How much has to be dug or filled to have room there. */
    private static int fixes(Memory memory, BlockPos middle) {
        int fixes = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int y = -1; y <= HEIGHT; y++) {
                    byte kind = memory.kind(middle.getX() + dx, middle.getY() + y, middle.getZ() + dz);
                    if (kind == Cells.DANGER || kind == Cells.WATER) return Integer.MAX_VALUE;
                    boolean right = kind == (y < 0 ? Cells.SOLID : Cells.OPEN);
                    if (dx == 0 && dz == 0 && y <= 0 && !right) return Integer.MAX_VALUE;
                    if (!right && ++fixes > MOST_FIXES) return fixes;
                }
            }
        }
        // Not right at a drop: they knock it back a little on the way.
        for (int[] far : new int[][] {{3, 0}, {-3, 0}, {0, 3}, {0, -3}}) {
            boolean ground = false;
            for (int down = -2; down <= 3; down++) ground |= memory.kind(middle.getX() + far[0], middle.getY() - down, middle.getZ() + far[1]) == Cells.SOLID;
            if (!ground) fixes += 2;
        }
        return fixes;
    }

    /** Whether it stays where it is, whatever comes close. */
    boolean holds() {
        // From afar it can be hit in here as well.
        LivingEntity attacker = brain.bot.getLastHurtByMob();
        boolean shot = attacker != null && !(attacker instanceof EnderMan) && brain.bot.tickCount - brain.bot.getLastHurtByMobTimestamp() < SHOT_LATELY;
        return built && !pairing && !shot;
    }

    @Override
    int limit() {
        return 24000;
    }

    @Override
    State tick() {
        // Out in the open they are faster than it is. Under the roof they cannot get to it.
        if (!isUnderIt() && brain.fighter.duelEnderman()) return State.BUSY;
        if (built) {
            State pair = pair();
            if (pair != null) return pair;
        }
        if (built && !isWhole()) return State.DONE; // blown up
        if (built && brain.count(Want::isWeapon) == 0 && ticks() - lastAngry > GONE) return State.DONE; // the last axe broke
        if (built) return hunt();
        if (ticks() > BUILDING) return State.FAILED;
        State state = build();
        if (state != State.DONE) return state;
        built = true;
        since = lastSeen = lastClose = lastChased = ticks();
        brain.note("  under its roof, with " + Math.round(groundInView(brain.memory(), middle)) + " blocks of ground in view");
        return State.BUSY;
    }

    private boolean isUnderIt() {
        return built && !pairing && Math.abs(brain.bot.getY() - middle.getY()) < 0.6 && brain.bot.position().subtract(Vec3.atBottomCenterOf(middle)).horizontalDistance() < UNDER && isWhole();
    }

    private boolean isWhole() {
        return isWhole(middle);
    }

    private boolean hasPartner() {
        return partner != null && !pairing && isWhole(partner);
    }

    private void swap() {
        BlockPos from = middle;
        middle = partner;
        partner = from;
        bait = null;
        lookouts = null;
        arrived = -1;
    }

    /** Flat ground as far away as it takes for them to come after it, or null. */
    private BlockPos partnerPlace() {
        Memory memory = brain.memory();
        BlockPos best = null;
        double least = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(middle.offset(-PARTNER_TO, -3, -PARTNER_TO), middle.offset(PARTNER_TO, 3, PARTNER_TO))) {
            double far = Math.sqrt(pos.distSqr(middle));
            if (far < PARTNER_FROM || far > PARTNER_TO || brain.isSkipped(pos.asLong()) || brain.bot.level().getBlockState(pos.below()).is(BlockTags.WART_BLOCKS)) continue;
            int fixes = fixes(memory, pos);
            double cost = fixes + Math.abs(pos.getY() - middle.getY());
            if (fixes > PARTNER_FIXES || cost >= least || nearDanger(memory, pos)) continue;
            least = cost;
            best = pos.immutable();
        }
        return best;
    }

    /** Puts up the second roof while there is nobody after it. Null when there is nothing to do for that. */
    private State pair() {
        if (paired) return null;
        boolean calm = brain.bot.getHealth() >= HEALED && brain.bot.level().getEntitiesOfClass(EnderMan.class, brain.bot.getBoundingBox().inflate(SEEN_FROM), e -> e.isAlive() && e.isCreepy()).isEmpty();
        if (!pairing) {
            if (!calm || brain.hands.spareBlocks() < BLOCKS) return null;
            partner = partnerPlace();
            if (partner == null) {
                paired = true;
                return null;
            }
            pairing = true;
            pairingSince = ticks();
            swap();
        }
        State state = calm && ticks() - pairingSince < BUILDING * 2 ? build() : State.FAILED;
        if (state == State.BUSY) return state;
        pairing = false;
        since = lastSeen = lastClose = lastChased = ticks();
        if (state == State.DONE) {
            paired = true;
            brain.note("  has a second roof");
            return State.BUSY;
        }
        // Back to the first one.
        BlockPos failed = middle;
        swap();
        partner = null;
        if (calm) brain.skipAround(failed);
        return State.BUSY;
    }

    private boolean isWhole(BlockPos middle) {
        for (int[] roof : ROOF) if (!isFull(middle.offset(roof[0], HEIGHT, roof[1]))) return false;
        return true;
    }

    /** Whether it can still get back under it when something attacks it. */
    boolean isClose() {
        return built && (!pairing && middle.closerThan(brain.bot.blockPosition(), CLOSE) && isWhole() || hasPartner() && partner.closerThan(brain.bot.blockPosition(), CLOSE));
    }

    private boolean isFull(BlockPos pos) {
        return !brain.bot.level().getBlockState(pos).getCollisionShape(brain.bot.level(), pos).isEmpty();
    }

    private State build() {
        Memory memory = brain.memory();
        // First it has to have walked there and seen the place.
        if (brain.bot.position().distanceTo(Vec3.atBottomCenterOf(middle)) > 4) return go(middle, memory);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                boolean post = dx == ROOF[0][0] && dz == ROOF[0][1];
                for (int y = -1; y < HEIGHT; y++) {
                    BlockPos pos = middle.offset(dx, y, dz);
                    if (y < 0 && !isFull(pos)) return at(middle, memory) ? of(brain.hands.place(pos, Hands::isSpare, memory)) : State.BUSY;
                    if (y >= 0 && !post && isFull(pos)) return at(middle, memory) ? of(brain.hands.dig(pos, memory)) : State.BUSY;
                }
            }
        }
        for (int i = 0; i < ROOF.length; i++) {
            BlockPos roof = middle.offset(ROOF[i][0], HEIGHT, ROOF[i][1]);
            if (isFull(roof)) continue;
            if (i > 0) return at(roof.below(HEIGHT), memory) ? of(brain.hands.place(roof, Hands::isSpare, memory)) : State.BUSY;
            // In the middle of a jump it is still there.
            boolean jumping = !brain.bot.onGround() && brain.bot.position().distanceTo(Vec3.atBottomCenterOf(middle)) < 1.6;
            if (!jumping && !at(middle, memory)) return State.BUSY;
            if (jumping) brain.walker.legs.stay(Vec3.atBottomCenterOf(middle));
            for (int y = 0; y < HEIGHT; y++) if (!isFull(roof.below(HEIGHT - y))) return of(brain.hands.place(roof.below(HEIGHT - y), Hands::isSpare, memory));
            // On top of the post it can only put something while it jumps.
            brain.walker.legs.jump();
            brain.hands.select(Hands::isSpare);
            brain.hands.lookAt(Vec3.atBottomCenterOf(roof).add(-0.2 * ROOF[0][0], 0, 0), 3);
            return brain.bot.getEyeY() > roof.getY() + 0.25 ? of(brain.hands.place(roof, Hands::isSpare, memory)) : State.BUSY;
        }
        if (!at(middle, memory)) return State.BUSY;
        // The roof stays up without its post, and behind that one could stand where it neither sees nor reaches it.
        for (int y = HEIGHT - 1; y >= 0; y--) {
            BlockPos post = middle.offset(ROOF[0][0], y, ROOF[0][1]);
            if (isFull(post)) return of(brain.hands.dig(post, memory));
        }
        return State.DONE;
    }

    private static State of(Hands.Result result) {
        return result == Hands.Result.FAILED ? State.FAILED : State.BUSY;
    }

    private boolean lookOut(BlockPos place, Memory memory) {
        if (brain.bot.position().distanceTo(Vec3.atBottomCenterOf(place)) < 1.5) {
            brain.walker.legs.stay(Vec3.atBottomCenterOf(place));
            return true;
        }
        if (brain.walker.go(new Goals.At(place), false, memory) == Walker.Result.BLOCKED) {
            lookouts = lookouts.stream().filter(other -> !other.equals(place)).toList();
            arrived = -1;
        }
        return false;
    }

    /** Whether it is back under the roof before that one gets there. They run faster than it does. */
    private boolean hasTime(EnderMan enderman) {
        double home = brain.bot.position().distanceTo(Vec3.atBottomCenterOf(middle));
        return home < STEP_OUT + 1 || enderman.position().distanceTo(Vec3.atBottomCenterOf(middle)) > home * 1.5 + 4 && enderman.distanceTo(brain.bot) > home * 1.5 + 4;
    }

    private State go(BlockPos place, Memory memory) {
        return brain.walker.go(new Goals.At(place), true, memory) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
    }

    /** Steps over to there. Says whether it is there. */
    private boolean at(BlockPos place, Memory memory) {
        Vec3 spot = Vec3.atBottomCenterOf(place), way = spot.subtract(brain.bot.position()).multiply(1, 0, 1);
        if (way.length() < 0.22 && brain.bot.onGround()) {
            brain.walker.legs.stay(spot);
            return true;
        }
        // Not across a corner, where the post may be.
        if (Math.abs(way.x) > 0.5 && Math.abs(way.z) > 0.5) spot = spot.add(0, 0, -way.z);
        if (way.length() < 2.9 && Math.abs(spot.y - brain.bot.getY()) < 0.6) brain.walker.legs.stay(spot);
        else go(place, memory);
        return false;
    }

    /** Its eyes are hidden by the roof when it stands right next to it. */
    private boolean seesLegs(EnderMan enderman) {
        return brain.bot.level().clip(new ClipContext(brain.bot.getEyePosition(), enderman.position().add(0, 1, 0), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, brain.bot)).getType() == HitResult.Type.MISS;
    }

    /** Somewhere next to it with flat ground, or null. */
    private BlockPos outside(Memory memory) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            boolean good = true;
            for (int far = 1; far <= STEP_OUT && good; far++) {
                BlockPos pos = middle.relative(side, far);
                good = !isFull(pos) && !isFull(pos.above()) && isFull(pos.below());
                for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) for (int y = -2; y <= 0; y++) good &= memory.kind(pos.getX() + dx, pos.getY() + y, pos.getZ() + dz) != Cells.DANGER;
            }
            if (good) return middle.relative(side, STEP_OUT);
        }
        return null;
    }

    /** The place with the best view on each side of it. */
    private List<BlockPos> lookouts(Memory memory) {
        BlockPos[] best = new BlockPos[4];
        double[] most = {LEAST_GROUND, LEAST_GROUND, LEAST_GROUND, LEAST_GROUND};
        for (BlockPos pos : BlockPos.betweenClosed(middle.offset(-OUT_TO, -3, -OUT_TO), middle.offset(OUT_TO, 3, OUT_TO))) {
            double far = Math.sqrt(pos.distSqr(middle));
            if (far < OUT_FROM || far > OUT_TO || brain.isSkipped(pos.asLong())) continue;
            if (memory.kind(pos.getX(), pos.getY() - 1, pos.getZ()) != Cells.SOLID) continue;
            boolean room = true;
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                for (int y = 0; y < HEIGHT; y++) room &= memory.kind(pos.getX() + dx, pos.getY() + y, pos.getZ() + dz) == Cells.OPEN;
                room &= memory.kind(pos.getX() + dx, pos.getY() - 1, pos.getZ() + dz) == Cells.SOLID;
            }
            if (!room || nearDanger(memory, pos)) continue;
            int dx = pos.getX() - middle.getX(), dz = pos.getZ() - middle.getZ(), side = Math.abs(dx) > Math.abs(dz) ? dx > 0 ? 0 : 2 : dz > 0 ? 1 : 3;
            double ground = groundInView(memory, pos);
            if (ground <= most[side]) continue;
            most[side] = ground;
            best[side] = pos.immutable();
        }
        return Stream.of(best).filter(Objects::nonNull).toList();
    }

    private static boolean nearDanger(Memory memory, BlockPos pos) {
        for (BlockPos near : BlockPos.betweenClosed(pos.offset(-SAFE, -2, -SAFE), pos.offset(SAFE, 2, SAFE))) if (memory.kind(near.getX(), near.getY(), near.getZ()) == Cells.DANGER) return true;
        return false;
    }

    /** It goes round them, and looks around at each. Null when it is to stay close. */
    private BlockPos nextLookout(Memory memory) {
        if (lookouts == null) lookouts = lookouts(memory);
        if (lookouts.isEmpty()) return null;
        BlockPos place = lookouts.get(lookout % lookouts.size());
        boolean there = brain.bot.position().distanceTo(Vec3.atBottomCenterOf(place)) < 1.5;
        if (arrived < 0) arrived = ticks();
        if (there && ticks() - arrived > LOOK_AROUND || ticks() - arrived > REACH_IT) {
            lookout++;
            arrived = -1;
        }
        return place;
    }

    /** Right below or above it, where it stays without getting to it. */
    private boolean isStuck(EnderMan enderman) {
        return enderman.closerThan(brain.bot, BESIDE) && Math.abs(enderman.getY() - brain.bot.getY()) > OTHER_LEVEL && !brain.bot.hasLineOfSight(enderman);
    }

    private State hunt() {
        Memory memory = brain.memory();
        // From outside it sees more of them, and those that wait for it come. Then it is back under in half a second.
        boolean chased = brain.bot.getLastHurtByMob() instanceof EnderMan && brain.bot.tickCount - brain.bot.getLastHurtByMobTimestamp() < CHASED;
        for (EnderMan enderman : brain.bot.level().getEntitiesOfClass(EnderMan.class, brain.bot.getBoundingBox().inflate(COMING), e -> e.isAlive() && e.isCreepy())) chased |= brain.bot.hasLineOfSight(enderman);
        if (chased) lastChased = ticks();
        if (bait == null) bait = outside(memory);
        boolean out = bait != null && ticks() - switched > SWITCH / 2 && ticks() - lastChased > QUIET && ticks() - lastClose > QUIET && brain.bot.getHealth() >= HEALED;
        BlockPos far = out && stuck == 0 && ticks() - lastAngry > QUIET ? nextLookout(memory) : null;
        boolean there = far != null ? lookOut(far, memory) : at(out && ticks() - lastAngry > QUIET || out && bait.closerThan(brain.bot.blockPosition(), 3) ? bait : middle, memory);
        EnderMan close = null, next = null;
        int angry = 0;
        stuck = 0;
        for (EnderMan enderman : brain.bot.level().getEntitiesOfClass(EnderMan.class, brain.bot.getBoundingBox().inflate(4), EnderMan::isAlive)) {
            if (seesLegs(enderman) && (close == null || enderman.distanceTo(brain.bot) < close.distanceTo(brain.bot))) close = enderman;
        }
        for (Memory.Sighting sighting : memory.creatures().values()) {
            if (sighting.type() != EntityTypes.ENDERMAN || !(brain.bot.level().getEntity(sighting.id()) instanceof EnderMan enderman) || !enderman.isAlive() || enderman.distanceTo(brain.bot) > SEEN_FROM) continue;
            if (enderman.isCreepy()) {
                if (isStuck(enderman)) stuck++;
                else angry++;
            }
            else if (brain.visible(sighting) != null && brain.bot.hasLineOfSight(enderman) && hasTime(enderman) && (next == null || enderman.distanceTo(brain.bot) < next.distanceTo(brain.bot))) next = enderman;
        }
        if ((ticks() - since) % TELL == 0) {
            var around = brain.bot.level().getEntitiesOfClass(EnderMan.class, brain.bot.getBoundingBox().inflate(SEEN_FROM), EnderMan::isAlive);
            brain.note("  hunting: " + around.size() + " around, " + around.stream().filter(e -> brain.bot.hasLineOfSight(e)).count() + " not hidden, levels " + around.stream().map(e -> e.getBlockY() - middle.getY() + "/" + Math.round(e.distanceTo(brain.bot)) + (e.isCreepy() ? "!" : "")).toList() + ", sees " + (next == null ? "none" : "one at " + Math.round(next.distanceTo(brain.bot))) + ", angry " + angry + ", close " + (close != null) + (there ? far != null ? ", on the lookout" : out ? ", outside" : ", inside" : ", on the way"));
        }
        if (close != null || next != null || angry > 0) lastSeen = ticks();
        if (angry > 0) lastAngry = ticks();
        if (close != null) {
            lastClose = ticks();
            lookedFromBoth = false;
            brain.hands.select(Want::isWeapon);
            brain.hands.lookAt(close.position().add(0, 1, 0), 2);
            brain.fighter.strike(close);
            return State.BUSY;
        }
        var food = brain.bestFood();
        boolean hurt = brain.bot.getHealth() < HEALED;
        if (there && food != null && brain.bot.getFoodData().getFoodLevel() < (hurt ? 20 : 15)) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
            return State.BUSY;
        }
        if (stuck > 0 && angry == 0 && brain.bot.getHealth() >= CROSSING && hasPartner()) {
            lastSeen = ticks();
            if (ticks() - switched > SWITCH) {
                switched = lastChased = ticks();
                swap();
                brain.note("  over to its other roof, so that the angry one below comes there");
                return State.BUSY;
            }
        }
        // What they dropped, once there is nobody around.
        if (ticks() - lastAngry > GONE && brain.strategy().seesPearl()) return State.DONE;
        if (next != null && angry < AT_ONCE && (!hurt || there && far == null && !out && brain.bot.getHealth() >= ENOUGH)) brain.hands.lookAt(next.getEyePosition(), 0.2);
        else if (there || far == null) brain.hands.lookAt(brain.bot.getEyePosition().add(Vec3.directionFromRotation(4, (ticks() - since) * 4)), 8);
        // One that teleported away comes back as long as it is angry.
        if (ticks() - lastAngry < CALM && ticks() - lastClose < NONE_COMES) return State.BUSY;
        // It may see some that cannot get here.
        if (ticks() - lastSeen < NOBODY && ticks() - lastClose < NONE_COMES) return State.BUSY;
        if (hasPartner() && !lookedFromBoth && !hurt) {
            // From the other one it sees other places.
            lookedFromBoth = true;
            switched = lastChased = lastSeen = lastClose = ticks();
            swap();
            return State.BUSY;
        }
        brain.huntElsewhere();
        return State.DONE;
    }

    @Override
    void failed() {
        brain.skipAround(middle);
        brain.shelter(null);
    }

    @Override
    public String toString() {
        return "hunt endermen from under a roof";
    }
}
