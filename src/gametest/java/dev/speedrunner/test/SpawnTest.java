package dev.speedrunner.test;

import dev.speedrunner.BotPlayer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;
import org.lwjgl.glfw.GLFW;

import java.util.function.Function;

public class SpawnTest implements FabricClientGameTest {
    private ClientGameTestContext game;
    private TestSingleplayerContext world;

    @Override
    public void runTest(ClientGameTestContext context) {
        game = context;
        try (TestSingleplayerContext created = context.worldBuilder().create()) {
            world = created;
            command("gamemode survival @a");
            command("difficulty easy");
            command("gamerule spawn_mobs false");
            command("time set noon");
            command("gamerule advance_time true"); // off in test worlds, and sleeping only skips the night when it is on
            command("tp @a[name=!Speedrunner] 0.5 -60 0.5 0 0");
            game.waitTicks(40);

            type("speedrunner");
            game.waitTicks(20);
            check("bot spawned", bots() == 1);
            check("bot stands in front of the player", bot(b -> b.position().distanceTo(new Vec3(0.5, -60, 2.5)) < 0.1 && b.onGround()));
            check("client sees the bot", onClient(false, p -> true));
            check("same skin as the player", game.computeOnClient(mc -> clientBot(mc).getSkin().equals(mc.player.getSkin())));
            System.out.println("[speedrunner-test] skin: " + game.computeOnClient(mc -> clientBot(mc).getSkin().toString()));
            check("name tag hidden", onClient(false, p -> p.getTeam() != null && p.getTeam().getNameTagVisibility() == Team.Visibility.NEVER));
            game.takeScreenshot("bot");
            game.runOnClient(mc -> mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
            game.waitTicks(3);
            game.takeScreenshot("player");
            game.runOnClient(mc -> mc.options.setCameraType(CameraType.FIRST_PERSON));

            type("speedrunner"); // back in front, and it stands still while it looks around
            Vec3 before = bot(ServerPlayer::position);
            game.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
            game.waitTicks(4); // it heals quickly on a full stomach
            check("a punch hurts it", bot(b -> b.getHealth() < 20));
            game.waitTicks(16);
            check("a punch knocks it back", bot(b -> b.getZ()) > before.z + 0.2);

            command("tp @a[name=!Speedrunner] 20.5 -60 0.5 90 0");
            game.waitTicks(10);
            type("speedrunner");
            game.waitTicks(10);
            check("second /speedrunner moves the same bot", bots() == 1 && bot(b -> b.position().distanceTo(new Vec3(18.5, -60, 0.5)) < 0.1));

            command("fill 18 -61 0 18 -63 0 air");
            game.waitTicks(20);
            check("bot falls when the ground is gone", bot(b -> b.getY() < -61));

            command("tp @a[name=!Speedrunner] 40.5 -60 0.5 0 0");
            game.waitTicks(10);
            type("speedrunner");
            command("time set midnight");
            command("setblock 41 -60 0 red_bed[part=foot,facing=south]");
            command("setblock 41 -60 1 red_bed[part=head,facing=south]");
            command("tp @a[name=!Speedrunner] 40.5 -60 0.5 -45 60");
            game.waitTicks(10);
            game.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
            game.waitTicks(20);
            check("player is asleep", game.computeOnClient(mc -> mc.player.isSleeping()));
            game.waitTicks(130);
            check("player wakes up with the bot awake", !game.computeOnClient(mc -> mc.player.isSleeping()));
            long time = world.getServer().computeOnServer(s -> s.overworld().getOverworldClockTime() % 24000);
            check("night was skipped, time is now " + time, time < 12000);

            command("execute in the_nether run tp Speedrunner 0.5 200 0.5");
            game.waitTicks(20);
            check("bot can change dimension", bot(b -> b.level().dimension() == Level.NETHER && !b.isChangingDimension()));
            type("speedrunner");
            game.waitTicks(10);
            check("bot comes back to the player", bot(b -> b.level().dimension() == Level.OVERWORLD));

            command("damage Speedrunner 100");
            game.waitTicks(40);
            check("bot comes back after dying", bots() == 1 && bot(b -> b.isAlive() && b.getHealth() == 20));
            command("damage Speedrunner 5");
            game.waitTicks(5);
            check("it can be hurt again after coming back", bot(b -> b.getHealth() < 20));
            command("damage Speedrunner 100");
            game.waitTicks(40);
            check("it can die again, and come back again", bots() == 1 && bot(b -> b.isAlive() && b.getHealth() == 20));
            type("speedrunner");
            game.waitTicks(20);
            check("the player sees it alive", onClientExists() && game.computeOnClient(mc -> mc.level.players().stream().filter(p -> p != mc.player).allMatch(p -> p.deathTime == 0)));
            type("speedrunner remove");
            game.waitTicks(20);
            check("/speedrunner remove", bots() == 0 && !onClientExists());
            type("speedrunner");
            game.waitTicks(20);
        }
        System.out.println("[speedrunner-test] ok: world closes with the bot in it");
    }

    private void command(String command) {
        world.getServer().runCommand(command);
    }

    /** Runs a command as the player, who has no cheats of their own in survival. */
    private void type(String command) {
        game.runOnClient(mc -> mc.player.connection.sendCommand(command));
        game.waitTicks(5);
    }

    private long bots() {
        return world.getServer().computeOnServer(s -> s.getPlayerList().getPlayers().stream().filter(BotPlayer.class::isInstance).count());
    }

    private <T> T bot(Function<ServerPlayer, T> question) {
        return world.getServer().computeOnServer(s -> question.apply(
                s.getPlayerList().getPlayers().stream().filter(BotPlayer.class::isInstance).findFirst().orElseThrow()));
    }

    private static AbstractClientPlayer clientBot(net.minecraft.client.Minecraft mc) {
        return mc.level.players().stream().filter(p -> p != mc.player).findFirst().orElse(null);
    }

    private boolean onClientExists() {
        return onClient(false, p -> true);
    }

    private boolean onClient(boolean ifMissing, Function<AbstractClientPlayer, Boolean> question) {
        return game.computeOnClient(mc -> {
            AbstractClientPlayer bot = clientBot(mc);
            return bot == null ? ifMissing : question.apply(bot);
        });
    }

    private void check(String what, boolean ok) {
        if (!ok) throw new AssertionError(what + " (failed)");
        System.out.println("[speedrunner-test] ok: " + what);
    }
}
