package dev.speedrunner;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Deque;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Runs everything once a tick: look, react to danger, carry on with what it was doing, and move the mouse and the keys. */
final class Brain {
    /** The player looks 27 degrees down while running, 10 to 48 at the extremes. */
    private static final double RUN_PITCH = 27, RUN_PITCH_SPREAD = 11;
    private static final int SKIP_TICKS = 2400, SKIP_FAR_TICKS = 9600;
    private static final int SEEN_RECENTLY = 8;
    /** After an order it does not use up what it got right away. */
    private static final int REST_TICKS = 100;
    private static final int LOOK_AROUND_TICKS = 45, LOOK_AROUND_EVERY = 40;
    private static final Set<EntityType<?>> LEFT_ALONE = Set.of(EntityTypes.ENDERMAN, EntityTypes.ZOMBIFIED_PIGLIN);

    /** Creatures it can outrun. */
    private static final Set<EntityType<?>> SLOW = Set.of(EntityTypes.ZOMBIE, EntityTypes.HUSK, EntityTypes.ZOMBIE_VILLAGER, EntityTypes.CREEPER, EntityTypes.WITCH);
    /** A shorter fall costs a heart or two, and that is cheaper than losing the bucket. */
    private static final double WORTH_A_CLUTCH = 6.5;
    private static final int TURN_TICKS = 12, GET_WATER_BACK = 200, WORTH_PUTTING_OUT = 30, UNDER_FIRE = 100, DEADLY_DROP = 12, TURN_ROUND = 7, HEARING = 8, NOTICED_LATELY = 60;
    private static final double CLOSE = 5, ARMS_LENGTH = 4;
    private static final float RETREAT = 9, REST_BELOW = 12, RETREAT_FROM_BLAZE = 8, REST_BELOW_IN_NETHER = 15;
    /** Degrees to stay away from the eyes of an enderman, on top of what it notices. */
    private static final double PAST_EYES = 4;
    /** How long closing one hole may take. */
    private static final int PLUG_TICKS = 40;
    /** How close to a landmark counts as there. */
    private static final int THERE = 12;
    /** For a flooded tunnel: how deep it has to be, how long it is stuck before it does something, and for how long it tries. */
    private static final int UNDERGROUND = 8, WET_TICKS = 50, PLUGGING_TICKS = 400;
    /** Below the first it goes home through the portal, when that is close enough, and above the last it changes its mind. */
    private static final float GO_HOME = 16, READY_AGAIN = 19;
    private static final double CLOSE_BLAZE = 2.5;
    private static final int PEARL_COSTS = 6, PEARL_SPARES = 4, PEARL_FLIES = 40;
    private int pearlThrown = -PEARL_FLIES;
    private static final int HOME_RANGE = 70, BACK_TO_PIT = 12, INTO_PIT = 14, NO_WAY_BACK = 7;
    private static final int LITTLE_AIR = 160, PLENTY_OF_AIR = 280;

    final BotPlayer bot;
    final Hands hands;
    final Walker walker;
    final Fighter fighter;
    final RandomSource random = RandomSource.create();
    /** The direction it last chose to explore in. */
    double heading;
    boolean headingBlocked;

    private final Eyes eyes;
    private final Mouse mouse = new Mouse();
    private final Strategy strategy;
    private final Volleys volleys;
    private final Snowballs snowballs;
    private final Landmarks landmarks;
    private final Map<ResourceKey<Level>, Memory> memories = new HashMap<>();
    private final Long2LongOpenHashMap skipped = new Long2LongOpenHashMap();
    private final Set<UUID> ignored = new HashSet<>();
    /** Furnaces it filled and did not empty yet, and how often it went back to each. */
    private final Map<BlockPos, Integer> furnaces = new LinkedHashMap<>();
    private final Map<BlockPos, BlockPos> stoodAt = new HashMap<>();
    private static final int MOST_RETURNS = 3;
    private final Set<UUID> missed = new HashSet<>();
    private final Map<String, Integer> milestones = new LinkedHashMap<>();
    /** -Dspeedrunner.diary=true prints it. */
    private Consumer<String> diary = Boolean.getBoolean("speedrunner.diary") ? line -> System.out.println("[diary] " + line) : line -> {};

    private Activity activity;
    private Order order;
    private PortalSite portal;
    private int restUntil, cornered;
    private Activity ordered;
    private int clutches;
    private LivingEntity foe;
    private String death;
    private int deaths, failedTrips;
    private final Deque<Lost> lost = new ArrayDeque<>();
    private BlockPos goal;
    private boolean onlyWalks;
    private int failures;
    private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap failedAt = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private static final int STUCK_RANGE = 12, STUCK_TICKS = 4800, STUCK_FAILURES = 6, LEAVE_BLOCKS = 40;
    private BlockPos stuckAt;
    private int stuckSince, stuckFailures;
    private boolean hadPickaxe;
    private int surfaceHeight = 64;
    /** Where it poured out water to land in. */
    private BlockPos ownWater;
    private int ownWaterTicks;
    /** Where the block goes that it means to land on. */
    private BlockPos landing, ledge;
    private static final int STANDOFF_TICKS = 300, STANDOFF_OVER = 1200;
    private static final double IN_ITS_FACE = 3, STANDOFF_AREA = 5;
    private final java.util.Map<UUID, Integer> standoffs = new java.util.HashMap<>();
    private Vec3 standoffAt;
    private int standoffSince;
    private float standoffHealth;
    private boolean inLava, goingHome;
    /** Where it is keeping lava out. */
    private BlockPos plugging;
    private int pluggingSince;
    private Shelter shelter;
    private BlockPos pit;
    private Vec3 dropTo;
    private int huntingPlace;
    private boolean atHuntingPlace;
    /** Where it came out in the Nether. */
    private BlockPos portalThere;
    private Vec3 wetSpot;
    private int wetSince;
    private LivingEntity heard;
    private UUID lastHit;
    private int heardUntil;
    private Direction landingSide;
    private double pitch = RUN_PITCH;
    private int nextPitch;
    private Vec3 glance;
    private int glanceUntil, nextGlance;
    private boolean flooded;
    private Vec3 lookedAround;
    private int lookAroundUntil;
    private double lookAroundYaw;
    private ResourceKey<Level> dimension;
    private Vec3 lastPos, lastAir;

    Brain(BotPlayer bot) {
        this.bot = bot;
        eyes = new Eyes(bot);
        hands = new Hands(bot);
        walker = new Walker(bot, hands);
        fighter = new Fighter(this);
        strategy = new Strategy(this);
        volleys = new Volleys(this);
        snowballs = new Snowballs(this);
        landmarks = new Landmarks(bot.level().getServer().overworld().getSeed());
    }

    Memory memory() {
        return memories.computeIfAbsent(bot.level().dimension(), key -> {
            Memory memory = new Memory(key != Level.OVERWORLD);
            if (key == Level.OVERWORLD) landmarks.recall(memory);
            return memory;
        });
    }

    /** Where to write down what it does. */
    void keepDiary(Consumer<String> diary) {
        this.diary = diary;
    }

    void note(String line) {
        diary.accept(line);
    }

    void milestone(String name) {
        if (name.equals("Nether")) note("  takes along " + foodToString());
        milestones.put(name, bot.tickCount);
        note("* " + name);
    }

    void died(String how) {
        death = how;
        note("* died: " + how + ", while busy with " + doing());
        deaths++;
        // Nothing was in its pockets when it dies on the way to its things.
        boolean carried = bot.getInventory().getNonEquipmentItems().stream().anyMatch(Want::isWorthPickingUp);
        // Lava leaves nothing to go back for.
        if (carried && !bot.isInLava() && bot.level().dimension() != Level.END) lost.add(new Lost(bot.level().dimension(), bot.blockPosition()));
        if (!carried && !lost.isEmpty()) failedTrips++;
        if (order != null && !bot.comesBack()) order.died();
    }

    /** Where it died, with what it had there. */
    record Lost(ResourceKey<Level> dimension, BlockPos pos) {}

    int deaths() {
        return deaths;
    }

    void cameBack() {
        note("  back at the spawn point, death " + deaths + (lost.isEmpty() ? "" : ", its things are at " + lost.getLast().pos().toShortString()));
        hadPickaxe = false;
        foe = null;
        failures = 0;
        walker.stop();
        drop();
    }

    /** The place to go back to for its things, or null. */
    Lost lost() {
        return lost.isEmpty() ? null : lost.getLast();
    }

    /** How often it died empty-handed on the way to its things. */
    int failedTrips() {
        return failedTrips;
    }

    void forgetLost() {
        lost.removeLast();
        failedTrips = 0;
    }

    /** With empty hands it does not fight and does not go home to heal. It only wants its things. */
    private boolean isBare() {
        return !lost.isEmpty() && count(Want::isWeapon) == 0;
    }

    String death() {
        return death;
    }

    /** A milestone, the first time. */
    void reach(String name) {
        if (!reached(name)) milestone(name);
    }

    boolean reached(String name) {
        return milestones.containsKey(name);
    }

    Map<String, Integer> milestones() {
        return milestones;
    }

    /** The blaze it threw at last. */
    UUID lastHit() {
        return lastHit;
    }

    void lastHit(UUID creature) {
        lastHit = creature;
    }

    LivingEntity foe() {
        return foe;
    }

    String doing() {
        return activity == null ? "nothing" : activity.toString();
    }

    /** Null goes back to the run. */
    /** It may try that as often as it wants. */
    boolean isInMaze() {
        return goal != null && onlyWalks;
    }

    /** Finds its way there with what it sees, without breaking or placing anything. */
    void walkTo(BlockPos goal) {
        goTo(goal);
        onlyWalks = true;
    }

    void goTo(BlockPos goal) {
        this.goal = goal;
        onlyWalks = false;
        walker.forgetObstacles();
        walker.stop();
        drop();
    }

    /** Drops what it was doing for this. Null goes back to the run. */
    void order(Order order) {
        lookedAround = null; // what it was asked for may be right behind it
        this.order = order;
        restUntil = 0;
        failures = 0;
        goTo(null);
    }

    /** Where it is building a portal, or null. */
    PortalSite portal() {
        return portal;
    }

    void portal(PortalSite portal) {
        this.portal = portal;
    }

    /** The place it knows by heart and has not been to yet, across the ground. Null when there is none. */
    BlockPos landmark() {
        String name = strategy.headingFor();
        BlockPos place = name == null ? null : landmarks.find(name, name.equals(Landmarks.WARPED) ? huntingPlace : 0);
        boolean hunting = Landmarks.WARPED.equals(name);
        if (place == null || (hunting ? atHuntingPlace : !Landmarks.STRONGHOLD.equals(name) && reached("at the " + name))) return null;
        // In the Nether one place can be far above another.
        boolean level = bot.level().dimension() != Level.NETHER || !hunting || Math.abs(place.getY() - bot.getBlockY()) < THERE;
        if (level && place.atY(bot.getBlockY()).closerThan(bot.blockPosition(), THERE)) {
            if (hunting) atHuntingPlace = true;
            reach("at the " + name);
            // It still has to find the way down, and comes back for that.
            if (!name.equals(Landmarks.STRONGHOLD)) return null;
        }
        return place;
    }

    /** There are no endermen here: on to the next place it knows, or to wherever it sees one. */
    void huntElsewhere() {
        if (shelter != null) shelter.leave();
        huntingPlace++;
        atHuntingPlace = false;
    }

    /** Whether it knows enough places with endermen to go round them, instead of waiting at one. */
    boolean goesRound() {
        return landmarks.count(Landmarks.WARPED) > 5;
    }

    /** Sees an enderman from here: this is as good a place as the one it was going to. */
    void huntHere() {
        atHuntingPlace = true;
    }

    /** Where it knows this to be, or null. */
    BlockPos place(String landmark) {
        return landmarks.find(landmark, 0);
    }

    /** Where it came into the Nether, or null. */
    BlockPos portalThere() {
        return portalThere;
    }

    boolean knows(String landmark) {
        return landmarks.find(landmark, 0) != null;
    }

    Strategy strategy() {
        return strategy;
    }

    /** How many times it landed in its own water. */
    int clutches() {
        return clutches;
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

        hands.begin();
        if (bot.isSleeping() && activity instanceof Sleep) {
            walker.begin();
            act();
            return;
        }
        if (bot.tickCount % 20 == 0) {
            hands.equipShield();
            // Under its roof it wants endermen to notice it.
            hands.equipArmor(holdsPlace());
            hands.dropJunk();
        }
        walker.begin();
        if (goal != null && onlyWalks) walker.inMaze();
        if (!escapeLava(memory) && !digOutOfWall(memory) && (holdsPlace() || !turnToAttacker()) && !plugLava(memory) && !breathe() && !plugWater(memory) && !catchFall() && !catchOnWall(memory) && !goHome(memory) && !blockVolley(memory) && !snowballs.tick(memory) && !leaveFire(memory) && !putOutFire() && (holdsPlace() || runsAway() || isBare() || !takeCover(memory) && !defend(memory) && !listen()) && bot.tickCount >= lookAroundUntil) act();
        aim(memory);
        walker.legs.tick(memory, hands.wantsToSneak());
    }

    /** The nearest blaze that is close enough to beat it and that it can see, or null. */
    LivingEntity closeBlaze() {
        LivingEntity nearest = null;
        for (Blaze blaze : bot.level().getEntitiesOfClass(Blaze.class, bot.getBoundingBox().inflate(CLOSE_BLAZE))) {
            if (!blaze.isAlive() || blaze.distanceTo(bot) > CLOSE_BLAZE || !bot.hasLineOfSight(blaze)) continue;
            if (nearest == null || blaze.distanceTo(bot) < nearest.distanceTo(bot)) nearest = blaze;
        }
        return nearest;
    }

    /** On its way into the hole it does not stop for them: out there more keep coming. */
    private boolean blockVolley(Memory memory) {
        return !(activity instanceof Pit) && !(activity instanceof Farm) && !runsAway() && volleys.block(memory);
    }

    /** The bottom of the hole it heals in between two fights with blazes, or null. */
    BlockPos pit() {
        return pit;
    }

    void pit(BlockPos pit) {
        this.pit = pit;
    }

    /** The last one it built, or null. */
    Shelter shelter() {
        return shelter;
    }

    void shelter(Shelter shelter) {
        this.shelter = shelter;
    }

    private boolean runsAway() {
        return activity != null && activity.runsAway();
    }

    private boolean holdsPlace() {
        return activity instanceof Shelter shelter && shelter.holds() || activity instanceof Perch perch && perch.holds() || activity instanceof Pit pit && pit.holds() || activity instanceof Farm farm && farm.holds() || activity instanceof Shaft shaft && shaft.holds() || strategy.goesDown();
    }

    /** Somewhere new: stop and look around first. */
    private void arrive() {
        walker.stop();
        drop();
        ownWater = null;
        goingHome = false;
        if (bot.level().dimension() == Level.NETHER && bot.level().getBlockState(bot.blockPosition()).is(Blocks.NETHER_PORTAL)) portalThere = bot.blockPosition();
        if (bot.level().dimension() == Level.OVERWORLD && surfaceHeight == 64) surfaceHeight = bot.getBlockY();
        lookAround();
    }

    /**
     * Hurt in the Nether, it goes back through its portal, where nothing follows, to eat and heal. Says whether it is on its way.
     */
    private boolean goHome(Memory memory) {
        if (bot.level().dimension() != Level.NETHER || portalThere == null) return false;
        if (holdsPlace() || isBare()) return false;
        if (pit != null && !isSkipped(pit.asLong()) && pit.closerThan(bot.blockPosition(), BACK_TO_PIT) && (bestFood() != null || bot.getFoodData().getFoodLevel() >= 18)) {
            // Its hole is much closer than the portal.
            if (bot.getHealth() - bot.getRemainingFireTicks() / 20f >= INTO_PIT) return false;
            drop();
            activity = Pit.back(this);
            return false;
        }
        // Without its hole yet, but nearly there: digging it is quicker than the way back, and safer.
        BlockPos spawner = place(Landmarks.SPAWNER);
        if (pit == null && spawner != null && spawner.closerThan(bot.blockPosition(), BACK_TO_PIT) && bot.getHealth() > NO_WAY_BACK) return false;
        // Every second it still burns costs another point.
        if (bot.getHealth() - bot.getRemainingFireTicks() / 20f < GO_HOME && portalThere.closerThan(bot.blockPosition(), HOME_RANGE)) {
            if (!goingHome) note("  goes home to heal, health " + Math.round(bot.getHealth()) + ", " + (bestFood() == null ? "no food left" : "has food") + ", " + (pit == null ? "no hole" : isSkipped(pit.asLong()) ? "gave up on its hole" : "hole " + pit.distManhattan(bot.blockPosition()) + " away"));
            goingHome = true;
        }
        if (bot.getHealth() >= READY_AGAIN) goingHome = false;
        if (!goingHome) return false;
        if (!bot.level().getBlockState(portalThere).is(Blocks.NETHER_PORTAL)) {
            portalThere = null; // a ghast may have put it out
            goingHome = false;
            return false;
        }
        drop();
        if (bot.level().getBlockState(bot.blockPosition()).is(Blocks.NETHER_PORTAL)) {
            // It takes four seconds. Until then it holds on to its place.
            if (volleys.block(memory)) return true;
            walker.legs.stay(Vec3.atBottomCenterOf(bot.blockPosition()));
            LivingEntity close = nearestEnemy(memory);
            if (close == null) return true;
            hands.select(Want::isWeapon);
            hands.lookAt(close.getBoundingBox().getCenter(), 3);
            fighter.strike(close);
            return true;
        }
        if (walker.go(new Goals.At(portalThere), true, memory) != Walker.Result.BLOCKED) return true;
        goingHome = false;
        portalThere = null;
        return false;
    }

    private LivingEntity nearestEnemy(Memory memory) {
        LivingEntity nearest = null;
        for (Memory.Sighting sighting : memory.creatures().values()) {
            if (!(visible(sighting) instanceof LivingEntity creature) || !(creature instanceof Enemy) || !creature.isAlive() || LEFT_ALONE.contains(creature.getType())) continue;
            if (creature.distanceTo(bot) < CLOSE && (nearest == null || creature.distanceTo(bot) < nearest.distanceTo(bot))) nearest = creature;
        }
        return nearest;
    }

    /** Turns all the way round before it does anything else. */
    void lookAround() {
        lookAroundUntil = bot.tickCount + LOOK_AROUND_TICKS;
        lookAroundYaw = bot.getYRot();
    }

    /** Whether it has walked far enough since the last time that there may be something new behind it. */
    boolean shouldLookAround() {
        if (lookedAround != null && lookedAround.closerThan(bot.position(), LOOK_AROUND_EVERY)) return false;
        lookedAround = bot.position();
        return true;
    }

    private void drop() {
        if (activity != null) activity.end();
        activity = null;
    }

    /** Null while it waits for the player to ask for something else. */
    private Activity nextStep() {
        Activity night = strategy.night();
        if (night != null) return night;
        Activity back = strategy.fetchLost();
        if (back != null) return back;
        if (order != null) {
            ordered = order.next(bot.tickCount);
            if (ordered != null) return ordered;
            order = null;
            restUntil = bot.tickCount + REST_TICKS;
        }
        return bot.tickCount < restUntil ? null : strategy.next();
    }

    private void act() {
        if (activity == null) {
            activity = goal != null ? new Activities.Go(this, new Goals.At(goal), !onlyWalks, Integer.MAX_VALUE)
                    : strategy.goesDown() ? nextStep() // it eats and heals down there
                    : needsFood() ? new Activities.Eat(this)
                    : needsRest() ? new Activities.Rest(this)
                    : isStuckHere() ? leave() : failures > 0 && failures % 4 == 0 ? strategy.elsewhere() : nextStep();
            if (activity == null) return;
            note(activity.toString());
        }
        boolean hasPickaxe = count(Want.STONE_PICKAXE) + count(Want.IRON_PICKAXE) > 0;
        if (hadPickaxe && !hasPickaxe && goal == null) {
            hadPickaxe = false;
            note("  the pickaxe broke");
            drop();
            return;
        }
        hadPickaxe = hasPickaxe;
        Activity.State state = activity.run();
        if (state == Activity.State.BUSY) return;
        activity.end();
        if (order != null && ordered == activity) order.ended(state);
        if (state == Activity.State.FAILED) {
            note("  could not " + activity);
            activity.failed();
            failures++;
            if (stuckAt == null || !stuckAt.closerThan(bot.blockPosition(), STUCK_RANGE)) {
                stuckAt = bot.blockPosition();
                stuckSince = bot.tickCount;
                stuckFailures = 0;
            }
            stuckFailures++;
            if (failures % 4 == 0) { // nothing works from here
                walker.forgetObstacles();
                lookAround();
            }
        } else {
            failures = 0;
            if (goal != null && activity instanceof Activities.Go && (!onlyWalks || state == Activity.State.DONE)) {
                if (onlyWalks) note("  found the way");
                goal = null;
            }
        }
        activity = null;
    }

    // Danger

    /** Sand or gravel fell on its head. */
    private boolean digOutOfWall(Memory memory) {
        if (!bot.isInWall()) return false;
        // It can also be stuck with just one side of its head.
        BlockPos worst = null;
        for (BlockPos pos : BlockPos.betweenClosedStream(AABB.ofSize(bot.getEyePosition(), bot.getBbWidth() * 0.8, 1e-6, bot.getBbWidth() * 0.8)).map(BlockPos::immutable).toList()) {
            if (!bot.level().getBlockState(pos).isSuffocating(bot.level(), pos)) continue;
            if (worst == null || pos.distToCenterSqr(bot.getEyePosition()) < worst.distToCenterSqr(bot.getEyePosition())) worst = pos;
        }
        if (worst == null) return false;
        hands.dig(worst, memory);
        return true;
    }

    /** Gets out the shortest way that is not blocked. */
    private boolean escapeLava(Memory memory) {
        // Coming up for a moment is not out yet.
        if (bot.isInLava()) inLava = true;
        else if (bot.onGround() || bot.isInWater()) inLava = false;
        if (!inLava) return false;
        BlockPos next = wayOutOfLava(memory);
        Vec3 way = next == null ? Vec3.directionFromRotation(0, bot.getYRot()) : Vec3.atBottomCenterOf(next).subtract(bot.position()).multiply(1, 0, 1);
        if (next != null) hands.lookAt(Vec3.atCenterOf(next).add(0, 0.6, 0), 15);
        drop();
        walker.legs.stepOff(way.lengthSqr() < 0.01 ? Vec3.ZERO : way.normalize());
        walker.legs.alsoJump();
        return true;
    }

    /** The first cell on the way to the nearest ground that is dry, through the lava if it has to. Null when there is none. */
    private BlockPos wayOutOfLava(Memory memory) {
        BlockPos start = bot.blockPosition();
        Map<BlockPos, BlockPos> cameFrom = new HashMap<>();
        ArrayDeque<BlockPos> open = new ArrayDeque<>();
        open.add(start);
        cameFrom.put(start, start);
        while (!open.isEmpty() && cameFrom.size() < 1500) {
            BlockPos at = open.poll();
            if (!at.equals(start) && !Double.isNaN(Route.floor(memory, at.getX(), at.getY(), at.getZ()))) {
                while (!cameFrom.get(at).equals(start)) at = cameFrom.get(at);
                return at;
            }
            List<BlockPos> around = new ArrayList<>();
            for (Direction side : Direction.Plane.HORIZONTAL) {
                around.add(at.relative(side));
                if (hasRoom(memory, at.above())) around.add(at.relative(side).above());
            }
            if (isLava(memory, at)) around.add(at.above());
            around.add(at.below());
            for (BlockPos pos : around) {
                if (cameFrom.containsKey(pos) || !hasRoom(memory, pos)) continue;
                cameFrom.put(pos, at);
                open.add(pos);
            }
        }
        return null;
    }

    /** For its body, counting lava as room. */
    private static boolean hasRoom(Memory memory, BlockPos feet) {
        for (BlockPos pos : List.of(feet, feet.above())) {
            byte kind = memory.kind(pos.getX(), pos.getY(), pos.getZ());
            if (kind != Cells.OPEN && kind != Cells.WATER && !isLava(memory, pos)) return false;
        }
        return true;
    }

    private static boolean isLava(Memory memory, BlockPos pos) {
        return memory.kind(pos.getX(), pos.getY(), pos.getZ()) == Cells.DANGER && Cells.state(memory.cell(pos.getX(), pos.getY(), pos.getZ())).getBlock() == Blocks.LAVA;
    }

    /** Hit by something it does not see, it turns round to it, like the red flash on the side of the screen tells a player to. */
    private boolean turnToAttacker() {
        LivingEntity attacker = bot.getLastHurtByMob();
        if (attacker == null || !attacker.isAlive() || bot.tickCount - bot.getLastHurtByMobTimestamp() > TURN_TICKS) return false;
        Memory.Sighting seen = memory().creatures().get(attacker.getUUID());
        if (seen != null && visible(seen) != null || attacker.distanceTo(bot) > 24) return false;
        // Whatever is right next to it matters more than something shooting from far away.
        if (foe != null && foe.isAlive() && foe.distanceTo(bot) < CLOSE && attacker.distanceTo(bot) > CLOSE) return false;
        hands.lookAt(attacker.getEyePosition(), 5);
        return true;
    }

    /** Closes the side that lava is about to come in from, for example after digging into some. */
    private boolean plugLava(Memory memory) {
        if (portal != null || activity instanceof Activities.Fill || hands.spareBlocks() == 0 || !bot.onGround()) return false;
        BlockPos feet = bot.blockPosition(), worst = null;
        for (BlockPos pos : around(feet)) {
            if (isSkipped(pos.asLong())) continue;
            boolean here = isLava(memory, pos);
            if (!here && memory.kind(pos.getX(), pos.getY(), pos.getZ()) != Cells.OPEN) continue;
            boolean coming = false;
            for (Direction side : Direction.values()) coming |= side != Direction.DOWN && isLava(memory, pos.relative(side));
            if (here) worst = pos;
            else if (coming && worst == null) worst = pos;
        }
        if (worst == null) return false;
        // Out in the open it comes round the block, and just walking on is better.
        boolean tunnel = false;
        for (int up = 2; up <= 4; up++) tunnel |= Route.blocks(memory.kind(feet.getX(), feet.getY() + up, feet.getZ()));
        if (!tunnel) return false;
        if (!worst.equals(plugging)) {
            plugging = worst;
            pluggingSince = bot.tickCount;
        }
        if (bot.tickCount - pluggingSince > PLUG_TICKS || hands.place(worst, Hands::isSpare, memory) == Hands.Result.FAILED) {
            skip(worst);
            plugging = null;
        }
        return true;
    }

    /** Stuck in a tunnel that filled with water, it closes off the water around it, so that it runs out and digging is quick again. */
    private boolean plugWater(Memory memory) {
        if (!bot.isInWater() || memory.perilous() || portal != null || activity instanceof Activities.Fill || bot.getBlockY() > surfaceHeight - UNDERGROUND
                || wetSpot == null || wetSpot.distanceTo(bot.position()) > 1.5) {
            wetSpot = bot.position();
            wetSince = bot.tickCount;
            return false;
        }
        int stuck = bot.tickCount - wetSince;
        if (stuck < WET_TICKS || stuck > WET_TICKS + PLUGGING_TICKS || hands.spareBlocks() == 0) return false;
        BlockPos feet = bot.blockPosition();
        List<BlockPos> cells = around(feet);
        cells.addFirst(feet.below());
        for (BlockPos pos : cells) {
            if (!bot.level().getFluidState(pos).is(FluidTags.WATER) || !bot.level().getBlockState(pos).canBeReplaced() || isSkipped(pos.asLong())) continue;
            walker.legs.stay(Vec3.atBottomCenterOf(feet));
            walker.legs.sink(true);
            if (hands.place(pos, Hands::isSpare, memory) == Hands.Result.FAILED) skip(pos);
            return true;
        }
        return false;
    }

    /** The cells that touch its body, apart from the floor. */
    private static List<BlockPos> around(BlockPos feet) {
        List<BlockPos> cells = new ArrayList<>();
        for (Direction side : Direction.Plane.HORIZONTAL) {
            cells.add(feet.relative(side));
            cells.add(feet.relative(side).above());
        }
        cells.add(feet.above(2));
        return cells;
    }

    /** Goes back to the last place with air. */
    private boolean breathe() {
        if (!bot.isEyeInFluid(FluidTags.WATER)) {
            lastAir = bot.position();
            flooded = false;
            return false;
        }
        if (lastAir == null) return false;
        BlockPos ceiling = null;
        AABB body = bot.getBoundingBox();
        for (int up = 1; up <= 5 && ceiling == null; up++) {
            BlockPos pos = bot.blockPosition().above(up);
            if (Route.blocks(memory().kind(pos.getX(), pos.getY(), pos.getZ()))) ceiling = pos;
            // What its head bumps into may be beside that, or something it never saw.
            if (pos.getY() < body.maxY - 0.1 || pos.getY() > body.maxY + 1) continue;
            for (BlockPos over : BlockPos.betweenClosed(BlockPos.containing(body.minX, pos.getY(), body.minZ), BlockPos.containing(body.maxX, pos.getY(), body.maxZ))) {
                if (ceiling == null && !bot.level().getBlockState(over).getCollisionShape(bot.level(), over).isEmpty()) ceiling = over.immutable();
            }
        }
        // There may be water now where the air was, like in a tunnel under a lake. Then the only way is up, and it takes long.
        BlockPos air = BlockPos.containing(lastAir.add(0, bot.getEyeHeight(), 0));
        if (memory().kind(air.getX(), air.getY(), air.getZ()) == Cells.WATER) flooded = true;
        if (bot.getAirSupply() > (flooded && ceiling != null ? PLENTY_OF_AIR : LITTLE_AIR)) return false;
        if (flooded || lastAir.distanceTo(bot.position()) < 0.8) {
            flooded = true;
            // Standing on something it digs five times as fast as floating.
            boolean footing = Route.blocks(memory().kind(bot.getBlockX(), Mth.floor(bot.getY() - 0.2), bot.getBlockZ()));
            // Without that it first floats up as far as it goes.
            boolean dig = ceiling != null && ceiling.getY() - bot.getEyeY() < (footing ? 3.5 : 1.3);
            if (dig && !footing) hands.place(bot.blockPosition().below(), Hands::isSpare, memory());
            else if (dig) hands.dig(ceiling, memory());
            walker.legs.push(Vec3.ZERO, false, !dig);
            walker.legs.sink(dig);
            return true;
        }
        Vec3 way = lastAir.subtract(bot.position()), across = way.multiply(1, 0, 1);
        hands.lookAt(lastAir.add(0, 1.6, 0), 8);
        walker.legs.push(across.length() < 0.2 ? Vec3.ZERO : across.normalize(), false, way.y > -0.5);
        walker.legs.sink(way.y < -0.5);
        return true;
    }

    /** Lands in its own water after a long fall, and takes the water back. */
    private boolean catchFall() {
        if (ownWater != null) {
            boolean there = bot.level().getFluidState(ownWater).isSource() && bot.level().getFluidState(ownWater).is(FluidTags.WATER);
            if (!there || --ownWaterTicks < 0 || count(Want.BUCKET) == 0) {
                ownWater = null;
                return false;
            }
            if (!bot.isInWater() && !bot.onGround()) return true;
            // The current may have carried it off.
            Vec3 way = Vec3.atBottomCenterOf(ownWater).subtract(bot.position()).multiply(1, 0, 1);
            if (way.length() > 1.5) walker.legs.push(way.normalize(), false, false);
            walker.legs.sink(true);
            hands.scoop(ownWater);
            return true;
        }
        if (bot.getVehicle() instanceof AbstractBoat) {
            bot.stopRiding();
            return true;
        }
        if (bot.onGround() || bot.isInWater() || bot.getDeltaMovement().y > -0.25) return false;
        boolean water = count(Want.WATER_BUCKET) > 0 && bot.level().dimension() != Level.NETHER, boats = count(stack -> stack.is(ItemTags.BOATS)) > 0 || clutchBoat() != null;
        // A pearl has to win the race to the ground, so that starts right away.
        if (!water && !boats) return catchWithPearl();
        if (bot.getDeltaMovement().y > -0.5) return false;
        if (!water) return catchInBoat();
        Vec3 feet = bot.position();
        BlockHitResult ground = bot.level().clip(new ClipContext(feet, feet.add(0, -24, 0), ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, bot));
        double left = feet.y - ground.getLocation().y;
        if (ground.getType() != HitResult.Type.MISS && bot.fallDistance + left < WORTH_A_CLUTCH) return false;
        if (dropTo != null) {
            Vec3 off = dropTo.subtract(feet.add(bot.getDeltaMovement().scale(4))).multiply(1, 0, 1);
            if (off.length() < 4 && off.length() > 0.1) walker.legs.stepOff(off.normalize());
        }
        hands.lookAt(feet.add(0, -10, 0), 1);
        hands.select(Want.WATER_BUCKET.matches);
        BlockHitResult hit = hands.crosshair();
        if (bot.getXRot() > 75 && hit.getType() != HitResult.Type.MISS && ground.getType() != HitResult.Type.MISS
                && bot.level().getFluidState(ground.getBlockPos().above()).isEmpty()) {
            double fell = bot.fallDistance;
            hands.use();
            if (count(Want.WATER_BUCKET) == 0) {
                ownWater = hit.getBlockPos().relative(hit.getDirection());
                ownWaterTicks = GET_WATER_BACK;
                clutches++;
                note(String.format("clutch after falling %.0f blocks", fell));
            }
        }
        return true;
    }

    /** The last resort: a pearl that lands before it does ends the fall for two and a half hearts. */
    private boolean catchWithPearl() {
        if (count(Want.ENDER_PEARL) == 0 || bot.getHealth() <= PEARL_COSTS) return false;
        Vec3 feet = bot.position();
        BlockHitResult ground = bot.level().clip(new ClipContext(feet, feet.add(0, -48, 0), ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, bot));
        if (ground.getType() == HitResult.Type.MISS || !bot.level().getFluidState(ground.getBlockPos()).isEmpty()) return false;
        double fall = bot.fallDistance + feet.y - ground.getLocation().y;
        if (fall - Route.SAFE_DROP < bot.getHealth() - PEARL_SPARES) return false; // it survives this without
        if (pearlThrown > bot.tickCount - PEARL_FLIES) return true;
        hands.steady(bot.getYRot(), 90);
        hands.select(Want.ENDER_PEARL.matches);
        if (bot.getXRot() < 70 || !Want.ENDER_PEARL.matches.test(bot.getMainHandItem())) return true;
        pearlThrown = bot.tickCount;
        clutches++;
        note(String.format("pearl clutch after falling %.0f blocks", bot.fallDistance));
        hands.use();
        return true;
    }

    /** Puts a boat right below itself and gets in before it lands. That works where water does not. */
    private boolean catchInBoat() {
        Vec3 feet = bot.position();
        AbstractBoat boat = clutchBoat();
        if (boat != null) {
            hands.lookAt(boat.getBoundingBox().getCenter(), 1);
            board(boat);
            return true;
        }
        BlockHitResult ground = bot.level().clip(new ClipContext(feet, feet.add(0, -24, 0), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
        double left = feet.y - ground.getLocation().y;
        if (ground.getType() != HitResult.Type.MISS && bot.fallDistance + left < WORTH_A_CLUTCH) return false;
        hands.lookAt(feet.add(0, -10, 0), 1);
        hands.select(stack -> stack.is(ItemTags.BOATS));
        if (bot.getXRot() < 75 || hands.crosshair().getType() == HitResult.Type.MISS) return true;
        // A double click: a tick later it is already down.
        hands.use();
        boat = clutchBoat();
        if (boat != null) board(boat);
        return true;
    }

    private void board(AbstractBoat boat) {
        if (!hands.crosshairOn(boat, Hands.HIT_REACH)) return;
        double fell = bot.fallDistance;
        bot.interactOn(boat, InteractionHand.MAIN_HAND, bot.position().subtract(boat.position()));
        if (bot.getVehicle() != boat) return;
        clutches++;
        note(String.format("boat clutch after falling %.0f blocks", fell));
    }

    /** A boat right below that it can land in, or null. */
    private AbstractBoat clutchBoat() {
        for (AbstractBoat boat : bot.level().getEntitiesOfClass(AbstractBoat.class, bot.getBoundingBox().expandTowards(0, -4, 0).inflate(0.5, 0, 0.5))) {
            if (boat.getPassengers().isEmpty()) return boat;
        }
        return null;
    }

    /** Steps off the burning ground it stands on, or beats the fire out when there is nowhere to go. */
    private int inFire;
    private static final int LEAVE_FIRE_TICKS = 10;

    private boolean leaveFire(Memory memory) {
        if (!bot.onGround()) return false;
        BlockPos fire = null;
        AABB body = bot.getBoundingBox();
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(body.minX, body.minY + 0.1, body.minZ), BlockPos.containing(body.maxX, body.minY + 0.1, body.maxZ))) {
            if (bot.level().getBlockState(pos).is(BlockTags.FIRE)) fire = pos.immutable();
        }
        if (fire == null) {
            inFire = 0;
            return false;
        }
        Vec3 best = null;
        for (int i = 0; i < 8; i++) {
            Vec3 way = Vec3.directionFromRotation(0, i * 45), spot = bot.position().add(way.scale(1.1));
            double floor = Ground.floorNear(memory, spot.x, bot.getY(), spot.z);
            if (Double.isNaN(floor) || Math.abs(floor - bot.getY()) > Route.STEP_HEIGHT || !Ground.straight(memory, bot.position(), spot, 0.3, false)) continue;
            if (best == null || way.dot(bot.getDeltaMovement()) > best.dot(bot.getDeltaMovement())) best = way;
        }
        // Next to a drop it may not dare to move, and it must not stand in there and burn.
        if (best != null && !holdsPlace() && ++inFire < LEAVE_FIRE_TICKS) walker.legs.push(best, false, false);
        else hands.dig(fire, memory);
        return true;
    }

    /** Pours water over its feet when it burns, and then takes it back like after a fall. */
    private boolean putOutFire() {
        if (bot.getRemainingFireTicks() < WORTH_PUTTING_OUT || bot.isInWater() || !bot.onGround() || bot.level().dimension() == Level.NETHER) return false;
        if (count(Want.WATER_BUCKET) == 0) return false;
        if (portal != null && bot.level().getBlockState(bot.blockPosition()).is(Blocks.NETHER_PORTAL)) {
            // Water does not go in there, so it steps out first.
            walker.legs.stepOff(Vec3.atBottomCenterOf(portal.stand).subtract(bot.position()).multiply(1, 0, 1).normalize());
            return true;
        }
        walker.legs.stay(bot.position());
        hands.lookAt(bot.position().add(0, -1, 0), 1);
        hands.select(Want.WATER_BUCKET.matches);
        BlockHitResult hit = hands.crosshair();
        if (bot.getXRot() < 75 || hit.getType() == HitResult.Type.MISS || hit.getDirection() != Direction.UP) return true;
        hands.use();
        if (count(Want.WATER_BUCKET) == 0) {
            ownWater = hit.getBlockPos().above();
            ownWaterTicks = GET_WATER_BACK;
            note("put out the fire");
        }
        return true;
    }

    /** Hurt badly and still being attacked, it closes itself in with blocks, to eat and heal there. */
    private boolean takeCover(Memory memory) {
        LivingEntity attacker = bot.getLastHurtByMob();
        if (attacker == null || !attacker.isAlive() || attacker instanceof Creeper || bot.getHealth() >= RETREAT) return false;
        if (foe != null && foe.isAlive() && foe.distanceTo(bot) < ARMS_LENGTH && !(foe instanceof Creeper)) return false; // hitting it is quicker
        if (bot.tickCount - bot.getLastHurtByMobTimestamp() > UNDER_FIRE) return false;
        if (activity instanceof Activities.Rest == false && activity instanceof Activities.Eat == false && isClosedIn()) drop();
        return closeIn(memory, attacker.position());
    }

    private boolean isClosedIn() {
        return around(bot.blockPosition()).stream().noneMatch(pos -> bot.level().getBlockState(pos).canBeReplaced());
    }

    /** Turns to a monster whose steps it hears close behind it. */
    private boolean listen() {
        if (heard != null && (!heard.isAlive() || heard.distanceTo(bot) > HEARING + 2 || bot.tickCount > heardUntil)) heard = null;
        if (heard == null && bot.tickCount % 4 == 0) {
            Vec3 eye = bot.getEyePosition();
            for (LivingEntity creature : bot.level().getEntitiesOfClass(LivingEntity.class, bot.getBoundingBox().inflate(HEARING, 3, HEARING), LivingEntity::isAlive)) {
                if (!(creature instanceof Enemy) || LEFT_ALONE.contains(creature.getType()) || isIgnored(creature.getUUID())) continue;
                Memory.Sighting seen = memory().creatures().get(creature.getUUID());
                if (seen != null && bot.level().getGameTime() - seen.tick() < NOTICED_LATELY) continue;
                // Not through walls, because it could not do anything about those.
                if (bot.level().clip(new ClipContext(eye, creature.getEyePosition(), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot)).getType() != HitResult.Type.MISS) continue;
                if (heard == null || creature.distanceTo(bot) < heard.distanceTo(bot)) heard = creature;
            }
            heardUntil = bot.tickCount + TURN_TICKS;
        }
        if (heard == null) return false;
        Memory.Sighting seen = memory().creatures().get(heard.getUUID());
        if (seen != null && visible(seen) != null) heard = null;
        else hands.lookAt(heard.getEyePosition(), 6);
        return heard != null;
    }

    /** Puts blocks all around itself, starting with the side something comes from. False when it is done, or not possible. */
    boolean closeIn(Memory memory, Vec3 from) {
        BlockPos feet = bot.blockPosition();
        if (!bot.onGround() || bot.isInWater() || hands.spareBlocks() == 0) return false;
        if (bot.level().getBlockState(feet.below()).getCollisionShape(bot.level(), feet.below()).isEmpty()) return false;
        Vec3 way = from.subtract(bot.position());
        List<BlockPos> walls = around(feet);
        walls.sort(Comparator.comparingDouble(wall -> -way.dot(Vec3.atLowerCornerOf(wall.subtract(feet)).multiply(1, 0, 1)) + (wall.getY() - feet.getY()) * 0.01));
        for (BlockPos wall : walls) {
            if (!bot.level().getBlockState(wall).canBeReplaced() || isSkipped(wall.asLong())) continue;
            if (!bot.level().getEntitiesOfClass(LivingEntity.class, new AABB(wall)).isEmpty()) continue; // someone stands there
            // On a narrow bridge it has to start with what the wall stands on.
            while (!isSupported(wall) && wall.getY() >= feet.getY()) wall = wall.below();
            if (!isSupported(wall) || isSkipped(wall.asLong())) continue;
            walker.legs.stay(Vec3.atBottomCenterOf(feet));
            if (hands.place(wall, Hands::isSpare, memory) == Hands.Result.FAILED) skip(wall);
            return true;
        }
        return false;
    }

    private boolean isSupported(BlockPos pos) {
        for (Direction side : Direction.values()) {
            BlockPos next = pos.relative(side);
            if (!bot.level().getBlockState(next).canBeReplaced() && !bot.level().getBlockState(next).getShape(bot.level(), next).isEmpty()) return true;
        }
        return false;
    }

    /** Knocked off a ledge over something deadly, it puts a block against the wall it falls along, to land on. */
    private boolean catchOnWall(Memory memory) {
        if (bot.onGround()) ledge = bot.blockPosition();
        if (bot.onGround() || bot.isInWater() || bot.fallDistance < 0.7 || hands.spareBlocks() == 0) return false;
        if (ledge != null && bot.getY() > ledge.getY() - 0.4) return false; // only a hop so far
        if (bot.level().dimension() != Level.NETHER && count(Want.WATER_BUCKET) > 0) return false; // water is better
        Vec3 drift = bot.position().add(bot.getDeltaMovement().multiply(4, 0, 4));
        if (landing == null || landing.getY() >= Mth.floor(bot.getY())) {
            BlockPos below = BlockPos.containing(drift);
            for (int down = 0; down <= DEADLY_DROP; down++) if (bot.level().getBlockState(below.below(down)).blocksMotion()) return false;
            landing = null;
            double best = Double.MAX_VALUE;
            int soon = Mth.floor(bot.getY() + bot.getDeltaMovement().y * TURN_ROUND - TURN_ROUND * TURN_ROUND * 0.035 - 1);
            for (BlockPos pos : BlockPos.betweenClosed(below.getX() - 1, soon - 3, below.getZ() - 1, below.getX() + 1, soon + 2, below.getZ() + 1)) {
                if (Route.blocks(memory.kind(pos.getX(), pos.getY(), pos.getZ()))) continue;
                double score = Vec3.atCenterOf(pos).subtract(drift).horizontalDistance() * 5 + Math.abs(soon - pos.getY());
                if (score >= best) continue;
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    BlockPos wall = pos.relative(side);
                    byte kind = memory.kind(wall.getX(), wall.getY(), wall.getZ());
                    // What it fell off most likely goes on below.
                    boolean likely = kind == Cells.UNKNOWN && ledge != null && Math.max(Math.abs(wall.getX() - ledge.getX()), Math.abs(wall.getZ() - ledge.getZ())) <= 1;
                    if (kind != Cells.SOLID && !likely) continue;
                    best = score;
                    landing = pos.immutable();
                    landingSide = side;
                }
            }
            if (landing == null) return false;
        }
        drop();
        // At the wall it goes against, a little ahead because it is falling past it.
        Vec3 face = Vec3.atCenterOf(landing).add(Vec3.atLowerCornerOf(landingSide.getUnitVec3i()).scale(0.5));
        hands.place(landing, Hands::isSpare, memory);
        hands.lookAt(face.subtract(0, bot.getDeltaMovement().y * 2, 0), 3);
        walker.legs.stepOff(Vec3.atBottomCenterOf(landing).subtract(drift).multiply(1, 0, 1).normalize());
        return true;
    }

    private boolean defend(Memory memory) {
        LivingEntity worst = null;
        double worstDistance = Double.MAX_VALUE;
        for (Memory.Sighting sighting : memory.creatures().values()) {
            if (!(visible(sighting) instanceof LivingEntity creature) || !creature.isAlive()) continue;
            if (!(creature instanceof Enemy) || LEFT_ALONE.contains(sighting.type()) && bot.getLastHurtByMob() != creature) continue;
            double distance = creature.distanceTo(bot);
            if (creature instanceof Blaze && isIgnored(sighting.id()) && distance > ARMS_LENGTH) continue;
            // One that already hit it from afar will do it again.
            boolean sniper = isShooter(sighting.type()) && bot.getLastHurtByMob() == creature;
            if (distance > (sniper ? 24 : isShooter(sighting.type()) ? 14 : sighting.type() == EntityTypes.CREEPER ? 8 : 6)
                    || Math.abs(creature.getY() - bot.getY()) > (sniper ? 12 : creature instanceof Blaze ? 8 : 4)) continue;
            if (standoffs.getOrDefault(sighting.id(), 0) > bot.tickCount && distance > IN_ITS_FACE) continue;
            if (creature == foe) distance -= 1.5; // no switching back and forth
            if (distance < worstDistance) {
                worst = creature;
                worstDistance = distance;
            }
        }
        if (worst == null || worst != foe || standoffAt == null || standoffAt.distanceTo(bot.position()) > STANDOFF_AREA || worst.getHealth() < standoffHealth || bot.hurtTime > 0) {
            standoffAt = bot.position();
            standoffHealth = worst == null ? 0 : worst.getHealth();
            standoffSince = bot.tickCount;
        }
        foe = worst;
        if (worst == null) return false;
        if (!(worst instanceof Blaze) && bot.tickCount - standoffSince > STANDOFF_TICKS) {
            // Neither gets at the other, for example with a ledge in between.
            note("  leaves the " + worst.getType().getDescription().getString() + " alone, neither gets at the other");
            standoffs.put(worst.getUUID(), bot.tickCount + STANDOFF_OVER);
            standoffAt = null;
            foe = null;
            return false;
        }
        if (worst instanceof EnderMan && shelter != null && shelter.isClose()) {
            // Back to where they cannot follow it.
            drop();
            activity = Shelter.near(this, true);
            return false;
        }
        if (worst instanceof EnderMan && hands.spareBlocks() >= Perch.BLOCKS && count(Want::isWeapon) > 0) {
            // Up out of its reach, wherever that is possible.
            Perch perch = Perch.here(this);
            if (perch != null) {
                drop();
                activity = perch;
                note(perch.toString());
                return false;
            }
        }
        if (activity instanceof Activities.Hunt == false) drop();
        boolean slow = SLOW.contains(worst.getType());
        boolean weak = slow && bot.getHealth() < 7 || !(worst instanceof Creeper) && count(Want::isWeapon) == 0 && bot.getHealth() < 12;
        if (bot.getHealth() < (worst instanceof Blaze ? RETREAT_FROM_BLAZE : RETREAT) && isShooter(worst.getType()) && bot.tickCount > cornered && worstDistance > ARMS_LENGTH) {
            // Out of its sight to heal. Something in the way of that means there is no choice but to fight.
            if (walker.go(new Goals.Away(worst.position(), 26), true, memory) != Walker.Result.BLOCKED) return true;
            cornered = bot.tickCount + 100;
        }
        if (!weak && fighter.fight(worst)) return true;
        if (weak) return walker.go(new Goals.Away(worst.position(), 24), false, memory) != Walker.Result.BLOCKED || fighter.fight(worst);
        if (!(worst instanceof Blaze)) return walker.go(new Goals.Near(worst.blockPosition(), 2), false, memory) != Walker.Result.BLOCKED || fighter.fight(worst);
        // Hovering over a drop it is not worth the risk. The shield has to do then.
        walker.withoutBridges();
        if (walker.go(new Goals.Near(worst.blockPosition(), 3.2), true, memory) != Walker.Result.BLOCKED) return true;
        ignore(worst.getUUID());
        foe = null;
        return false;
    }

    /** Whether it only fights this when it was attacked by it. */
    static boolean isLeftAlone(EntityType<?> type) {
        return LEFT_ALONE.contains(type);
    }

    static boolean isShooter(EntityType<?> type) {
        return type == EntityTypes.SKELETON || type == EntityTypes.STRAY || type == EntityTypes.PARCHED || type == EntityTypes.BLAZE || type == EntityTypes.PILLAGER || type == EntityTypes.WITCH || type == EntityTypes.BOGGED;
    }

    // Knowing

    /** The creature itself, if it was seen just now. */
    Entity visible(Memory.Sighting sighting) {
        return bot.level().getGameTime() - sighting.tick() > SEEN_RECENTLY ? null : bot.level().getEntity(sighting.id());
    }

    int count(Want want) {
        return hands.count(want.matches);
    }

    boolean isWearing(Want piece) {
        for (EquipmentSlot slot : EquipmentSlot.values()) if (piece.matches.test(bot.getItemBySlot(slot))) return true;
        return false;
    }

    int count(java.util.function.Predicate<ItemStack> what) {
        return hands.count(what);
    }

    static boolean isCoal(ItemStack stack) {
        return stack.is(ItemTags.COALS);
    }

    int foodPoints() {
        int points = 0;
        Inventory inventory = bot.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (Want.isFood(stack)) points += Want.nutrition(stack) * stack.getCount();
        }
        return points;
    }

    /** What it has to eat, for the log. */
    String foodToString() {
        Map<String, Integer> food = new java.util.TreeMap<>();
        Inventory inventory = bot.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (Want.isFood(stack)) food.merge(stack.getHoverName().getString(), stack.getCount(), Integer::sum);
        }
        return "food " + foodPoints() + " " + food;
    }

    ItemStack bestFood() {
        ItemStack best = null;
        Inventory inventory = bot.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (Want.isFood(stack) && (best == null || Want.nutrition(stack) > Want.nutrition(best))) best = stack;
        }
        return best;
    }

    private boolean needsFood() {
        int food = bot.getFoodData().getFoodLevel();
        return bestFood() != null && (food <= 13 || food < 18 && bot.getHealth() < 17);
    }

    /** Again and again things do not work out around here, even when something small like eating does in between. */
    private boolean isStuckHere() {
        return stuckFailures >= STUCK_FAILURES && bot.tickCount - stuckSince > STUCK_TICKS && stuckAt.closerThan(bot.blockPosition(), STUCK_RANGE)
                && bot.level().dimension() == Level.OVERWORLD;
    }

    private Activity leave() {
        note("  stuck here for " + (bot.tickCount - stuckSince) / 1200 + " minutes, leaves");
        stuckAt = null;
        stuckFailures = 0;
        walker.forgetObstacles();
        return new Activities.Go(this, new Goals.Away(bot.position(), LEAVE_BLOCKS), true, STUCK_TICKS);
    }

    /** How many things in a row did not work out. */
    int failures() {
        return failures;
    }

    /** With enough food in it, health comes back by itself, and quickly. */
    private boolean needsRest() {
        return bot.getHealth() < (bot.level().dimension() == Level.NETHER ? REST_BELOW_IN_NETHER : REST_BELOW) && bot.getFoodData().getFoodLevel() >= 18;
    }

    int surfaceHeight() {
        return surfaceHeight;
    }

    /** Leaves this block alone for a while. */
    void skip(BlockPos pos) {
        if (failedAt.addTo(pos.asLong(), 1) > 0) {
            failedAt.remove(pos.asLong());
            skipAround(pos); // it was no better the second time
            return;
        }
        skipped.put(pos.asLong(), bot.tickCount + SKIP_TICKS);
    }

    /** Leaves this block and what is right next to it alone for long. */
    void skipAround(BlockPos middle) {
        for (BlockPos pos : BlockPos.betweenClosed(middle.offset(-3, -3, -3), middle.offset(3, 3, 3))) skipped.put(pos.asLong(), bot.tickCount + SKIP_FAR_TICKS);
    }

    boolean isSkipped(long pos) {
        return skipped.get(pos) > bot.tickCount || landmarks.avoids(pos);
    }

    /** Gives everything it left alone another chance. */
    void retry() {
        skipped.clear();
    }

    void ignore(UUID creature) {
        ignored.add(creature);
    }

    /** Where it is about to jump down to. */
    void dropTo(Vec3 landing) {
        dropTo = landing;
    }

    /** Something of its own is in this furnace now. */
    void filled(BlockPos furnace) {
        furnaces.putIfAbsent(furnace.immutable(), 0);
        stoodAt.put(furnace.immutable(), BlockPos.containing(bot.position().add(0, 0.2, 0)));
    }

    void emptied(BlockPos furnace) {
        furnaces.remove(furnace);
        stoodAt.remove(furnace);
    }

    /** Where it stood when it filled this furnace, or null. */
    BlockPos stoodAt(BlockPos furnace) {
        return stoodAt.get(furnace);
    }

    /** The furnaces that still have something of its own in them, close enough to go back to. Counts the tries, so that it gives up on one it cannot get to. */
    List<BlockPos> furnacesToEmpty(double range) {
        furnaces.values().removeIf(tries -> tries >= MOST_RETURNS);
        List<BlockPos> close = furnaces.keySet().stream().filter(pos -> pos.closerThan(bot.blockPosition(), range)).sorted(Comparator.comparingDouble(pos -> pos.distSqr(bot.blockPosition()))).toList();
        for (BlockPos pos : close) furnaces.merge(pos, 1, Integer::sum);
        return close;
    }

    /** The closest that it went back to and still could not empty, or null: the others may be behind it. */
    BlockPos furnaceToBreak(double range) {
        return furnaces.entrySet().stream().filter(entry -> entry.getValue() > 0 && entry.getKey().closerThan(bot.blockPosition(), range)).map(Map.Entry::getKey).min(Comparator.comparingDouble(pos -> pos.distSqr(bot.blockPosition()))).orElse(null);
    }

    /** Whether this is the first time that it did not get this. */
    boolean missed(UUID item) {
        return missed.add(item);
    }

    boolean isIgnored(UUID creature) {
        return ignored.contains(creature);
    }

    // Looking

    /** Turns that way, but past the eyes of every enderman, unless it wants to fight one. */
    private void turnTo(double yaw, double pitch, double slack) {
        // Behind a carved pumpkin it can look at them.
        if (!holdsPlace() && !(activity instanceof Activities.Hunt) && !bot.getItemBySlot(EquipmentSlot.HEAD).is(Items.CARVED_PUMPKIN)) {
            List<EnderMan> endermen = bot.level().getEntitiesOfClass(EnderMan.class, bot.getBoundingBox().inflate(64), enderman -> enderman.isAlive() && !enderman.isCreepy() && bot.hasLineOfSight(enderman));
            double best = pitch;
            for (int lower = 0; lower <= 60 && pitch + lower < 88; lower += 4) {
                if (looksAtAny(endermen, yaw, pitch + lower, slack)) continue;
                best = pitch + lower;
                break;
            }
            pitch = best;
        }
        mouse.turn(bot, yaw, pitch, slack);
    }

    private boolean looksAtAny(List<EnderMan> endermen, double yaw, double pitch, double slack) {
        Vec3 way = Vec3.directionFromRotation((float) pitch, (float) yaw);
        for (EnderMan enderman : endermen) {
            Vec3 eyes = enderman.getEyePosition().subtract(bot.getEyePosition());
            double safe = Math.acos(1 - 0.025 / Math.max(1, eyes.length())) + Math.toRadians(PAST_EYES + slack);
            if (eyes.normalize().dot(way) > Math.cos(safe)) return true;
        }
        return false;
    }

    private void aim(Memory memory) {
        double[] steady = hands.steadyView();
        if (steady != null) {
            mouse.follow(bot, steady[0], steady[1]);
            return;
        }
        if (hands.focus() != null) {
            turnTo(yawTo(hands.focus()), pitchTo(hands.focus()), hands.slack());
            return;
        }
        if (bot.tickCount < lookAroundUntil) {
            int left = lookAroundUntil - bot.tickCount;
            turnTo(lookAroundYaw + (left > 32 ? 95 : left > 18 ? 190 : left > 6 ? 280 : 360), 15, 8);
            return;
        }
        Vec3 unknown = walker.unknownPlace();
        if (unknown != null) {
            turnTo(yawTo(unknown), pitchTo(unknown), 3);
            return;
        }
        Vec3 point = walker.legs.lookPoint();
        if (point == null) return;
        if (walker.legs.crossingGap()) {
            turnTo(yawTo(point), 35, 2);
            return;
        }
        chooseGlance(memory);
        double yaw = yawTo(point);
        if (glance != null) {
            double glanceYaw = yawTo(glance);
            // Only as far to the side as it can while still running.
            turnTo(yaw + Mth.clamp(Mth.wrapDegrees(glanceYaw - yaw), -65, 65), Mth.clamp(pitchTo(glance), -40, 45), 6);
            return;
        }
        if (bot.tickCount >= nextPitch) {
            pitch = Mth.clamp(RUN_PITCH + random.nextGaussian() * RUN_PITCH_SPREAD, 5, 50);
            nextPitch = bot.tickCount + 25 + random.nextInt(60);
        }
        turnTo(yaw, pitch, 4 + random.nextInt(4));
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
        return way.horizontalDistance() < 0.05 ? bot.getYRot() : Math.toDegrees(Math.atan2(-way.x, way.z));
    }

    private double pitchTo(Vec3 point) {
        Vec3 way = point.subtract(bot.getEyePosition());
        return -Math.toDegrees(Math.atan2(way.y, way.horizontalDistance()));
    }
}
