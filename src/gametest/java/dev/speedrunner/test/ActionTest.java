package dev.speedrunner.test;

import com.mojang.brigadier.suggestion.Suggestion;
import dev.speedrunner.BotPlayer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Predicate;

/** Asks for every action in chat, in a world without cheats, with everything it needs lying around. */
public class ActionTest implements FabricClientGameTest {
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private ClientGameTestContext game;
    private TestSingleplayerContext world;

    @Override
    public void runTest(ClientGameTestContext context) {
        game = context;
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> chat.add(message.getString()));
        try (TestSingleplayerContext created = context.worldBuilder().adjustSettings(ui -> ui.setAllowCommands(false)).create()) {
            world = created;
            server("gamerule spawn_mobs false");
            server("gamemode creative @a");
            server("time set noon");
            server("tp @a 0.5 -52 -8.5 0 40");
            for (int x = -8; x <= 8; x += 4) server("fill " + x + " -60 8 " + x + " -57 8 oak_log");
            server("fill 8 -60 -4 11 -58 -1 stone");
            server("fill -12 -60 -6 -12 -58 4 iron_ore");
            server("fill 14 -60 2 14 -59 5 coal_ore");
            server("fill -4 -61 -6 -2 -61 -4 water");
            game.waitTicks(40);

            ask("wood");
            check("says there is no bot", said("There is no speedrunner"));
            server("tp @a 0.5 -60 -1.5 0 0");
            ask(null);
            server("tp @a[name=!Speedrunner] 0.5 -50 -8.5 0 45");
            game.waitTicks(60);

            chat.clear();
            game.runOnClient(mc -> mc.player.connection.sendCommand("speedrunner action"));
            game.waitTicks(5);
            game.takeScreenshot("actions");
            check("lists what it can and cannot do", said("can do:") && said("can't do reliably yet:") && said("iron_armor") && said("clutch") && said("dragon"));
            check("iron armor is under what it cannot do", chat.stream().anyMatch(line -> line.indexOf("x iron_armor") > line.indexOf("can't do reliably yet:")));
            check("dragon is under what it cannot do", chat.stream().anyMatch(line -> line.indexOf("x dragon") > line.indexOf("can't do reliably yet:") && line.indexOf("+ clutch") < line.indexOf("can't do reliably yet:")));
            List<String> names = world.getServer().computeOnServer(s -> {
                var dispatcher = s.getCommands().getDispatcher();
                return dispatcher.getCompletionSuggestions(dispatcher.parse("speedrunner action ", s.createCommandSourceStack())).join().getList()
                        .stream().map(Suggestion::getText).toList();
            });
            check("tab completes " + names, names.contains("clutch") && names.contains("iron_armor") && names.contains("dragon"));

            ask("nonsense");
            check("unknown action", said("no action called nonsense"));
            ask("stronghold");
            check("stronghold needs a world he knows", said("only find the stronghold in worlds he has practised") && !said("starts"));
            ask("dragon");
            check("the End needs cheats", said("Cheats need to be on") && bot(b -> b.level().dimension() == Level.OVERWORLD));
            ask("clutch");
            check("clutch needs a bucket", said("needs a water bucket"));
            ask("eat");
            check("eat needs food", said("has no food"));
            ask("fight");
            check("fight needs a monster", said("has not seen a monster"));

            finish("wood", 1500);
            check("has wood", has(s -> s.is(ItemTags.LOGS), 4));
            finish("stone", 2500);
            check("has stone", has(s -> s.is(Items.COBBLESTONE), 8));
            finish("craft", 2500);
            check("has a stone pickaxe", has(s -> s.is(Items.STONE_PICKAXE), 1));
            finish("iron", 2500);
            check("has raw iron", has(s -> s.is(Items.RAW_IRON), 3));
            finish("smelt", 4000);
            check("has iron", has(s -> s.is(Items.IRON_INGOT), 3));
            finish("water_bucket", 4000);
            check("has a water bucket", has(s -> s.is(Items.WATER_BUCKET), 1));
            server("give Speedrunner cobblestone 16"); // there is hardly any stone in a flat world
            finish("shield", 4000);
            check("has a shield", has(s -> s.is(Items.SHIELD), 1));

            server("tp Speedrunner 0.5 -60 0.5"); // or a tree may be in between
            game.waitTicks(5);
            server("execute at Speedrunner run summon cow ~4 ~ ~4");
            finish("hunt", 1500);
            check("has beef", has(s -> s.is(Items.BEEF), 1));
            world.getServer().runOnServer(s -> speedrunner(s).getFoodData().setFoodLevel(15));
            ask("eat");
            game.waitTicks(100);
            check("ate", bot(b -> b.getFoodData().getFoodLevel()) > 15);
            server("tp Speedrunner 0.5 -60 0.5"); // or a tree may be in between
            game.waitTicks(5);
            server("execute at Speedrunner run summon husk ~7 ~ ~ {Tags:[\"foe\"],PersistenceRequired:1b}");
            server("execute as Speedrunner at @s run tp @s ~ ~ ~ facing entity @e[tag=foe,limit=1]");
            game.waitTicks(15);
            finish("fight", 1500);
            check("killed the husk", world.getServer().computeOnServer(s -> {
                for (var e : s.overworld().getAllEntities()) if (e.entityTags().contains("foe") && e.isAlive()) return false;
                return true;
            }));
            finish("explore", 1500);

            server("give Speedrunner cobblestone 32");
            server("tp Speedrunner 0.5 -60 0.5");
            game.waitTicks(60);
            world.getServer().runOnServer(s -> speedrunner(s).setHealth(20));
            finish("clutch", 1200);
            check("clutched off its own pillar, unhurt", bot(b -> b.getHealth() == 20) && has(s -> s.is(Items.WATER_BUCKET), 1));

            finish("iron_armor", 16000);
            game.waitTicks(100);
            check("warns that armor is not reliable yet", said("can't do iron_armor reliably yet"));
            check("wears full iron armor", bot(b -> b.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET) && b.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE)
                    && b.getItemBySlot(EquipmentSlot.LEGS).is(Items.IRON_LEGGINGS) && b.getItemBySlot(EquipmentSlot.FEET).is(Items.IRON_BOOTS)));
            server("execute at Speedrunner run tp @a[name=!Speedrunner] ^ ^1 ^4 facing entity Speedrunner eyes");
            game.waitTicks(5);
            game.takeScreenshot("armor");
            ask("run");
            check("goes back to the run", said("goes on with his run"));
        }
        withCheats();
    }

    private void withCheats() {
        try (TestSingleplayerContext created = game.worldBuilder().adjustSettings(ui -> ui.setAllowCommands(true)).create()) {
            world = created;
            server("gamerule spawn_mobs false");
            server("tp @a 0.5 -60 0.5 0 0");
            game.waitTicks(40);
            ask(null);
            server("setblock 0 -55 2 stone"); // a roof
            game.waitTicks(60);
            ask("clutch");
            waitFor("clutch", 300);
            check("clutched from the sky, unhurt", bot(b -> b.getHealth() == 20));
            ask("dragon");
            game.waitTicks(100);
            check("goes to the End and says what he needs", said("fights the dragon, with 0 beds") && said("he has no chance")
                    && bot(b -> b.level().dimension() == Level.END && b.isAlive() && b.getY() > 40));
            ask(null);
            game.waitTicks(20);
            check("can be called back", bot(b -> b.level().dimension() == Level.OVERWORLD));

            // A cave with a pool of lava, somewhere new: he would remember the open air that used to be here.
            server("tp @a[name=!Speedrunner] 1030 -44 0"); // only the camera, he must not see it before it is built
            game.waitTicks(60);
            server("fill 1020 -60 -12 1050 -46 12 stone");
            server("fill 1028 -56 -4 1038 -52 4 air");
            server("fill 1033 -57 -2 1036 -57 2 lava");
            for (String item : new String[] {"water_bucket", "bucket", "flint_and_steel", "iron_pickaxe", "cobblestone 32"}) server("give Speedrunner " + item);
            server("tp Speedrunner 1030.5 -56 0.5");
            game.waitTicks(20);
            ask("nether_portal");
            waitFor("nether_portal", 6000);
            check("cast a portal and went through", bot(b -> b.level().dimension() == Level.NETHER));
        }
    }

    /** Null just calls the bot. */
    private void ask(String action) {
        chat.clear();
        game.runOnClient(mc -> mc.player.connection.sendCommand(action == null ? "speedrunner" : "speedrunner action " + action));
        game.waitTicks(5);
    }

    private void finish(String action, int most) {
        ask(action);
        waitFor(action, most);
    }

    private void waitFor(String action, int most) {
        int ticks = 0;
        while (!said("finished " + action)) {
            if (ticks % 200 == 10) System.out.println("[diary] at " + bot(b -> b.position() + " health " + b.getHealth()) + where());
            if (said("could not do") || said("died during") || said("gave up") || ++ticks > most) {
                game.takeScreenshot("failed-" + action);
                throw new AssertionError(action + " failed after " + ticks + " ticks: " + chat + " at " + bot(b -> b.position() + " " + b.getInventory().getNonEquipmentItems()
                        .stream().filter(s -> !s.isEmpty()).toList()));
            }
            game.waitTicks(1);
        }
        System.out.println("[speedrunner-test] ok: finished " + action + " in " + ticks / 20 + " seconds");
    }

    private String where() {
        return world.getServer().computeOnServer(s -> {
            StringBuilder text = new StringBuilder();
            for (var e : s.overworld().getAllEntities()) {
                if (e instanceof net.minecraft.world.entity.LivingEntity && !(e instanceof net.minecraft.world.entity.player.Player)) {
                    text.append(", ").append(e.getName().getString()).append(" at ").append(e.position()).append(speedrunner(s).memory().remembersCreature(e.getUUID()) ? " known" : " unknown");
                }
            }
            return text.toString();
        });
    }

    private boolean said(String text) {
        return chat.stream().anyMatch(line -> line.contains(text));
    }

    private boolean has(Predicate<ItemStack> what, int count) {
        return bot(b -> {
            int found = 0;
            for (int i = 0; i < b.getInventory().getContainerSize(); i++) if (what.test(b.getInventory().getItem(i))) found += b.getInventory().getItem(i).getCount();
            return found >= count;
        });
    }

    private void server(String command) {
        world.getServer().runCommand(command);
    }

    private static BotPlayer speedrunner(net.minecraft.server.MinecraftServer server) {
        return (BotPlayer) server.getPlayerList().getPlayers().stream().filter(BotPlayer.class::isInstance).findFirst().orElseThrow();
    }

    private <T> T bot(Function<BotPlayer, T> question) {
        return world.getServer().computeOnServer(s -> question.apply(speedrunner(s)));
    }

    private void check(String what, boolean ok) {
        if (!ok) throw new AssertionError(what + " (failed), chat: " + chat);
        System.out.println("[speedrunner-test] ok: " + what);
    }
}
