package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

import java.util.List;
import java.util.Comparator;
import java.util.Set;

/**
 * Decides what to do next, from what is in the inventory and in memory. It starts over every time something is finished, so
 * losing an item or finding something on the way changes the plan by itself.
 */
final class Strategy {
    private static final Set<EntityType<?>> PREY = Set.of(EntityTypes.COW, EntityTypes.PIG, EntityTypes.SHEEP, EntityTypes.MOOSHROOM, EntityTypes.RABBIT);
    /** Wood for the tools, a shield and fuel, counted in planks. */
    private static final int WOOD_FIRST = 16, WOOD_ENOUGH = 28;
    private static final int COBBLE_ENOUGH = 16;
    private static final int FOOD_ENOUGH = 45, HUNGRY = 6, ENDERMEN_RANGE = 40, PEARL_RANGE = 14, CLOSE_TO_PLACE = 60, BACK_TO_PLACE = 110, CLOSE_TO_ROOM = 30, DIG_AROUND = 20, SEEN_LATELY = 300, HAY_RANGE = 70, FULL = 18, READY_HEALTH = 17, LOOKING = 200, VILLAGE_RANGE = 110;
    /** Ticks to look for a golem in a village. */
    private static final int VILLAGE_SEARCH = 900;
    /** With this little health and nothing to eat, food comes first, because only food heals. */
    private static final float HURT = 9;
    /** How long to spend on food altogether. */
    private static final int FOOD_SEARCH_TICKS = 2400;
    /** Where iron is most common. */
    private static final int IRON_HEIGHT = 16;
    private static final int BUCKETS = 2;
    private static final Want[] ARMOR = {Want.IRON_CHESTPLATE, Want.IRON_LEGGINGS, Want.IRON_HELMET, Want.IRON_BOOTS};
    private static final int SHORE = 7;
    /** Enough for 14 eyes of ender: 12 for the portal and 2 to find it. */
    static final int RODS = 7, PEARLS = 14;
    /** The End portal it knows has one already, and it does not need any to find that. */
    static final int KNOWN_RODS = 6, KNOWN_PEARLS = 11;
    private static final int LAVA_HEIGHT = -51, LAVA_AROUND = 12, LAVA_NEEDED = 10, DEEP_PICKAXES = 5, CLOSE_TO_LAVA = 16, WATCH_OFTEN = 12;

    private static final int AXES = 3, AXES_LEFT = 2, BEDS = 6, SNOWBALLS = 32, SUPPLIES_RANGE = 170, SUPPLIES_TICKS = 18000, UNDER_THE_SEA = 48;

    private final Brain brain;
    private static final double LEFT_BEHIND = 48;

    private static final int BOAT_PLANKS = 5, BED_RANGE = 250, SLEEP_RANGE = 24, SLEEP_AGAIN = 500, BED_DEPTH = 30, LEAVING = 13, STARE_RANGE = 44, LEVEL = 30, TOWER_PICKAXES = 4, MOST_COOKED = 15, NEAR_THEM = 16, DUSK = 10800;
    private BlockPos camp, leaving;
    /** How long it has waited there. */
    int away;
    private int sleepAfter;

    private static final int MOST_FETCHES = 60, MOST_BARE_TRIPS = 2, OWN_PORTAL_RANGE = 700;
    private Brain.Lost fetching;
    private int fetches;
    private long fetchingSince;
    private static final int FETCHING_TICKS = 9000, DEEP = 12;
    private int suppliesSince = -1;
    private int digSide, foodSearch, foodSince = -1, watched;

    Strategy(Brain brain) {
        this.brain = brain;
    }

    /** The next step towards what it lost when it died, or null when there is nothing to fetch. */
    Activity fetchLost() {
        Brain.Lost lost = brain.lost();
        if (lost == null) return null;
        // Empty-handed did not work, so it makes a new axe, a shield and some food first.
        if (brain.failedTrips() >= MOST_BARE_TRIPS && (brain.count(Want::isWeapon) == 0 || brain.count(Want.SHIELD) == 0 || brain.foodPoints() == 0) && brain.bot.level().dimension() == Level.OVERWORLD) return null;
        BlockPos at = brain.bot.blockPosition();
        boolean same = brain.bot.level().dimension() == lost.dimension();
        if (lost != fetching) {
            fetching = lost;
            fetches = 0;
            fetchingSince = brain.bot.level().getGameTime();
        }
        if (++fetches > MOST_FETCHES || brain.bot.level().getGameTime() - fetchingSince > FETCHING_TICKS) return giveUp();
        // Through rock with bare hands it takes longer than its things last.
        if (same && lost.dimension() == Level.OVERWORLD && lost.pos().getY() < brain.surfaceHeight() - DEEP && !hasTool(Want.WOODEN_PICKAXE) && !hasTool(Want.STONE_PICKAXE) && !lost.pos().closerThan(at, 8)) return null;
        if (!same) {
            if (lost.dimension() != Level.NETHER) return null; // it comes past there later
            BlockPos lit = brain.memory().findLandmark(at, block -> block == Blocks.NETHER_PORTAL, brain::isSkipped);
            return lit != null ? new Stronghold.GoBack(brain, lit) : giveUp();
        }
        if (lost.pos().closerThan(at, 14)) {
            Activity pickUp = pickUp(brain.memory());
            if (pickUp != null) return pickUp;
        }
        if (!lost.pos().closerThan(at, 3)) return new Activities.Go(brain, new Goals.Near(lost.pos(), 2), true, 2400);
        brain.note("  has its things back: " + brain.count(Want::isWorthPickingUp));
        return giveUp();
    }

    private Activity giveUp() {
        brain.forgetLost();
        fetching = null;
        return null;
    }

    /** It lost its things for good. */
    private boolean isBare() {
        return brain.deaths() > 0 && brain.count(Want::isWeapon) == 0;
    }

    /** Never null: with nothing left to do it explores. */
    Activity next() {
        Memory memory = brain.memory();
        if (brain.bot.level().dimension() == Level.NETHER) return inNether();
        if (brain.bot.level().dimension() == Level.END) return new DragonFight(brain);
        if (hasAllForEyes()) return towardsEnd();
        // Empty-handed after a death it makes new tools first.
        boolean rearming = brain.lost() != null && brain.failedTrips() >= MOST_BARE_TRIPS;
        if (brain.portal() != null && !isBare() && !rearming) return towardsNether();
        Activity pickUp = pickUp(memory);
        if (pickUp != null) return pickUp;

        boolean stoneTools = brain.count(Want.STONE_PICKAXE) + brain.count(Want.IRON_PICKAXE) > 0;
        if (!stoneTools && brain.count(Want.WOODEN_PICKAXE) == 0) {
            if (wood() < WOOD_FIRST) return obtain(Want.LOG, brain.count(Want.LOG) + 1);
            return obtain(Want.WOODEN_PICKAXE, 1);
        }
        if (!stoneTools) return obtain(Want.STONE_PICKAXE, 1);
        Activity axe = obtain(Want.STONE_AXE, 1);
        if (axe != null) return axe;
        // Once it is down a mine it makes do with what it has.
        boolean above = brain.bot.getBlockY() > brain.surfaceHeight() - 12;
        if (above && needsIron() && wood() < WOOD_ENOUGH) return obtain(Want.LOG, brain.count(Want.LOG) + 1);

        boolean starving = brain.foodPoints() == 0 && (brain.bot.getFoodData().getFoodLevel() <= 6 || brain.bot.getHealth() < HURT);
        // In the dark there is more after it than it is after.
        boolean dark = brain.bot.level().getMaxLocalRawBrightness(brain.bot.blockPosition().above()) < 7 || isNight();
        // In a village it knows there is food as well.
        boolean onTheWay = Landmarks.VILLAGE.equals(headingFor()) && brain.landmark() != null && brain.bot.getFoodData().getFoodLevel() > 10;
        if ((above && !dark && !onTheWay || starving) && brain.foodPoints() < FOOD_ENOUGH && foodSearch < FOOD_SEARCH_TICKS) {
            if (foodSince < 0) foodSince = brain.bot.tickCount;
            foodSearch += brain.bot.tickCount - foodSince;
            foodSince = brain.bot.tickCount;
            Activity bread = bread(memory), hunt = bread != null ? bread : hunt(memory);
            return hunt != null ? hunt : surface();
        }
        foodSince = -1;
        if (needsIron() && !brain.reached("spare pickaxe")) {
            Activity spare = obtain(Want.STONE_PICKAXE, 2);
            if (spare != null) return spare;
            brain.milestone("spare pickaxe");
        }
        Activity table = takeTable(memory);
        if (table != null) return table;
        if (brain.count(Want.COBBLE) < COBBLE_ENOUGH && needsIron()) return obtain(Want.COBBLE, COBBLE_ENOUGH);

        // By the first night it wants to have one.
        Activity bed = brain.bot.getBlockY() > brain.surfaceHeight() - BED_DEPTH && !isNight() ? takeBed(memory) : null;
        if (bed != null) return bed;
        if (above && needsIron() && !isNight()) {
            Activity village = village(memory);
            if (village != null) return village;
        }
        // What it put in a furnace and had to leave there is closer than new ore.
        BlockPos stuck = brain.furnaceToBreak(LEFT_BEHIND);
        if (stuck != null) return new Activities.BreakFurnace(brain, stuck);
        List<BlockPos> left = brain.furnacesToEmpty(LEFT_BEHIND);
        if (!left.isEmpty()) return Activities.Smelt.again(brain, left);
        int ironNeeded = ironNeeded(), iron = brain.count(Want.IRON), raw = brain.count(Want.RAW_IRON);
        if (iron < ironNeeded) {
            if (iron + raw < ironNeeded) return obtain(Want.RAW_IRON, ironNeeded - iron);
            return obtain(Want.IRON, ironNeeded);
        }
        Activity pickaxe = needsIronPickaxe() ? obtain(Want.IRON_PICKAXE, 1) : null;
        if (pickaxe != null) return pickaxe;
        int buckets = buckets();
        if (buckets < BUCKETS) return obtain(Want.BUCKET, brain.count(Want.BUCKET) + BUCKETS - buckets);
        Activity shield = obtain(Want.SHIELD, 1);
        if (shield != null) return shield;
        // The furnaces are still there, and cooked meat fills almost three times as much, a baked potato even five times.
        int meat = Math.min(MOST_COOKED, brain.count(Want::isRawMeat));
        while (meat >= 2 && !hasFuel(meat)) meat--;
        if (meat >= 2 && hasPlace(Want.FURNACE) && !brain.reached("cooked")) {
            // All at once, instead of waiting next to a single one.
            Activity furnaces = obtain(Want.FURNACE, Math.min(Activities.Smelt.furnacesFor(meat), brain.count(Want.FURNACE) + brain.count(Want.COBBLE) / 8));
            if (furnaces != null) return furnaces;
            brain.reach("cooked");
            return Activities.Smelt.atMost(brain, Want::isRawMeat, meat);
        }
        // Every trip down the tower and back wears one out by a third, and there is no wood over there.
        if (brain.place(Landmarks.SHAFT) != null && !brain.reached("pickaxes for the tower")) {
            Activity pickaxes = obtain(Want.STONE_PICKAXE, TOWER_PICKAXES);
            if (pickaxes != null) return pickaxes;
            brain.reach("pickaxes for the tower");
        }
        for (Want piece : new Want[] {Want.IRON_CHESTPLATE, Want.IRON_LEGGINGS}) {
            if (needsPiece(piece)) return obtain(piece, 1);
        }
        Activity fire = obtain(Want.FLINT_AND_STEEL, 1);
        if (fire != null) return fire;
        if (brain.count(Want.WATER_BUCKET) == 0) {
            BlockPos water = waterOnTheWay();
            return water != null ? fetchWater(water) : surface();
        }
        brain.reach("early game done");
        return towardsNether();
    }

    /** In bed at night, and taking the bed along in the morning. Null when there is nothing to do about the night. */
    Activity night() {
        if (brain.bot.level().dimension() != Level.OVERWORLD) return null;
        BlockPos at = brain.bot.blockPosition();
        if (!canSleepNow() || brain.bot.tickCount < sleepAfter) {
            BlockPos left = camp;
            camp = null;
            boolean there = left != null && left.closerThan(at, SLEEP_RANGE) && brain.count(Want.BED) == 0 && brain.bot.level().getBlockState(left).is(BlockTags.BEDS);
            if (there) return new Activities.Mine(brain, left);
            // Before it gets dark it wants to have one, whatever else it was doing.
            boolean dusk = brain.bot.level().getOverworldClockTime() % 24000 > DUSK && !isNight();
            return dusk && brain.bot.getBlockY() > brain.surfaceHeight() - DEEP ? takeBed(brain.memory()) : null;
        }
        if (!brain.bot.onGround()) return null;
        if (camp != null && camp.closerThan(at, SLEEP_RANGE)) return new Sleep(brain, camp);
        BlockPos bed = brain.memory().findLandmark(at, block -> block.defaultBlockState().is(BlockTags.BEDS), brain::isSkipped);
        if (bed != null && bed.closerThan(at, SLEEP_RANGE)) return new Sleep(brain, bed);
        if (brain.count(Want.BED) > 0) return SetSpawn.camp(brain);
        // Running to one through the dark once is better than staying out there all night.
        return bed != null && bed.closerThan(at, BED_RANGE) && at.getY() > brain.surfaceHeight() - DEEP ? new Sleep(brain, bed) : null;
    }

    void leaveSpawner(BlockPos spawner) {
        leaving = spawner;
        away = 0;
    }

    /** Whether it is about to go down inside the tower, away from the blazes. */
    boolean goesDown() {
        BlockPos pit = brain.pit();
        return leaving != null && away <= Shaft.LONG_ENOUGH && pit != null && brain.place(Landmarks.SHAFT) != null && Shaft.isIn(brain.bot.blockPosition(), pit, brain.place(Landmarks.SHAFT).getY());
    }

    void camp(BlockPos bed) {
        camp = bed;
    }

    void sleepLater() {
        sleepAfter = brain.bot.tickCount + SLEEP_AGAIN;
    }

    /** The game lets nobody into bed before this. */
    boolean canSleepNow() {
        long time = brain.bot.level().getOverworldClockTime() % 24000;
        return time > 12560 && time < 23440;
    }

    /** Iron from the golem and the chests of a village. Null when there is nothing left to get, or none around. */
    private Activity village(Memory memory) {
        BlockPos at = brain.bot.blockPosition();
        BlockPos chest = memory.findLandmark(at, block -> block == Blocks.CHEST, brain::isSkipped);
        if (chest != null && chest.distManhattan(at) < VILLAGE_RANGE && chest.getY() > brain.surfaceHeight() - 12) return new Village.Loot(brain, chest);
        if (brain.hands.spareBlocks() >= Village.Golem.BLOCKS + 2 && brain.bot.getHealth() > 14) {
            Memory.Sighting golem = memory.creatures().values().stream().filter(sighting -> sighting.type() == EntityTypes.IRON_GOLEM && !brain.isIgnored(sighting.id()))
                    .min(Comparator.comparingDouble(sighting -> sighting.pos().distanceTo(brain.bot.position()))).orElse(null);
            if (golem != null) return new Village.Golem(brain, golem);
        }
        if (brain.landmark() != null) return surface(); // on its way there
        if (!brain.reached("at the " + Landmarks.VILLAGE) || brain.bot.tickCount - brain.milestones().get("at the " + Landmarks.VILLAGE) > VILLAGE_SEARCH) return null;
        return brain.shouldLookAround() ? new Activities.Watch(brain, 5) : surface();
    }

    private boolean isNight() {
        long time = brain.bot.level().getOverworldClockTime() % 24000;
        return time > 12500 && time < 23500;
    }

    /** Bales of hay in a village are by far the quickest food. Null when it knows of none close by. */
    private Activity bread(Memory memory) {
        if (brain.count(Want.HAY) == 0 && brain.count(Want.WHEAT) < 3) {
            BlockPos at = brain.bot.blockPosition(), hay = memory.findLandmark(at, Want.HAY.source, brain::isSkipped);
            return hay == null || hay.distManhattan(at) > HAY_RANGE ? null : new Activities.Mine(brain, hay);
        }
        return obtain(Want.BREAD, brain.count(Want.BREAD) + Math.min(3, brain.count(Want.HAY) * 3 + brain.count(Want.WHEAT) / 3));
    }

    /** With an axe, taking the table along is faster than finding wood for the next one. */
    private Activity takeTable(Memory memory) {
        if (brain.count(Want.TABLE) > 0) return null;
        BlockPos at = brain.bot.blockPosition(), table = memory.findLandmark(at, block -> block == Blocks.CRAFTING_TABLE, brain::isSkipped);
        return table == null || table.distManhattan(at) > 6 ? null : new Activities.Mine(brain, table);
    }

    /** The next step towards having this many of something, picking up what lies around first. Null when it is done. */
    Activity towards(Want want, int count) {
        if (brain.count(want) >= count) return null;
        Activity pickUp = pickUp(brain.memory());
        return pickUp != null ? pickUp : obtain(want, count);
    }

    /** The next step towards wearing full iron armor. All the iron is mined and smelted in one go. */
    Activity towardsArmor() {
        int iron = 0;
        Want missing = null;
        for (Want piece : ARMOR) {
            if (brain.count(piece) > 0) continue;
            if (missing == null) missing = piece;
            for (String row : piece.recipe) iron += (int) row.chars().filter(letter -> letter == 'I').count();
        }
        if (missing == null) return null;
        Activity ingots = towards(Want.IRON, iron);
        return ingots != null ? ingots : obtain(missing, 1);
    }

    boolean knowsPrey() {
        return hunt(brain.memory()) != null;
    }

    /** The next step towards having more food than this. */
    Activity towardsFood(int points) {
        if (brain.foodPoints() > points) return null;
        Memory memory = brain.memory();
        Activity pickUp = pickUp(memory), hunt = pickUp != null ? pickUp : hunt(memory);
        if (hunt == null && brain.shouldLookAround()) return new Activities.Watch(brain, 5); // it may be right behind it
        return hunt != null ? hunt : surface();
    }

    private Activity fetchWater(BlockPos water) {
        // Not from underneath, or the lake comes down its tunnel.
        // And not through a hill either, because on the surface it is quicker.
        BlockPos at = brain.bot.blockPosition();
        boolean outside = brain.bot.level().canSeeSky(at.above()) || at.getY() >= brain.surfaceHeight() - 2;
        if (at.getY() < water.getY() - 3 || !outside) {
            int height = Math.max(water.getY(), Math.min(brain.surfaceHeight() - 2, at.getY() + 8));
            return new Activities.Go(brain, new Goals.Up(water, height), true, 4000, water);
        }
        return new Activities.Fill(brain, water, Want.WATER_BUCKET);
    }

    /** The best place to fill the bucket when it goes to the lava after that. */
    private BlockPos waterOnTheWay() {
        BlockPos at = brain.bot.blockPosition(), lava = brain.memory().findLava(at, brain::isSkipped);
        return brain.memory().findWater(at, lava == null ? at : lava, brain::isSkipped);
    }

    Activity towardsWater() {
        if (brain.count(Want.WATER_BUCKET) > 0) return null;
        Activity bucket = towards(Want.BUCKET, 1);
        if (bucket != null) return bucket;
        BlockPos water = waterOnTheWay();
        return water != null ? fetchWater(water) : surface();
    }

    /** The next step towards the Nether. Null once it is there. */
    Activity towardsNether() {
        if (brain.bot.level().dimension() == Level.NETHER) return null;
        Memory memory = brain.memory();
        ServerLevel level = brain.bot.level();
        if (brain.bot.getFoodData().getFoodLevel() <= HUNGRY) {
            Activity food = towardsFood(0);
            if (food != null) return food;
        }
        PortalSite site = brain.portal();
        // From its spawn point it is a long way, but still much quicker than building another one.
        if (site != null && brain.deaths() > 0 && !level.isLoaded(site.stand)) site = null;
        BlockPos lit = site != null ? null : memory.findLandmark(brain.bot.blockPosition(), block -> block == Blocks.NETHER_PORTAL, brain::isSkipped);
        if (lit != null && lit.closerThan(brain.bot.blockPosition(), brain.deaths() > 0 ? OWN_PORTAL_RANGE : VILLAGE_RANGE)) {
            // One that somebody else built is just as good.
            Activity ready = getReady();
            return ready != null ? ready : new Stronghold.GoBack(brain, lit);
        }
        if (site != null && level.getBlockState(site.inside().getFirst()).is(Blocks.NETHER_PORTAL)) {
            Activity ready = getReady();
            return ready != null ? ready : new Casting.StepIn(brain, site);
        }
        if (site == null || Casting.water(level, site) == null) {
            Activity water = towardsWater();
            if (water != null) return water;
        }
        Activity tool = hasTool(Want.STONE_PICKAXE) ? towards(Want.FLINT_AND_STEEL, 1) : towards(Want.STONE_PICKAXE, 1);
        if (tool != null) return tool;
        if (buckets() < BUCKETS && (site == null || Casting.water(level, site) == null)) return towards(Want.BUCKET, brain.count(Want.BUCKET) + 1);

        BlockPos at = brain.bot.blockPosition();
        BlockPos lava = memory.findLava(at, brain::isSkipped);
        if (site == null) {
            if (lava == null || memory.countLava(lava, LAVA_AROUND) < LAVA_NEEDED) {
                // Deep rock wears out a stone pickaxe in no time.
                if (!brain.reached("packed for the deep")) {
                    Activity pack = at.getY() > LAVA_HEIGHT + 20 ? towards(Want.STONE_PICKAXE, brain.count(Want.IRON_PICKAXE) > 0 ? 1 : DEEP_PICKAXES) : null;
                    if (pack != null) return pack;
                    brain.milestone("packed for the deep");
                }
                return lookForLava(at);
            }
            // Right at the edge, because it has to go back there for every bucket.
            Route.Goal shore = new Goals.Shore(lava);
            Route.Step here = brain.walker.start(memory);
            if (lava.distManhattan(at) > CLOSE_TO_LAVA || !shore.reached(here.x(), here.y(), here.z()) && brain.failures() == 0) return new Activities.Go(brain, shore, true, 6000, lava);
            site = PortalSite.choose(memory, at, brain::isSkipped, portalAlong());
            if (site == null) return new Activities.Go(brain, new Goals.Away(brain.bot.position(), 5), true, 400);
            brain.portal(site);
            brain.reach("lava found");
            brain.milestone("portal started");
        }
        PortalSite.Cast cast = null;
        for (PortalSite.Cast next : site.casts()) {
            if (cast == null && !level.getBlockState(next.block()).is(Blocks.OBSIDIAN)) cast = next;
        }
        if (cast == null) return new Casting.Enter(brain, site);
        if (Casting.Dig.next(brain, site) != null) return new Casting.Dig(brain, site);
        if (brain.count(Want.LAVA_BUCKET) > 0) return new Casting.Pour(brain, site, cast);
        if (Casting.water(level, site) != null) return new Casting.TakeWater(brain, site);
        return lava == null ? lookForLava(at) : new Activities.Fill(brain, lava, Want.LAVA_BUCKET);
    }

    /** In a world it has practised it knows which way to turn its portal to come out in a good place. Null when it does not. */
    private Direction.Axis portalAlong() {
        BlockPos way = brain.place(Landmarks.PORTAL_WAY);
        return way == null ? null : way.getX() != 0 ? Direction.Axis.X : Direction.Axis.Z;
    }

    /** With a bed next to its portal it does not have to walk back there from the world spawn each time it dies. */
    private Activity bedByThePortal() {
        BlockPos at = brain.bot.blockPosition();
        if (brain.count(Want.BED) == 0 || brain.reached("no room for a bed") || SetSpawn.isSetNear(brain.bot, at, 24) || !brain.bot.onGround()) return null;
        BlockPos portal = brain.memory().findLandmark(at, block -> block == Blocks.NETHER_PORTAL, brain::isSkipped);
        if (portal == null && brain.portal() != null) portal = brain.portal().stand;
        return portal != null && portal.closerThan(at, 8) ? SetSpawn.here(brain) : null;
    }

    /** One bed for that, when it comes past a village. */
    private Activity takeBed(Memory memory) {
        if (brain.count(Want.BED) > 0 || brain.portal() != null) return null;
        BlockPos at = brain.bot.blockPosition(), bed = memory.findLandmark(at, block -> block.defaultBlockState().is(BlockTags.BEDS), brain::isSkipped);
        return bed != null && bed.closerThan(at, BED_RANGE) ? new Activities.Mine(brain, bed) : null;
    }

    /** A boat catches a fall in the Nether, where water does not work. Only from planks it has left over, or null. */
    private Activity spareBoat() {
        if (brain.count(Want.BOAT) > 0 || brain.reached("spare boat") || !hasPlace(Want.TABLE) && brain.count(Want.TABLE) == 0) return null;
        // All five have to be of the same wood.
        long kinds = brain.bot.getInventory().getNonEquipmentItems().stream().filter(Want.PLANKS.matches).map(ItemStack::getItem).distinct().count();
        if (kinds != 1 || brain.count(Want.PLANKS) < BOAT_PLANKS) return null;
        brain.reach("spare boat");
        return new Activities.Craft(brain, Want.BOAT, 1);
    }

    /** Eats and heals before it goes in, because hungry and hurt it does not last there. Null when it is as ready as it can be. */
    private Activity getReady() {
        Activity bed = bedByThePortal();
        if (bed != null) return bed;
        int food = brain.bot.getFoodData().getFoodLevel();
        if (food < FULL && brain.bestFood() != null) return new Activities.Eat(brain);
        if (food >= FULL && brain.bot.getHealth() < READY_HEALTH) return new Activities.Rest(brain);
        if (food >= FULL) return spareBoat();
        // Out there in the dark it would only get hurt more, so it waits for the day in its hole.
        if (isNight()) return brain.bot.getHealth() < READY_HEALTH ? new Activities.Watch(brain, 100) : null;
        if (foodSearch >= FOOD_SEARCH_TICKS * 3) return null;
        // By day there may be something to hunt.
        foodSearch += LOOKING;
        Activity hunt = hunt(brain.memory());
        return hunt != null ? hunt : surface();
    }

    /** Below this height every cave is full of lava. */
    private Activity lookForLava(BlockPos at) {
        if (!brain.reached("looked around for lava")) {
            // It may be right behind it.
            brain.reach("looked around for lava");
            return new Activities.Watch(brain, 60);
        }
        return at.getY() > LAVA_HEIGHT + 4 ? digDown(LAVA_HEIGHT, 6000) : new Activities.Explore(brain, LAVA_HEIGHT, true);
    }

    /** The next step towards having this many blaze rods. */
    Activity towardsRods(int count) {
        if (brain.count(Want.BLAZE_ROD) >= count) return null;
        Memory memory = brain.memory();
        if (brain.bot.level().dimension() == Level.OVERWORLD && (isBare() || brain.lost() != null && brain.failedTrips() >= MOST_BARE_TRIPS)) return next();
        if (isBare()) return next();
        Shaft shaft = leaving == null || brain.failures() > 2 || brain.bot.level().dimension() != Level.NETHER ? null : shaft(leaving, false);
        if (shaft != null) return shaft;
        Activity pickUp = pickUp(memory);
        if (pickUp != null) return pickUp;
        if (brain.bot.level().dimension() != Level.NETHER) return towardsNether();
        if (!hasTool(Want.STONE_PICKAXE)) return obtain(Want.STONE_PICKAXE, 1);
        BlockPos known = brain.place(Landmarks.SPAWNER);
        BlockPos cage = known != null ? known : memory.findLandmark(brain.bot.blockPosition(), block -> block == Blocks.SPAWNER, brain::isSkipped);
        if (leaving != null && brain.failures() < 3) {
            Activity down = leaveCage(leaving);
            return down != null ? down : new StayAway(brain, leaving);
        }
        leaving = null;
        if (cage != null && cage.closerThan(brain.bot.blockPosition(), 9)) {
            Farm farm = Farm.around(brain, cage);
            if (farm != null && brain.hands.spareBlocks() >= farm.missing() + 8) {
                // First it heals under there, inside the rock.
                boolean ready = brain.pit() != null && brain.pit().equals(farm.below()) || brain.isSkipped(farm.below().asLong());
                return farm.isInside() || ready ? farm : Pit.at(brain, farm.below());
            }
        }
        // First the place to heal in, right where it fights.
        BlockPos near = memory.findLandmark(brain.bot.blockPosition(), block -> block == Blocks.SPAWNER, brain::isSkipped);
        if (near == null && known != null) near = known;
        if (near != null && near.closerThan(brain.bot.blockPosition(), 9) && (brain.pit() == null || !brain.pit().closerThan(near, 4))) {
            Pit pit = Pit.beside(brain, near);
            if (pit != null) return pit;
        }
        Activity blaze = hunt(memory, EntityTypes.BLAZE, known == null ? 40 : known.closerThan(brain.bot.blockPosition(), 12) ? 12 : 7);
        if (blaze != null) {
            watched = 0;
            return blaze;
        }
        BlockPos at = brain.bot.blockPosition();
        BlockPos spawner = memory.findLandmark(at, block -> block == Blocks.SPAWNER, brain::isSkipped);
        if (spawner != null) {
            brain.reach("blaze spawner found");
            if (spawner.closerThan(at, 7) && ++watched > WATCH_OFTEN) { // none come out, or not where it can see them
                watched = 0;
                brain.skip(spawner);
            }
            return spawner.closerThan(at, 7) ? new Activities.Watch(brain, 30) : new Activities.Go(brain, new Goals.Near(spawner, 5), true, 2400, spawner);
        }
        if (known != null && !brain.isSkipped(known.asLong()) && brain.failures() < 3) {
            if (!known.closerThan(at, 7)) return new Activities.Go(brain, new Goals.Near(known, brain.pit() == null ? 7 : 4), true, 2400, known);
            return new Activities.Watch(brain, 30);
        }
        BlockPos fortress = memory.findFortress(at, brain::isSkipped);
        if (fortress != null) {
            brain.reach("fortress found");
            return new Activities.LookInto(brain, fortress);
        }
        return new Activities.Explore(brain, null, brain.failures() > 0);
    }

    /** Down inside the tower until the blazes are gone, and then up again. Null when it is not in there, or done with that. */
    private Shaft shaft(BlockPos spawner, boolean leaves) {
        BlockPos deep = brain.place(Landmarks.SHAFT), at = brain.bot.blockPosition();
        Farm farm = deep == null || !spawner.closerThan(at, 60) ? null : Farm.around(brain, spawner);
        if (farm == null) return null;
        BlockPos hole = farm.below();
        int top = leaves ? deep.getY() + LEVEL : hole.getY();
        boolean in = Shaft.isIn(at, hole, deep.getY());
        if (away > Shaft.LONG_ENOUGH && (!in || at.getY() >= top)) {
            leaving = null;
            return null;
        }
        return in || farm.isInTheFloor() ? new Shaft(brain, hole, deep.getY(), top) : null;
    }

    /** Out of the cage the way it came, down through the floor and the rock: over the roof there are blazes waiting. Null when it is out. */
    private Activity leaveCage(BlockPos spawner) {
        BlockPos at = brain.bot.blockPosition(), portal = brain.portalThere();
        if (spawner == null || !spawner.closerThan(at, LEAVING) || brain.failures() > 1) return null;
        Farm farm = Farm.around(brain, spawner);
        if (farm == null) return null;
        if (farm.isInTheFloor()) return new Activities.Go(brain, new Goals.At(farm.below()), true, 600);
        // A portal right under them is no place to go to.
        return portal != null && !portal.closerThan(at, 5) && !portal.closerThan(spawner, NEAR_THEM) ? new Activities.Go(brain, new Goals.Near(portal, 3), true, 1800) {
            @Override
            boolean runsAway() {
                return true;
            }
        } : null;
    }

    /** One that is not angry yet, and close enough to make it that. */
    private boolean seesEnderman() {
        for (Memory.Sighting sighting : brain.memory().creatures().values()) {
            if (sighting.type() == EntityTypes.ENDERMAN && sighting.pos().distanceTo(brain.bot.position()) < STARE_RANGE && brain.visible(sighting) != null) return true;
        }
        return false;
    }

    /** The next step towards having this many ender pearls. */
    Activity towardsPearls(int count) {
        if (brain.count(Want.ENDER_PEARL) >= count) return null;
        Memory memory = brain.memory();
        Activity pickUp = pickUp(memory);
        if (pickUp != null) return pickUp;
        long close = memory.creatures().values().stream().filter(sighting -> sighting.type() == EntityTypes.ENDERMAN && sighting.pos().distanceTo(brain.bot.position()) < ENDERMEN_RANGE
                && brain.bot.level().getGameTime() - sighting.tick() < SEEN_LATELY).count();
        if (brain.goesRound() && brain.reached("at the " + Landmarks.WARPED) && brain.landmark() != null && seesEnderman()) brain.huntHere();
        // Where it knows there are always some, it does not have to see them first.
        boolean there = brain.knows(Landmarks.WARPED) && brain.landmark() == null;
        BlockPos place = brain.landmark();
        if (place != null && brain.failures() > 1) brain.huntElsewhere(); // no way to get there
        if (place != null) {
            boolean near = place.atY(brain.bot.getBlockY()).closerThan(brain.bot.blockPosition(), brain.reached("at the " + Landmarks.WARPED) ? BACK_TO_PLACE : CLOSE_TO_PLACE);
            // It knows the way: through the rock where that is in between, which is safer than out in the open as well.
            return near || brain.failures() == 0 ? new Activities.Go(brain, new Goals.Near(place, 8), true, 3600) {
                @Override
                State tick() {
                    boolean found = brain.goesRound() && brain.reached("at the " + Landmarks.WARPED) && brain.bot.onGround() && seesEnderman();
                    return found ? State.DONE : super.tick();
                }
            } : new Activities.Explore(brain, null, true);
        }
        if (close > 0 || there && (brain.shelter() == null || !brain.shelter().isGood()) || brain.shelter() != null && brain.shelter().isGood()) {
            Activity blocks = obtain(Want.COBBLE, Math.min(Shelter.BLOCKS, brain.count(Want.COBBLE) + Shelter.BLOCKS - brain.hands.spareBlocks()));
            if (brain.hands.spareBlocks() < Shelter.BLOCKS && blocks != null) return blocks;
            // One lasts for 65 hits, and that is 13 endermen. Out of axes it would have to use its fists.
            Activity axes = brain.count(Want.STONE_AXE) < AXES_LEFT ? obtain(Want.STONE_AXE, AXES) : null;
            if (axes != null && (brain.count(Want::isWeapon) == 0 || brain.failures() < 2)) return axes;
            Perch perch = brain.goesRound() ? Perch.near(brain) : null;
            if (perch != null) return perch;
            if (brain.goesRound()) {
                // Putting up a roof takes too long with them around. Somewhere on its way there is a better place.
                brain.huntElsewhere();
                BlockPos next = brain.landmark();
                if (next != null) return new Activities.Go(brain, new Goals.Near(next, 8), true, 3600);
            }
            Shelter shelter = Shelter.near(brain);
            if (shelter != null) return shelter;
            brain.note("  sees " + close + " endermen, but there is no place for a roof");
            if (there) brain.huntElsewhere();
        }
        // On to flat ground, or to where there are any.
        return new Activities.Explore(brain, null, brain.failures() > 0);
    }

    private Activity hunt(Memory memory, EntityType<?> type, double range) {
        return memory.creatures().values().stream().filter(sighting -> sighting.type() == type && !brain.isIgnored(sighting.id()))
                .filter(sighting -> sighting.pos().distanceTo(brain.bot.position()) < range)
                .min(Comparator.comparingDouble(sighting -> sighting.pos().distanceTo(brain.bot.position())))
                .map(sighting -> (Activity) new Activities.Hunt(brain, sighting)).orElse(null);
    }

    /** The nearest monster it remembers, or null. */
    Memory.Sighting nearestMonster() {
        return brain.memory().creatures().values().stream().filter(sighting -> brain.bot.level().getEntity(sighting.id()) instanceof Enemy)
                .filter(sighting -> !brain.isIgnored(sighting.id()) && sighting.type() != EntityTypes.ENDER_DRAGON)
                .min(Comparator.comparingDouble(sighting -> sighting.pos().distanceTo(brain.bot.position()))).orElse(null);
    }

    /** The kind of landmark that what it is after now is at, or null. */
    String headingFor() {
        if (brain.bot.level().dimension() == Level.NETHER) return brain.count(Want.BLAZE_ROD) < rods() ? Landmarks.SPAWNER : Landmarks.WARPED;
        if (hasAllForEyes()) return needsSnowballs() ? Landmarks.SNOW : Landmarks.STRONGHOLD;
        return brain.bot.getBlockY() > brain.surfaceHeight() - 12 && !brain.reached("early game done") ? Landmarks.VILLAGE : null;
    }

    int rods() {
        return brain.knows(Landmarks.EYES) ? KNOWN_RODS : RODS;
    }

    private int pearls() {
        return brain.knows(Landmarks.EYES) ? KNOWN_PEARLS : PEARLS;
    }

    private Activity inNether() {
        if (isBare()) {
            // Without anything it does not last here.
            BlockPos home = brain.memory().findLandmark(brain.bot.blockPosition(), block -> block == Blocks.NETHER_PORTAL, brain::isSkipped);
            if (home != null) return new Stronghold.GoBack(brain, home);
        }
        brain.reach("Nether");
        Activity rods = towardsRods(rods());
        if (rods != null) return rods;
        if (!brain.reached("blaze rods")) {
            brain.reach("blaze rods");
            leaveSpawner(brain.place(Landmarks.SPAWNER));
        }
        Shaft shaft = leaving == null || brain.failures() > 1 ? null : shaft(leaving, true);
        if (shaft != null) return shaft;
        Activity out = leaveCage(brain.place(Landmarks.SPAWNER));
        if (out != null) return out;
        Activity pearls = towardsPearls(pearls());
        if (pearls != null) return pearls;
        brain.reach("ender pearls");
        BlockPos portal = brain.portalThere();
        return portal != null && brain.failures() < 3 ? new Stronghold.GoBack(brain, portal) : new Activities.Explore(brain, null, brain.failures() > 0);
    }

    boolean hasAllForEyes() {
        int powder = brain.count(Want.BLAZE_ROD) * 2 + brain.count(Want.BLAZE_POWDER);
        return brain.count(Want.ENDER_EYE) > 0 || brain.count(Want.ENDER_PEARL) >= pearls() && powder >= pearls() || brain.reached("End portal found");
    }

    /** What it needs for the dragon, in a world where it knows where that is. Null when it has it all, or it takes too long. */
    private Activity supplies(Memory memory) {
        if (brain.reached("End portal found") || brain.bot.getBlockY() < UNDER_THE_SEA) return null;
        if (suppliesSince < 0) suppliesSince = brain.bot.tickCount;
        if (brain.bot.tickCount - suppliesSince > SUPPLIES_TICKS) return null;
        BlockPos at = brain.bot.blockPosition();
        Activity pickUp = pickUp(memory);
        if (pickUp != null) return pickUp;
        boolean disguised = brain.bot.getItemBySlot(EquipmentSlot.HEAD).is(Items.CARVED_PUMPKIN) || brain.count(Want.CARVED_PUMPKIN) > 0;
        if (!disguised && (brain.count(Want.SHEARS) > 0 || brain.count(Want.IRON) >= 2)) {
            BlockPos carved = memory.findLandmark(at, block -> block == Blocks.CARVED_PUMPKIN, brain::isSkipped);
            if (carved != null && carved.closerThan(at, VILLAGE_RANGE)) return new Activities.Mine(brain, carved);
            BlockPos pumpkin = memory.findLandmark(at, block -> block == Blocks.PUMPKIN, brain::isSkipped);
            if (pumpkin != null && pumpkin.closerThan(at, SUPPLIES_RANGE)) {
                Activity shears = obtain(Want.SHEARS, 1);
                return shears != null ? shears : new Activities.Carve(brain, pumpkin);
            }
        }
        if (brain.count(Want.BED) < BEDS) {
            BlockPos bed = memory.findLandmark(at, block -> block.defaultBlockState().is(BlockTags.BEDS), brain::isSkipped);
            if (bed != null && bed.closerThan(at, SUPPLIES_RANGE)) return new Activities.Mine(brain, bed);
        }
        if (!needsSnowballs()) {
            if (brain.count(Want.SNOWBALL) >= SNOWBALLS) brain.reach("supplies");
            return null;
        }
        Activity shovel = obtain(Want.STONE_SHOVEL, 1);
        if (shovel != null) return shovel;
        BlockPos snow = memory.findNearby(at, 24, state -> state.is(Blocks.SNOW), brain::isSkipped);
        if (snow != null) return new Activities.Mine(brain, snow);
        BlockPos place = brain.place(Landmarks.SNOW);
        return place.atY(at.getY()).closerThan(at, CLOSE_TO_ROOM) ? new Activities.Explore(brain, null, brain.failures() > 0) : new Activities.Travel(brain, place);
    }

    private boolean needsSnowballs() {
        return brain.knows(Landmarks.SNOW) && brain.count(Want.SNOWBALL) < SNOWBALLS && !brain.reached("supplies") && !brain.reached("End portal found")
                && (suppliesSince < 0 || brain.bot.tickCount - suppliesSince <= SUPPLIES_TICKS);
    }

    /** The next step towards the End. Null once it is there. */
    Activity towardsEnd() {
        if (brain.bot.level().dimension() == Level.END) return null;
        if (brain.bot.level().dimension() == Level.NETHER) return inNether();
        Memory memory = brain.memory();
        BlockPos at = brain.bot.blockPosition();
        int eyes = Math.min(brain.count(Want.ENDER_PEARL), brain.count(Want.BLAZE_ROD) * 2 + brain.count(Want.BLAZE_POWDER));
        if (eyes > 0) return obtain(Want.ENDER_EYE, brain.count(Want.ENDER_EYE) + eyes);
        brain.reach("eyes of ender");
        Activity supplies = supplies(memory);
        if (supplies != null) return supplies;
        BlockPos portal = memory.findLandmark(at, block -> block == Blocks.END_PORTAL, brain::isSkipped);
        if (portal != null) return new Stronghold.StepIn(brain, portal);
        // Silverfish keep coming out of it.
        BlockPos spawner = memory.findLandmark(at, block -> block == Blocks.SPAWNER, brain::isSkipped), frame = Stronghold.emptyFrame(brain);
        if (frame != null) brain.reach("End portal found");
        if (spawner != null && frame != null && spawner.closerThan(frame, 12)) return new Activities.Mine(brain, spawner);
        if (frame != null) return new Stronghold.PutEye(brain, frame);
        BlockPos open = Stronghold.opened(brain);
        if (open != null) return new Stronghold.StepIn(brain, open);
        if (brain.reached("End portal found")) {
            // The ones it left out before.
            brain.retry();
            return new Activities.Watch(brain, 30);
        }
        BlockPos room = brain.place(Landmarks.STRONGHOLD);
        if (room == null) return new Activities.Explore(brain, null, brain.failures() > 0);
        if (!room.atY(at.getY()).closerThan(at, CLOSE_TO_ROOM)) return new Activities.Travel(brain, room);
        if (brain.failures() > 0) {
            // Water or something else is in the way here, so it starts from another side.
            double angle = Math.PI * 0.7 * digSide++;
            BlockPos start = room.offset((int) (DIG_AROUND * Math.cos(angle)), 0, (int) (DIG_AROUND * Math.sin(angle)));
            return new Activities.Go(brain, new Goals.Towards(start.getX(), start.getZ(), brain.surfaceHeight() + 24, 4), false, 900);
        }
        // From the side of the stairs: under the portal is lava.
        return new Activities.Go(brain, new Goals.Near(room.offset(0, 1, 4), 2), true, 6000);
    }

    private int buckets() {
        return brain.count(Want.BUCKET) + brain.count(Want.WATER_BUCKET) + brain.count(Want.LAVA_BUCKET);
    }

    private int ironNeeded() {
        return Math.max(0, BUCKETS - buckets()) * 3 + (needsIronPickaxe() ? 3 : 0) + (brain.count(Want.SHIELD) == 0 ? 1 : 0) + (brain.count(Want.FLINT_AND_STEEL) == 0 ? 1 : 0)
                + (needsPiece(Want.IRON_CHESTPLATE) ? 8 : 0) + (needsPiece(Want.IRON_LEGGINGS) ? 7 : 0);
    }

    /** Only worth it when it is a long way down to the lava. */
    private boolean needsIronPickaxe() {
        if (brain.count(Want.IRON_PICKAXE) > 0 || brain.reached("early game done")) return false;
        BlockPos lava = brain.memory().findLava(brain.bot.blockPosition().atY(brain.surfaceHeight()), brain::isSkipped);
        return lava == null || lava.getY() < 0;
    }

    /** Armor doubles how often it gets out of the Nether with something, but only where it knows of enough iron it is worth the time. */
    private boolean needsPiece(Want piece) {
        return brain.memory().isPractised() && brain.count(piece) == 0 && !brain.isWearing(piece) && !brain.reached("early game done");
    }

    private boolean needsIron() {
        return ironNeeded() > 0;
    }

    private int wood() {
        return brain.count(Want.LOG) * 4 + brain.count(Want.PLANKS) + brain.count(Want.STICK) / 2;
    }

    /** The next thing to do to have this many of something, or null when it already does. */
    private Activity obtain(Want want, int count) {
        int have = brain.count(want);
        if (have >= count) return null;
        if (want == Want.IRON) return smeltIron(count - have);
        if (want.recipe != null) {
            int times = (count - have + want.makes - 1) / want.makes;
            for (Want part : Want.values()) {
                int each = 0;
                for (String row : want.recipe) each += (int) row.chars().filter(letter -> letter != ' ' && Want.ingredient((char) letter) == part).count();
                if (part == Want.PLANKS || each == 0) continue;
                Activity missing = obtain(part, each * times);
                if (missing != null) return missing;
            }
            // Planks last: the other ingredients may use some up.
            int planks = 0;
            for (String row : want.recipe) planks += (int) row.chars().filter(letter -> letter == 'P').count();
            if (want.needsTable() && !hasPlace(Want.TABLE)) planks = Math.max(planks, 0) + 4;
            Activity missing = planks == 0 ? null : obtain(Want.PLANKS, planks * times);
            if (missing != null) return missing;
            if (want.needsTable() && !hasPlace(Want.TABLE)) return new Activities.Craft(brain, Want.TABLE, 1);
            return new Activities.Craft(brain, want, times);
        }
        if (want.tool != null && !hasTool(want.tool)) return obtain(want.tool, 1);
        return gather(want);
    }

    private Activity smeltIron(int count) {
        if (brain.count(Want.RAW_IRON) < count) return obtain(Want.RAW_IRON, count);
        Activity fuel = fuelFor(count);
        if (fuel != null) return fuel;
        int furnaces = Activities.Smelt.furnacesFor(count);
        if (brain.count(Want.FURNACE) < furnaces && brain.count(Want.COBBLE) >= furnaces * 8) return obtain(Want.FURNACE, furnaces);
        if (!hasPlace(Want.FURNACE)) return obtain(Want.FURNACE, 1);
        return new Activities.Smelt(brain, Want.RAW_IRON.matches, count);
    }

    private boolean hasFuel(int items) {
        // Every furnace may waste up to one piece, and a table takes four planks.
        return brain.count(Want.COAL) * 8 + Math.max(0, brain.count(Want.PLANKS) - 4) * 1.5 >= items + 2 * Activities.Smelt.furnacesFor(items);
    }

    /** Coal if it is close by, and otherwise planks. */
    private Activity fuelFor(int items) {
        if (hasFuel(items)) return null;
        int planks = brain.count(Want.PLANKS);
        BlockPos at = brain.bot.blockPosition(), ore = brain.memory().findLandmark(at, Want.COAL.source, brain::isSkipped);
        // Down in a mine the next tree is a long way up.
        boolean below = at.getY() < brain.surfaceHeight() - 12;
        if (ore != null && ore.distManhattan(at) < (below ? 80 : 24)) return new Activities.Mine(brain, ore);
        return obtain(Want.PLANKS, planks + 4);
    }

    /** Has the table or furnace, or remembers one close by. */
    private boolean hasPlace(Want want) {
        if (brain.count(want) > 0) return true;
        BlockPos at = brain.bot.blockPosition();
        BlockPos known = brain.memory().findLandmark(at, block -> block == (want == Want.TABLE ? Blocks.CRAFTING_TABLE
                : Blocks.FURNACE), brain::isSkipped);
        return known != null && known.distManhattan(at) <= (want == Want.TABLE ? Activities.Workshop.TABLE_CLOSE : 20);
    }

    private boolean hasTool(Want least) {
        return brain.count(Want.IRON_PICKAXE) > 0 || brain.count(Want.STONE_PICKAXE) > 0 || least == Want.WOODEN_PICKAXE && brain.count(Want.WOODEN_PICKAXE) > 0;
    }

    private Activity gather(Want want) {
        Memory memory = brain.memory();
        BlockPos at = brain.bot.blockPosition();
        BlockPos target = want == Want.COBBLE ? memory.findNearby(at, 20, state -> want.source.test(state.getBlock()), brain::isSkipped)
                : want == Want.RAW_IRON ? memory.findVein(at, Math.max(1, ironNeeded() - brain.count(Want.IRON) - brain.count(Want.RAW_IRON)), want.source, brain::isSkipped) : memory.findLandmark(at, want.source, brain::isSkipped);
        if (target != null && target.distManhattan(at) < 160) return new Activities.Mine(brain, target);
        return switch (want) {
            case COBBLE -> digDown(at.getY() - 4, 600);
            case RAW_IRON -> at.getY() > IRON_HEIGHT + 8 ? digDown(IRON_HEIGHT, 4000) : new Activities.Explore(brain, IRON_HEIGHT, true);
            default -> surface();
        };
    }

    /** For when nothing works here. */
    Activity elsewhere() {
        return brain.bot.getBlockY() < brain.surfaceHeight() - 12 ? new Activities.Explore(brain, brain.bot.getBlockY(), true) : surface();
    }

    /** Not next to water, which would come along. */
    private Activity digDown(int height, int limit) {
        BlockPos at = brain.bot.blockPosition(), water = brain.memory().findWater(at);
        boolean wet = brain.bot.isInWater() || water != null && water.closerThan(at, SHORE);
        if (wet || brain.failures() > 1) return brain.bot.getBlockY() < brain.surfaceHeight() - 12 ? new Activities.Explore(brain, at.getY(), true) : surface();
        return new Activities.Go(brain, new Goals.Down(height), true, limit);
    }

    private Activity surface() {
        int height = brain.surfaceHeight();
        if (brain.bot.getBlockY() < height - 12) return new Activities.Explore(brain, height, true);
        // Over the ground if it can, because it would rather tunnel through a hill than walk around it.
        return new Activities.Explore(brain, null, brain.failures() > 1);
    }

    private Activity hunt(Memory memory) {
        return memory.creatures().values().stream().filter(sighting -> PREY.contains(sighting.type()) && !brain.isIgnored(sighting.id()))
                .filter(sighting -> sighting.pos().distanceTo(brain.bot.position()) < 64)
                .min(Comparator.comparingDouble(sighting -> sighting.pos().distanceTo(brain.bot.position())))
                .map(sighting -> (Activity) new Activities.Hunt(brain, sighting)).orElse(null);
    }

    boolean seesPearl() {
        return brain.memory().creatures().values().stream().anyMatch(sighting -> Want.ENDER_PEARL.matches.test(sighting.item()) && !brain.isIgnored(sighting.id())
                && sighting.pos().distanceTo(brain.bot.position()) < PEARL_RANGE);
    }

    private Activity pickUp(Memory memory) {
        return memory.creatures().values().stream()
                .filter(sighting -> !sighting.item().isEmpty() && !brain.isIgnored(sighting.id()) && isUseful(sighting.item()))
                .filter(sighting -> sighting.pos().distanceTo(brain.bot.position()) < (Want.BLAZE_ROD.matches.test(sighting.item()) ? 24 : Want.ENDER_PEARL.matches.test(sighting.item()) ? PEARL_RANGE : 9))
                .min(Comparator.comparingDouble(sighting -> sighting.pos().distanceTo(brain.bot.position())))
                .map(sighting -> (Activity) new Activities.PickUp(brain, sighting)).orElse(null);
    }

    private boolean isUseful(ItemStack stack) {
        if (Hands.isSpare(stack) && brain.hands.spareBlocks() > 40) return false;
        return Want.isWorthPickingUp(stack);
    }
}
