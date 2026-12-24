package dev.speedrunner.test;

import dev.speedrunner.BotPlayer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.UUID;
import java.util.function.Function;

/** Eyes, memory and an obstacle course, in a flat world. */
public class SensesTest implements FabricClientGameTest {
    private ClientGameTestContext game;
    private TestSingleplayerContext world;

    @Override
    public void runTest(ClientGameTestContext context) {
        game = context;
        try (TestSingleplayerContext created = context.worldBuilder().create()) {
            world = created;
            command("gamerule spawn_mobs false");
            command("gamemode creative @a");
            command("tp @a 200.5 -50 195.5 0 40");
            game.waitTicks(40);
            eyesAndMemory();
            course();
        }
    }

    private void eyesAndMemory() {
        BlockPos open = new BlockPos(200, -59, 206), boxed = new BlockPos(206, -59, 200), buried = new BlockPos(202, -62, 200);
        BlockPos glazed = new BlockPos(194, -59, 200);
        command("fill 190 -61 190 210 -56 210 stone outline"); // a closed room, so it stays here
        command("fill 191 -56 191 209 -56 209 glass");
        set(open, "gold_ore");
        command("fill 205 -60 199 207 -58 201 stone");
        set(boxed, "diamond_ore");
        set(buried, "iron_ore");
        command("fill 193 -60 199 195 -58 201 glass");
        set(glazed, "emerald_ore");
        command("summon pig 203 -60 206 {NoAI:1b,Tags:[\"p\"]}");
        UUID pig = world.getServer().computeOnServer(s -> {
            for (Entity e : s.overworld().getAllEntities()) if (e.entityTags().contains("p")) return e.getUUID();
            throw new AssertionError("no pig");
        });
        command("execute as @a run speedrunner");
        command("gamemode adventure Speedrunner"); // or he digs himself out, and might open the box
        place("200.5 -60 200.5");
        game.waitTicks(60);
        game.takeScreenshot("room");
        check("sees ore in the open", knows(open, Blocks.GOLD_ORE));
        check("sees ore behind glass", knows(glazed, Blocks.EMERALD_ORE));
        check("sees the pig", bot(b -> b.memory().remembersCreature(pig)));
        game.waitTicks(200);
        check("the box is still closed", world.getServer().computeOnServer(s -> {
            for (BlockPos pos : BlockPos.betweenClosed(205, -60, 199, 207, -58, 201)) if (s.overworld().getBlockState(pos).isAir()) return false;
            return true;
        }));
        check("does not see ore inside a stone box", !knows(boxed, Blocks.DIAMOND_ORE));
        check("does not see ore under the floor", !knows(buried, Blocks.IRON_ORE));

        command("fill 199 -60 205 201 -58 207 stone");
        command("fill 200 -59 206 200 -59 206 air"); // the ore is taken out of sight
        game.waitTicks(100);
        check("still remembers the ore that was walled in", knows(open, Blocks.GOLD_ORE));
        command("tp @e[tag=p] 200 -60 150");
        command("fill 205 -59 200 205 -59 200 air");
        for (int i = 0; i < 8; i++) { // he has plans of his own, so he is turned towards the hole
            command("tp Speedrunner 202.5 -60 200.5 -90 0");
            game.waitTicks(5);
        }
        for (int i = 0; i < 8; i++) {
            command("tp Speedrunner 201.5 -60 201.5 0 0");
            game.waitTicks(5);
        }
        check("sees the boxed ore once there is a hole", knows(boxed, Blocks.DIAMOND_ORE));
        check("forgets the pig after seeing that it is gone", !bot(b -> b.memory().remembersCreature(pig)));
        command("execute as @a run speedrunner memory");
        game.waitTicks(5);
        game.takeScreenshot("memory");
    }

    /** Steps, a leap over lava, a drop, walls with a dead end, and a pool. */
    private void course() {
        command("gamemode survival Speedrunner");
        command("tp @a[name=!Speedrunner] 322 -45 290 0 60");
        game.waitTicks(20);
        command("fill 298 -61 298 352 -53 306 stone hollow");
        command("fill 299 -53 299 351 -53 305 air");
        command("fill 309 -60 299 326 -60 305 stone");
        command("fill 312 -59 299 326 -59 305 stone");
        command("fill 319 -59 299 320 -59 305 air");
        command("fill 319 -60 299 320 -60 305 lava");
        command("fill 331 -60 299 331 -57 304 stone");
        command("fill 335 -60 300 335 -57 305 stone");
        command("fill 332 -60 301 334 -57 301 stone"); // a pocket that leads nowhere
        command("fill 334 -60 301 334 -57 301 air");
        command("fill 339 -62 299 343 -61 305 water");
        place("301.5 -60 302.5");
        command("execute as @a run speedrunner goto 349 -60 302");
        float lowest = 20;
        int ticks = 0;
        for (; ticks < 1200 && bot(b -> b.goal() != null); ticks++) {
            game.waitTicks(1);
            float health = bot(BotPlayer::getHealth);
            if (health < lowest) System.out.println("[course] hurt to " + health + " at " + bot(b -> b.position() + " by " + b.getLastDamageSource()));
            lowest = Math.min(lowest, health);
            if (ticks % 40 == 0) System.out.println("[course] " + ticks + " " + bot(BotPlayer::position));
            if (ticks == 90) game.takeScreenshot("course");
        }
        System.out.println("[speedrunner-test] course took " + ticks + " ticks, lowest health " + lowest);
        check("finishes the obstacle course", bot(b -> b.goal() == null && b.getX() > 347));
        check("without being hurt", lowest == 20);
    }

    private void place(String where) {
        command("tp Speedrunner " + where + " 0 0");
    }

    private void set(BlockPos pos, String block) {
        command("setblock " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + block);
    }

    private boolean knows(BlockPos pos, Block block) {
        return bot(b -> b.memory().remembers(pos, block));
    }

    private void command(String command) {
        world.getServer().runCommand(command);
    }

    private <T> T bot(Function<BotPlayer, T> question) {
        return world.getServer().computeOnServer(s -> question.apply((BotPlayer)
                s.getPlayerList().getPlayers().stream().filter(BotPlayer.class::isInstance).findFirst().orElseThrow()));
    }

    private void check(String what, boolean ok) {
        if (!ok) throw new AssertionError(what + " (failed)");
        System.out.println("[speedrunner-test] ok: " + what);
    }
}
