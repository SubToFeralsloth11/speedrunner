package dev.speedrunner.test;

import dev.speedrunner.BotPlayer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/** Lets the bot explore real terrain, and compares how it moves with the player's recordings. */
public class ExploreTest implements FabricClientGameTest {
    private static final String[] SEEDS = {"9035655260363054542", "7932120940599288414"};
    private static final int TICKS = 1800;

    private record Sample(Vec3 pos, float yaw, float pitch, float health, boolean sprint, boolean jump, boolean ground, double keys) {}

    @Override
    public void runTest(ClientGameTestContext game) {
        for (String seed : SEEDS) {
            try (TestSingleplayerContext world = game.worldBuilder().setUseConsistentSettings(false)
                    .adjustSettings(ui -> ui.setSeed(seed)).create()) {
                world.getServer().runCommand("gamerule spawn_mobs false");
                world.getServer().runCommand("gamemode spectator @a");
                game.waitTicks(60);
                float idle = world.getServer().computeOnServer(s -> s.getAverageTickTimeNanos() / 1e6f);
                world.getServer().runCommand("execute as @a at @s run speedrunner");
                List<Sample> samples = new ArrayList<>();
                for (int tick = 0; tick < TICKS; tick++) {
                    game.waitTicks(1);
                    Sample sample = world.getServer().computeOnServer(s -> {
                        for (ServerPlayer p : s.getPlayerList().getPlayers()) {
                            if (p instanceof BotPlayer) return new Sample(p.position(), p.getYRot(), p.getXRot(), p.getHealth(),
                                    p.isSprinting(), p.isJumping(), p.onGround(), Math.hypot(p.xxa, p.zza));
                        }
                        return null;
                    });
                    if (sample == null) throw new AssertionError("the bot died after " + tick + " ticks at " + samples.getLast());
                    samples.add(sample);
                    if (tick % 100 == 0) {
                        System.out.println("[explore] " + tick + " " + sample);
                        world.getServer().runCommand("execute at Speedrunner run tp @a[name=!Speedrunner] ^ ^2 ^-4 ~ 15");
                    }
                    if (tick == 303 || tick == 1203) game.takeScreenshot("explore");
                }
                float busy = world.getServer().computeOnServer(s -> s.getAverageTickTimeNanos() / 1e6f);
                report(seed, samples, idle, busy);
                world.getServer().runCommand("execute as @a[name=!Speedrunner] run speedrunner memory");
                game.waitTicks(5);
                game.takeScreenshot("explore-memory");
            }
        }
    }

    private static void report(String seed, List<Sample> samples, float idle, float busy) {
        double walked = 0, turned = 0;
        int moving = 0, sprinting = 0, jumping = 0, still = 0, longest = 0, standing = 0;
        float lost = 0;
        List<Float> pitches = new ArrayList<>();
        List<Double> turns = new ArrayList<>();
        for (int i = 1; i < samples.size(); i++) {
            Sample a = samples.get(i - 1), b = samples.get(i);
            double step = b.pos.subtract(a.pos).horizontalDistance();
            walked += step;
            lost += Math.max(0, a.health - b.health);
            standing = step < 0.02 ? standing + 1 : 0;
            longest = Math.max(longest, standing);
            if (b.keys == 0) continue;
            moving++;
            if (b.sprint) sprinting++;
            if (b.jump) jumping++;
            pitches.add(b.pitch);
            double turn = Math.abs(Mth.wrapDegrees(b.yaw - a.yaw));
            turns.add(turn);
            if (turn < 0.05) still++;
        }
        pitches.sort(null);
        turns.sort(null);
        System.out.printf("[speedrunner-test] seed %s: walked %.0f blocks, ended %.0f away, %.2f blocks/s, moving %d%%, longest stop %d ticks, health lost %.1f%n",
                seed, walked, samples.getLast().pos.distanceTo(samples.getFirst().pos), walked / samples.size() * 20, 100 * moving / samples.size(), longest, lost);
        System.out.printf("[speedrunner-test] sprint %d%% jump %d%% pitch %.0f/%.0f/%.0f turn p50 %.1f p75 %.1f p90 %.1f still %d%%, tick %.1f -> %.1f ms%n",
                100 * sprinting / moving, 100 * jumping / moving, pitches.get(moving / 10), pitches.get(moving / 2), pitches.get(moving * 9 / 10),
                turns.get(moving / 2), turns.get(moving * 3 / 4), turns.get(moving * 9 / 10), 100 * still / moving, idle, busy);
        if (walked < 150) throw new AssertionError("hardly moved: " + walked);
    }
}
