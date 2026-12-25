package dev.speedrunner;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Runs the bot on a server without players, as fast as the machine can, and prints what it did. Turned on with
 * -Dspeedrunner.train=[ticks], the number of ticks a run may take. -Dspeedrunner.action=[name] asks for an action at the start,
 * and -Dspeedrunner.setup=[commands] runs commands before it, separated by semicolons. See placeNear for the one of its own.
 */
final class Trainer {
    private static final int CHUNK_RADIUS = 5;
    private static final int STUCK_REPORT = 80, BIG_HIT = 4, NOTES = 100, FIGHT_REPORT = Integer.getInteger("speedrunner.fightReport", 10);

    private final int maxTicks;
    private BotPlayer bot;
    private int ticks;
    private static final int BLACK_BOX = 44;

    private final List<String> blackBox = new ArrayList<>();
    private final Map<Want, Integer> got = new EnumMap<>(Want.class);
    private final Set<BlockPos> noted = new HashSet<>();
    private boolean falling;
    private float health;
    private Vec3 stood;
    private int stoodSince;
    private long chunk = Long.MIN_VALUE;

    private Trainer(int maxTicks) {
        this.maxTicks = maxTicks;
    }

    static void register() {
        Integer ticks = Integer.getInteger("speedrunner.train");
        if (ticks == null) return;
        Trainer trainer = new Trainer(ticks);
        ServerLifecycleEvents.SERVER_STARTED.register(trainer::start);
        ServerTickEvents.START_SERVER_TICK.register(trainer::before);
        ServerTickEvents.END_SERVER_TICK.register(trainer::after);
    }

    private void start(MinecraftServer server) {
        ServerLevel level = server.overworld();
        BlockPos spawn = level.getRespawnData().pos();
        level.getChunk(spawn);
        BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, spawn);
        bot = BotPlayer.create(server, level, Vec3.atBottomCenterOf(top));
        bot.brain().keepDiary(this::print);
        before(server); // so that the commands have a world to change
        for (String command : System.getProperty("speedrunner.setup", "").split(";")) {
            if (command.startsWith("near ")) placeNear(server, command.trim().split(" "));
            else if (!command.isBlank()) server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command.trim());
        }
        String action = System.getProperty("speedrunner.action");
        if (action != null) {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "execute as " + bot.getScoreboardName() + " run speedrunner action " + action);
        }
        server.tickRateManager().requestGameToSprint(maxTicks + 100);
        print("spawned at " + top.toShortString());
    }

    /** near [dimension] [structure] [distance]: puts it on open ground this far from the nearest one, in a random direction. */
    private void placeNear(MinecraftServer server, String[] words) {
        ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, Identifier.parse(words[1])));
        var structure = server.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(ResourceKey.create(Registries.STRUCTURE, Identifier.parse(words[2])));
        var found = level.getChunkSource().getGenerator().findNearestMapStructure(level, HolderSet.direct(structure), BlockPos.ZERO, 100, false);
        double angle = bot.getRandom().nextDouble() * Math.PI * 2, distance = Double.parseDouble(words[3]);
        long x = Math.round(found.getFirst().getX() + Math.cos(angle) * distance), z = Math.round(found.getFirst().getZ() + Math.sin(angle) * distance);
        print(words[2] + " at " + found.getFirst().toShortString() + ", starting near " + x + " " + z);
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "execute in " + words[1] + " run spreadplayers " + x + " " + z + " 0 30 "
                + (level.dimensionType().hasCeiling() ? "under 100 " : "") + "false " + bot.getScoreboardName());
    }

    /** Running this fast, the world around the bot has to be waited for. */
    private void before(MinecraftServer server) {
        if (bot == null || bot.isRemoved()) return;
        int x = bot.getBlockX() >> 4, z = bot.getBlockZ() >> 4;
        long here = BlockPos.asLong(x, bot.level().dimension().hashCode() & 1023, z);
        if (here == chunk) return;
        chunk = here;
        for (int dx = -CHUNK_RADIUS; dx <= CHUNK_RADIUS; dx++) {
            for (int dz = -CHUNK_RADIUS; dz <= CHUNK_RADIUS; dz++) bot.level().getChunk(x + dx, z + dz);
        }
    }

    private void after(MinecraftServer server) {
        if (bot == null) return;
        ticks++;
        if (health - bot.getHealth() >= BIG_HIT) {
            print(String.format("  HIT %.0f by %s at %s with %s: %s", health - bot.getHealth(), bot.getLastDamageSource(), bot.blockPosition().toShortString(),
                    bot.brain().doing(), bot.brain().walker.describe()));
        }
        health = bot.getHealth();
        for (Want want : new Want[] {Want.BLAZE_ROD, Want.ENDER_PEARL}) {
            if (bot.brain().count(want) > got.getOrDefault(want, 0)) {
                got.put(want, bot.brain().count(want));
                print("GOT " + want + " " + got.get(want));
            }
        }
        recordFall();
        recordFight();
        if (stood == null || stood.distanceTo(bot.position()) > 1.5) {
            stood = bot.position();
            stoodSince = ticks;
        } else if ((ticks - stoodSince) % STUCK_REPORT == STUCK_REPORT - 1) {
            print("  still at " + stood + " with " + bot.brain().doing() + ": " + bot.brain().walker.describe());
        }
        if (ticks % 400 == 0 && bot.level().dimension() != Level.OVERWORLD) {
            var all = bot.level().getEntitiesOfClass(net.minecraft.world.entity.monster.EnderMan.class, bot.getBoundingBox().inflate(128));
            long n32 = all.stream().filter(e -> e.distanceTo(bot) < 32).count(), n64 = all.stream().filter(e -> e.distanceTo(bot) < 64).count(), los = all.stream().filter(e -> e.distanceTo(bot) < 64 && bot.hasLineOfSight(e)).count();
            long known = bot.memory().creatures().values().stream().filter(c -> c.type() == net.minecraft.world.entity.EntityTypes.ENDERMAN).count();
            var kinds = new TreeMap<String, Integer>();
            for (var e : bot.level().getAllEntities()) if (e instanceof net.minecraft.world.entity.Mob) kinds.merge(e.getName().getString(), 1, Integer::sum);
            print("ENDERMEN 32: " + n32 + " 64: " + n64 + " 128: " + all.size() + " in sight " + los + " known " + known + " biome " + bot.level().getBiome(bot.blockPosition()).getRegisteredName() + " at " + bot.blockPosition().toShortString() + " all " + kinds);
        }
        if (ticks % 1500 == 0 && ticks >= 1500 && bot.level().dimension() != Level.OVERWORLD) {
            var lvl = bot.level();
            var all = lvl.getEntitiesOfClass(net.minecraft.world.entity.monster.EnderMan.class, bot.getBoundingBox().inflate(150, 100, 150));
            record Spot(int score, BlockPos pos) {}
            List<Spot> spots = new ArrayList<>();
            for (int x = -50; x <= 140; x += 3) for (int z = -110; z <= 130; z += 3) {
                if (!lvl.hasChunk(x >> 4, z >> 4)) continue;
                for (int y = 32; y < 115; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!lvl.getBlockState(pos.below()).is(Blocks.WARPED_NYLIUM) || !lvl.getBlockState(pos).getCollisionShape(lvl, pos).isEmpty() || !lvl.getBlockState(pos.above()).isAir()) continue;
                    Vec3 eye = new Vec3(x + 0.5, y + 1.6, z + 0.5);
                    int n = 0;
                    for (var e : all) if (e.getEyePosition().distanceTo(eye) < 50 && lvl.clip(new net.minecraft.world.level.ClipContext(eye, e.getEyePosition(), net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, bot)).getType() == net.minecraft.world.phys.HitResult.Type.MISS) n++;
                    spots.add(new Spot(n, pos));
                }
            }
            for (Spot spot : spots) if (spot.score() >= 2) print("SPOT " + spot.score() + " " + spot.pos().toShortString());
            print("SPOTS " + spots.size() + " endermen " + all.size());
        }
        if (ticks % 200 == 0) {
            print(String.format("  at %d %d %d, health %.0f, food %d, %s", bot.getBlockX(), bot.getBlockY(), bot.getBlockZ(), bot.getHealth(),
                    bot.getFoodData().getFoodLevel(), bot.brain().doing()));
        }
        if (ticks % NOTES == 0 || !bot.isAlive() || ticks >= maxTicks) takeNotes();
        if (bot.isAlive() && ticks < maxTicks) return;
        print(bot.isAlive() ? "out of time" : "died: " + bot.brain().death());
        print("inventory " + inventory());
        print(String.format("hits %d, crits %d", bot.brain().fighter.hits(), bot.brain().fighter.crits()));
        for (Map.Entry<String, Integer> entry : bot.brain().milestones().entrySet()) print("milestone " + entry.getKey() + " " + clock(entry.getValue()));
        bot = null;
        server.halt(false);
    }

    /** What it saw in the Overworld, for training/learn.py to teach the next runs in this world. */
    private void takeNotes() {
        if (bot.level().dimension() != Level.OVERWORLD) return;
        bot.memory().worthTelling().forEach((pos, block) -> {
            if (noted.add(pos)) System.out.println("[saw] " + (Want.RAW_IRON.source.test(block) ? "iron" : Want.COAL.source.test(block) ? "coal" : block == Blocks.CHEST ? "chest" : Want.RAW_GOLD.source.test(block) ? "gold" : block == Blocks.GRAVEL ? "gravel" : block == Blocks.LAVA ? "lava" : "water")
                    + " " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
        });
    }

    /** Prints what happened just before it fell far or landed in lava. */
    private void recordFall() {
        Route.Step next = bot.brain().walker.legs.nextStep();
        blackBox.add(String.format("%.1f %.1f %.1f%s keys %.0f %.0f%s v %.2f %.2f %.2f to %s, %s", bot.getX(), bot.getY(), bot.getZ(), bot.onGround() ? " ground" : "",
                bot.zza, bot.xxa, bot.isShiftKeyDown() ? " sneak" : "", bot.getDeltaMovement().x, bot.getDeltaMovement().y, bot.getDeltaMovement().z,
                next == null ? "nothing" : next.x() + " " + next.y() + " " + next.z() + " " + next.move() + (next.place() ? " place" : ""), bot.brain().doing()) + under());
        if (blackBox.size() > BLACK_BOX) blackBox.removeFirst();
        boolean bad = bot.fallDistance > 6 || bot.isInLava();
        if (bad && !falling) {
            print("  FELL " + (bot.isInLava() ? "in lava" : "far"));
            for (int i = 0; i < blackBox.size(); i += 2) System.out.println("[run]      " + blackBox.get(i));
        }
        falling = bad || falling && !bot.onGround();
    }

    /** Who is close to it in a fight, whether it sees them, and which one it is fighting. */
    private void recordFight() {
        if (ticks % FIGHT_REPORT != 0 || bot.tickCount - bot.getLastHurtByMobTimestamp() > 100 && bot.brain().foe() == null) return;
        StringBuilder text = new StringBuilder(String.format("    fight, health %.0f at %.1f %.1f %.1f%s%s:", bot.getHealth(), bot.getX(), bot.getY(), bot.getZ(), bot.isBlocking() ? " blocking" : "",
                (bot.isOnFire() ? " burning" : "") + String.format(" charge %.2f, %s", bot.getAttackStrengthScale(0), bot.getMainHandItem().getItem())
                        + (bot.brain().foe() != null && bot.brain().hands.crosshairOn(bot.brain().foe(), Hands.HIT_REACH) ? " in reach" : "")));
        for (LivingEntity creature : bot.level().getEntitiesOfClass(LivingEntity.class, bot.getBoundingBox().inflate(16), e -> e != bot && e.isAlive())) {
            Memory.Sighting seen = bot.memory().creatures().get(creature.getUUID());
            text.append(String.format(" %s%s %.0f/%.0f %.0f away, %.0f up%s,", creature == bot.brain().foe() ? "*" : "", creature.getName().getString(), creature.getHealth(), (float) creature.getArmorValue(), creature.distanceTo(bot),
                    creature.getY() - bot.getY(), seen == null ? " unseen" : bot.brain().visible(seen) == null ? " out of sight" : ""));
        }
        print(text.toString());
    }

    /** What it believes is under it, and what is there. */
    private String under() {
        StringBuilder text = new StringBuilder(", under");
        BlockPos feet = BlockPos.containing(bot.position().add(bot.getDeltaMovement().multiply(2.5, 0, 2.5)).add(0, 0.2, 0));
        for (int down = 0; down <= 5; down++) {
            BlockPos pos = feet.below(down);
            byte kind = bot.memory().kind(pos.getX(), pos.getY(), pos.getZ());
            text.append(' ').append(kind).append(kind == Cells.SOLID ? Cells.state(bot.memory().cell(pos.getX(), pos.getY(), pos.getZ())).getBlock().getDescriptionId() : "")
                    .append('/').append(bot.level().getBlockState(pos).getBlock().getDescriptionId());
        }
        return text.toString().replace("block.minecraft.", "");
    }

    private String inventory() {
        Map<String, Integer> items = new TreeMap<>();
        Inventory inventory = bot.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty()) items.merge(stack.getHoverName().getString(), stack.getCount(), Integer::sum);
        }
        return items.toString();
    }

    private void print(String line) {
        System.out.println("[run " + clock(ticks) + "] " + line);
    }

    private static String clock(int ticks) {
        return String.format("%d:%02d", ticks / 1200, ticks / 20 % 60);
    }
}
