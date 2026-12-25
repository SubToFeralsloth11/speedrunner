package dev.speedrunner;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Many short fights in a closed arena, to see how well the bot does against each kind of monster.
 * -Dspeedrunner.drill=zombie,2xzombie,skeleton, or nether:2xblazeshieldbridge for the Nether and a narrow bridge without railings,
 * and off2xblazeshieldbridge when they start next to the bridge.
 */
final class Drill {
    private static final int ROUNDS = 20, ROUND_TICKS = 1200;
    private static final Vec3 START = new Vec3(0.5, 201, 0.5);

    private final String[] fights;
    private final boolean nether;
    private ServerLevel level;
    private BotPlayer bot;
    private int fight = -1, round = ROUNDS, tick;
    private int wins, time, hits, crits;
    private float lost, health;
    private boolean met, over, falling, burning, drowning, hurt, ledge;

    private Drill(String[] fights, boolean nether) {
        this.nether = nether;
        this.fights = fights;
    }

    static void register() {
        String fights = System.getProperty("speedrunner.drill");
        if (fights == null) return;
        Drill drill = new Drill(fights.replace("nether:", "").split(","), fights.startsWith("nether:"));
        ServerLifecycleEvents.SERVER_STARTED.register(drill::start);
        ServerTickEvents.END_SERVER_TICK.register(drill::tick);
    }

    private void start(MinecraftServer server) {
        level = server.getLevel(nether ? Level.NETHER : Level.OVERWORLD);
        run("gamerule spawn_mobs false", "gamerule mob_griefing false", "gamerule advance_time false", "time set midnight", "difficulty normal", "forceload add -48 -48 47 47",
                "fill -12 200 -12 12 200 12 stone", "fill -12 201 -12 12 205 12 stone outline", "fill -11 201 -11 11 205 11 air");
        bot = BotPlayer.create(server, level, START);
        server.tickRateManager().requestGameToSprint(Integer.MAX_VALUE);
    }

    private void tick(MinecraftServer server) {
        if (bot == null) return;
        if (tick > 0 && !over) {
            lost += Math.max(0, health - bot.getHealth());
            health = bot.getHealth();
            boolean empty = level.getEntities(bot, bot.getBoundingBox().inflate(30), e -> e.entityTags().contains("foe") && e.isAlive()).isEmpty();
            if (!empty) met = true;
            // Endermen may only have teleported away.
            if (empty && fights[fight].endsWith("enderman")) empty = java.util.stream.StreamSupport.stream(level.getAllEntities().spliterator(), false).noneMatch(e -> e.entityTags().contains("foe") && e.isAlive());
            boolean won = drowning ? !bot.isUnderWater() && tick > 60 && bot.getY() > 207 : ledge ? bot.onGround() && tick > 40 && bot.getY() > 206 : falling ? landed() : empty && met;
            if (!won && health > 0 && tick++ < (falling && !drowning ? 160 : ROUND_TICKS)) return;
            if ((won || hurt) && health > 0) wins++; // hurt, it is enough to live
            time += tick;
            round++;
        }
        if (round >= ROUNDS) {
            if (fight >= 0) report();
            if (++fight >= fights.length) {
                bot = null;
                server.halt(false);
                return;
            }
            round = wins = time = 0;
            lost = 0;
            hits = bot.brain().fighter.hits();
            crits = bot.brain().fighter.crits();
        }
        if (!bot.isAlive()) {
            if (server.getPlayerList().getPlayers().contains(bot)) { // wait for the dead one to leave
                over = true;
                return;
            }
            bot = BotPlayer.create(server, level, START);
            hits = crits = 0; // a new bot counts from zero
        }
        run("fill -11 201 -11 11 205 11 air"); // what the last round left standing
        run("kill @e[type=!player]", "kill @e[type=item]", "effect clear Speedrunner", "item replace entity Speedrunner hotbar.0 with stone_axe",
                "item replace entity Speedrunner weapon.offhand with " + (fights[Math.max(fight, 0)].contains("shield") ? "shield" : "air"), "tp Speedrunner 0.5 201 0.5 0 0");
        bot.setHealth(20);
        bot.clearFire();
        bot.setAirSupply(bot.getMaxAirSupply());
        if (drowning) run("fill -11 201 -11 11 212 11 air", "fill -12 206 -12 12 212 12 air", "fill -12 200 -12 12 200 12 stone", "clear Speedrunner cobblestone");
        burning = fights[fight].equals("burn");
        drowning = fights[fight].equals("drown");
        if (drowning) {
            startFall(server, 0);
            // A flooded hole, three blocks of rock over it, and a lake on top of that.
            run("fill -4 201 -4 4 211 4 stone", "fill 0 201 0 0 204 0 water", "fill -3 208 -3 3 210 3 water", "fill -4 211 -4 4 211 4 air",
                    "item replace entity Speedrunner hotbar.1 with stone_pickaxe", "item replace entity Speedrunner hotbar.2 with cobblestone 32");
            return;
        }
        if (burning) {
            startFall(server, 0);
            bot.setRemainingFireTicks(300);
            return;
        }
        bot.getFoodData().setFoodLevel(18);
        ledge = fights[fight].equals("ledge");
        if (ledge) { // off a cliff without water, with only blocks to save it
            startFall(server, 24);
            run("clear Speedrunner water_bucket", "item replace entity Speedrunner hotbar.1 with cobblestone 32", "fill -3 206 -11 -1 224 11 stone",
                    "tp Speedrunner -1.5 225 0.5 -90 20");
            bot.push(0.45, 0.35, 0);
            return;
        }
        if (fights[fight].startsWith("fall")) {
            startFall(server, Integer.parseInt(fights[fight].substring(4)));
            return;
        }
        String name = fights[fight].replace("shield", "").replace("hurt", "").replace("bridge", "").replace("off", "").replace("snow", "").replace("mixed", "").replace("roof", "");
        boolean roof = fights[fight].startsWith("roof");
        run(fights[fight].contains("snow") ? "item replace entity Speedrunner hotbar.5 with snowball 16" : "clear Speedrunner snowball",
                fights[fight].contains("snow") ? "item replace entity Speedrunner hotbar.6 with snowball 16" : "clear Speedrunner snowball");
        boolean off = fights[fight].startsWith("off");
        boolean bridge = fights[fight].endsWith("bridge");
        run("fill -12 200 -12 12 205 12 " + (bridge ? "air" : "stone outline"), "fill -11 201 -11 11 205 11 air", "fill -12 200 -12 12 200 12 " + (bridge ? "air" : "nether_bricks"),
                bridge ? "fill -2 200 -20 2 200 20 nether_bricks" : "fill 0 199 0 0 199 0 air", "tp Speedrunner 0.5 201 0.5 0 0");
        hurt = fights[fight].startsWith("hurt");
        run("clear Speedrunner cobblestone", "clear Speedrunner cooked_beef");
        if (nether) run("item replace entity Speedrunner hotbar.3 with cobblestone 64",
                "item replace entity Speedrunner hotbar.1 with cobblestone 64", "item replace entity Speedrunner hotbar.2 with cooked_beef 8", "item replace entity Speedrunner hotbar.4 with iron_pickaxe");
        if (hurt) {
            run("item replace entity Speedrunner hotbar.1 with cobblestone 32", "item replace entity Speedrunner hotbar.2 with cooked_beef 8");
            bot.setHealth(8);
        }
        int count = 1;
        if (name.contains("x")) {
            count = Integer.parseInt(name.substring(0, name.indexOf('x')));
            name = name.substring(name.indexOf('x') + 1);
        }
        for (int i = 0; i < count; i++) run("summon " + name + " " + (off ? 8 : bridge ? i % 3 - 1 : i * 3 - 2) + ".5 " + (off ? 203 : 201) + " " + (bridge ? 8 + i / 3 * 2 : 8) + ".5 {Tags:[\"foe\"],PersistenceRequired:1b}");
        // Blazes higher up behind wither skeletons, like in a fortress.
        if (name.equals("wither_skeleton") && fights[fight].contains("mixed")) {
            for (int i = 0; i < 2; i++) run("summon blaze " + (i * 6 - 2) + ".5 203 10.5 {Tags:[\"foe\"],PersistenceRequired:1b}");
        }
        // An enderman does not start it, so the bot has to.
        // Wide, so that they come back after they teleport.
        if (name.equals("enderman")) run("fill -12 201 -12 12 208 12 air", "fill -45 200 -45 45 200 45 nether_bricks", "tp Speedrunner 0.5 201 0.5 0 0");
        if (roof) {
            bot.brain().shelter(null);
            bot.brain().order(new Order("drill", false, () -> {
                Shelter shelter = Shelter.near(bot.brain());
                return shelter != null ? shelter : new Activities.Watch(bot.brain(), 20);
            }, line -> {}));
        } else if (name.equals("enderman")) {
            level.getEntities(bot, bot.getBoundingBox().inflate(30), e -> e.entityTags().contains("foe")).stream().findFirst().ifPresent(foe -> {
                bot.memory().remember(foe, level.getGameTime());
                Memory.Sighting sighting = bot.memory().creatures().get(foe.getUUID());
                bot.brain().order(new Order("drill", false, () -> new Activities.Hunt(bot.brain(), sighting), line -> {}));
            });
        }
        health = bot.getHealth();
        met = over = falling = false;
        tick = 1;
    }

    /** Drops it from this many blocks up with a water bucket. It has to land unhurt and take the water back. */
    private void startFall(MinecraftServer server, int height) {
        run("item replace entity Speedrunner hotbar.3 with water_bucket", "fill -12 206 -12 12 225 12 air",
                "tp Speedrunner 0.5 " + (201 + height) + " 0.5 0 20");
        health = 20;
        met = over = false;
        falling = true;
        tick = 1;
    }

    private boolean landed() {
        return tick > 60 && bot.brain().count(Want.WATER_BUCKET) > 0 && (burning ? !bot.isOnFire() && bot.getHealth() > 14 : bot.getHealth() > 19) && bot.getY() < 203;
    }

    private void report() {
        System.out.printf("[run] %-14s won %d of %d, health lost per fight %.1f, %.1f seconds, crits %d of %d hits%n", fights[fight], wins, ROUNDS,
                lost / ROUNDS, time / 20.0 / ROUNDS, bot.brain().fighter.crits() - crits, bot.brain().fighter.hits() - hits);
    }

    private void run(String... commands) {
        for (String command : commands) level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
    }
}
