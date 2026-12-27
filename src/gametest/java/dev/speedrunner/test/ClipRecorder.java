package dev.speedrunner.test;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import org.lwjgl.glfw.GLFW;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Films the bot for the website. Only runs with -Pclips=[folder], and needs ffmpeg. */
public class ClipRecorder implements FabricClientGameTest {
    private static final int WIDTH = 1280, HEIGHT = 720, FRAMES_PER_TICK = 3;
    private static final int GUI_SCALE = 3, OUTSIDE_AGAIN = 40;
    private static final double GENTLE = 0.45;
    /** For whole runs: pictures per tick, seconds in each part of the film, and ticks after which he is really gone. */
    private static final int RUN_FRAMES = 2, PART = 240, GONE = 120;
    private static final String SEED = "9035655260363054542";

    private interface Camera {
        void aim(Minecraft mc, AbstractClientPlayer bot);
    }

    private final List<String> chat = new CopyOnWriteArrayList<>();
    private ClientGameTestContext game;
    private TestSingleplayerContext world;
    private Path out;
    /** For staged scenes: what happens this many ticks into the film. */
    private final Map<Integer, String> later = new HashMap<>();
    private boolean staged;
    private double cameraYaw, cameraDistance;
    /** Where he looks, smoothed once and twice. */
    private double[] yaw, pitch;
    private int sinceSwitch;
    private Vec3 cameraSpot;
    private boolean cheats = true;
    private int frame;
    private final AtomicInteger saved = new AtomicInteger();

    @Override
    public void runTest(ClientGameTestContext context) {
        String folder = System.getProperty("speedrunner.clips");
        if (folder == null) return;
        out = Path.of(folder);
        Overlay.register();
        game = context;
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> chat.add(message.getString()));
        String only = System.getProperty("speedrunner.clip", "");
        if (only.isEmpty() || only.contains("trees")) trees();
        if (only.isEmpty() || only.contains("coast")) coast();
        if (only.isEmpty() || only.contains("clutches")) clutches();
        if (only.isEmpty() || only.contains("flat")) flat();
        if (only.isEmpty() || only.contains("portal")) portal();
        if (only.contains("run")) for (int attempt = 1; attempt <= Integer.getInteger("speedrunner.attempts", 1); attempt++) if (run(attempt)) break;
    }

    private void trees() {
        try (TestSingleplayerContext created = natural()) {
            world = created;
            begin(498, -528);
            film("wood", "wood", 1, 700, follow(6, 2.2));
            begin(470, -600);
            server("give Speedrunner oak_log 4");
            server("give Speedrunner cobblestone 6");
            film("tools", "craft", 1, 500, follow(4, 1.6));
            begin(432, -640);
            server("execute as @a[name=!Speedrunner] positioned 520 0 -540 positioned over motion_blocking_no_leaves run speedrunner goto ~ ~ ~");
            film("explore", null, 1, 340, (mc, bot) -> {
                mc.setCameraEntity(bot);
                put(mc, bot.getEyePosition(), bot.getEyePosition().add(bot.getViewVector(1))); // the game only shows him to someone close by
            });
        }
    }

    private void coast() {
        try (TestSingleplayerContext created = natural()) {
            world = created;
            begin(470, -600);
            summon("cow", 6, 5);
            film("hunt", "hunt", 1, 500, follow(5, 1.8));
            begin(500, -560);
            server("item replace entity Speedrunner hotbar.0 with stone_axe");
            summon("husk", 7, 2);
            summon("husk", 8, -2);
            server("execute as Speedrunner at @s run tp @s ~ ~ ~ facing entity @e[tag=foe,type=husk,limit=1,sort=nearest]");
            game.waitTicks(12);
            film("fight", "fight", 1, 500, follow(6, 2.6));
        }
    }

    private void clutches() {
        try (TestSingleplayerContext created = natural()) {
            world = created;
            begin(432, -640);
            server("item replace entity Speedrunner hotbar.0 with water_bucket");
            server("give Speedrunner cobblestone 24");
            cheats = false;
            film("clutch", "clutch", 1, 500, watch(8));
            cheats = true;
            begin(450, -625);
            film("sky-clutch", "clutch", 1, 300, watch(7));
        }
    }

    private void portal() {
        try (TestSingleplayerContext created = natural()) {
            world = created;
            server("gamemode spectator @a");
            server("tp @a 438 -36 -640");
            game.waitTicks(60);
            server("fill 428 -48 -656 456 -32 -624 deepslate");
            server("fill 434 -40 -645 447 -35 -634 air");
            server("fill 442 -41 -643 446 -41 -638 lava");
            begin(new Vec3(437.5, -40, -639.5));
            for (String item : new String[] {"water_bucket", "bucket", "flint_and_steel", "iron_pickaxe", "cobblestone 32"}) server("give Speedrunner " + item);
            film("portal", "nether_portal", 2, 5000, follow(4.5, 1.9));
        }
    }

    private void flat() {
        try (TestSingleplayerContext created = game.worldBuilder().create()) {
            world = created;
            server("gamemode spectator @a");
            server("tp @a 325 -50 302");
            game.waitTicks(40);
            server("fill 298 -61 298 352 -53 306 stone_bricks hollow");
            server("fill 299 -53 299 351 -53 305 air");
            server("fill 298 -60 298 352 -53 298 barrier"); // the side that is filmed from
            server("fill 309 -60 299 326 -60 305 stone");
            server("fill 312 -59 299 326 -59 305 stone");
            server("fill 319 -59 299 320 -59 305 air");
            server("fill 319 -60 299 320 -60 305 lava");
            server("fill 331 -60 299 331 -57 304 stone");
            server("fill 335 -60 300 335 -57 305 stone");
            server("fill 339 -62 299 343 -61 305 water");
            begin(new Vec3(301.5, -60, 300.5));
            server("tp Speedrunner 301.5 -60 302.5 -90 0");
            server("execute as @a[name=!Speedrunner] run speedrunner goto 349 -60 302");
            film("course", null, 1, 420, beside(new Vec3(0, 5, -8)));

            server("tp @a 0 -50 0");
            game.waitTicks(40);
            server("fill -4 -60 7 5 -58 7 iron_ore");
            begin(new Vec3(0.5, -60, 0.5));
            server("give Speedrunner oak_log 16");
            server("give Speedrunner stone_pickaxe 3");
            server("give Speedrunner cobblestone 40");
            server("give Speedrunner coal 6");
            film("armor", "iron_armor", 5, 9000, orbit(6, 3.2));
        }
    }

    /** A whole run from the start, at normal speed and without help. Says whether he got to the Nether. */
    private boolean run(int attempt) {
        String seed = System.getProperty("speedrunner.seed");
        try (TestSingleplayerContext created = natural(seed)) {
            world = created;
            server("difficulty normal");
            server("gamemode spectator @a");
            server("gamerule locator_bar false");
            server("effect give @a night_vision infinite 0 true"); // only for the camera, he is not there yet
            game.waitTicks(100);
            server("execute as @a[name=!Speedrunner] at @s positioned over motion_blocking_no_leaves run tp @s ~ ~ ~");
            game.runOnClient(mc -> {
                mc.setCameraEntity(mc.player);
                mc.options.renderDistance().set(10);
                mc.options.fov().set(70);
                mc.options.chatVisibility().set(ChatVisiblity.HIDDEN);
            });
            if (game.computeOnClient(mc -> mc.gui.hud.isHidden())) game.getInput().pressKey(GLFW.GLFW_KEY_F1);
            server("time set 0");
            server("execute as @a[name=!Speedrunner] at @s run speedrunner");
            game.waitFor(mc -> bot(mc) != null, 1200);
            String setup = System.getProperty("speedrunner.practice", "");
            if (!setup.isEmpty()) { // a part of the run by itself, starting with what he would have by then
                List<String> lines = Files.readAllLines(Path.of(setup)).stream().filter(line -> !line.isBlank()).toList();
                for (String line : lines) if (!line.startsWith("#") && !line.startsWith("after ")) server(line);
                staged = lines.contains("# staged");
                for (String line : lines) if (line.startsWith("after ")) later.put(Integer.parseInt(line.split(" ")[1]), line.split(" ", 3)[2]);
                String asked = System.getProperty("speedrunner.practiceAction"), action = "execute as @a[name=!Speedrunner] run speedrunner " + (asked.contains(" ") ? asked : "action " + asked);
                if (!staged) server(action);
                server("execute at Speedrunner run tp @a[name=!Speedrunner] ~ ~1 ~");
                game.waitTicks(40);
                game.waitFor(mc -> bot(mc) != null, 1200);
                if (staged) { // he only starts once the camera is rolling, from where he was put
                    server(lines.stream().filter(line -> line.contains("tp Speedrunner")).reduce((a, b) -> b).orElseThrow());
                    later.put(8, action);
                }
            }
            return filmRun("run" + attempt, Integer.getInteger("speedrunner.most", 30000), System.getProperty("speedrunner.practiceAction", "").startsWith("maze") ? overMaze() : follow(4.5, 1.9));
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** The frames go straight to ffmpeg, because there are too many of them to keep, and it cuts the film in parts of four minutes. */
    private boolean filmRun(String name, int most, Camera camera) throws IOException, InterruptedException {
        Files.createDirectories(out);
        Process ffmpeg = new ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgba", "-s", WIDTH + "x" + HEIGHT, "-framerate", String.valueOf(20 * RUN_FRAMES), "-i", "-",
                "-c:v", "libx264", "-preset", "veryfast", "-crf", "27", "-maxrate", "2200k", "-bufsize", "4400k", "-pix_fmt", "yuv420p", "-force_key_frames", "expr:gte(t,n_forced*" + PART + ")",
                "-f", "segment", "-segment_time", String.valueOf(PART), "-reset_timestamps", "1", "-segment_format_options", "movflags=+faststart", out.resolve(name + "-%d.mp4").toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        boolean nether = false;
        int gone = 0;
        frame = 0;
        saved.set(0);
        cameraDistance = 0;
        cameraSpot = null;
        game.runOnClient(mc -> cameraYaw = bot(mc).getYRot());
        try (OutputStream pipe = ffmpeg.getOutputStream()) {
            byte[] bytes = new byte[WIDTH * HEIGHT * 4];
            Consumer<NativeImage> sink = image -> {
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().put(image.getPixelsABGR());
                try {
                    pipe.write(bytes);
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            };
            for (int tick = 0; tick < most && gone < GONE; tick++) {
                if (later.containsKey(tick)) server(later.get(tick));
                game.waitTick();
                look();
                boolean there = game.computeOnClient(mc -> {
                    AbstractClientPlayer bot = mc.level == null || mc.player == null ? null : bot(mc);
                    if (bot != null && bot.isAlive()) camera.aim(mc, bot);
                    else if (mc.player != null) mc.setCameraEntity(mc.player);
                    // Through a portal there is a loading screen for a moment, which is no use to watch.
                    if (mc.level != null && mc.player != null && (bot != null || gone(mc))) for (int part = 1; part <= RUN_FRAMES; part++) shoot(mc, (float) part / RUN_FRAMES, sink);
                    return bot != null && bot.isAlive();
                });
                gone = there ? 0 : gone + 1;
                // He may have gone through a portal.
                if (gone > 0 && gone % 10 == 0) server("execute at Speedrunner run tp @a[name=!Speedrunner] ~ ~1 ~");
                if (there && !nether && game.computeOnClient(mc -> mc.level.dimension() == Level.NETHER)) nether = true;
                if (tick % 200 == 0) System.out.println("[film] " + name + " tick " + tick + " at " + frame / 20 / RUN_FRAMES + " seconds" + (nether ? " nether" : ""));
            }
            for (int wait = 0; saved.get() < frame && wait < 200; wait++) game.waitTick();
        }
        if (ffmpeg.waitFor() != 0) throw new AssertionError("ffmpeg failed for " + name);
        System.out.println("[speedrunner-test] ok: filmed " + name + ", " + frame / 20 / RUN_FRAMES + " seconds, " + (nether ? "got to the Nether" : "did not get to the Nether"));
        return nether;
    }

    private static boolean gone(Minecraft mc) {
        return mc.gui.screen() == null;
    }

    /** On the ground this far from the bot. */
    private void summon(String creature, int x, int z) {
        server("execute at Speedrunner positioned ~" + x + " ~ ~" + z + " positioned over motion_blocking_no_leaves run summon " + creature
                + " ~ ~ ~ {Tags:[\"foe\"],PersistenceRequired:1b}");
    }

    private TestSingleplayerContext natural() {
        return natural(SEED);
    }

    private TestSingleplayerContext natural(String seed) {
        return game.worldBuilder().setUseConsistentSettings(false).adjustSettings(ui -> {
            ui.setSeed(seed);
            ui.setAllowCommands(false); // the console still can
        }).create();
    }

    private void begin(int x, int z) {
        server("gamemode spectator @a");
        server("tp @a " + x + " 120 " + z);
        game.waitTicks(60);
        server("execute positioned " + x + " 0 " + z + " positioned over motion_blocking_no_leaves run tp @a ~ ~ ~ 0 0");
        game.waitTicks(10);
        begin(game.computeOnClient(mc -> mc.player.position()));
    }

    /** A fresh bot at this place, in daylight. */
    private void begin(Vec3 place) {
        server("gamerule spawn_mobs false");
        server("gamerule advance_time false");
        server("gamerule advance_weather false");
        server("weather clear");
        server("time set 3000");
        server("execute as @a[name=!Speedrunner] run speedrunner remove");
        server("gamemode spectator @a");
        server("gamerule locator_bar false");
        server("effect give @a night_vision infinite 0 true");
        server("tp @a " + place.x + " " + place.y + " " + place.z + " 0 0");
        game.waitTicks(100);
        server("execute as @a[name=!Speedrunner] at @s run speedrunner");
        game.runOnClient(mc -> {
            mc.setCameraEntity(mc.player);
            mc.options.renderDistance().set(12);
            mc.options.fov().set(70);
            mc.options.chatVisibility().set(ChatVisiblity.HIDDEN);
        });
        if (game.computeOnClient(mc -> mc.gui.hud.isHidden())) game.getInput().pressKey(GLFW.GLFW_KEY_F1);
        game.waitFor(mc -> bot(mc) != null, 1200);
        game.waitTicks(20);
        // He may have walked off by now.
        server("tp Speedrunner " + place.x + " " + place.y + " " + place.z + " 0 0");
        game.waitTicks(50);
    }

    /** Films until the action is over. With a speed, only every so many ticks. */
    private void film(String name, String action, int speed, int most, Camera camera) {
        try {
            Path frames = Files.createTempDirectory("clip-" + name);
            chat.clear();
            cameraDistance = 0;
            game.runOnClient(mc -> cameraYaw = bot(mc) == null ? 0 : bot(mc).getYRot());
            cameraSpot = null;
            if (action != null && !cheats) {
                game.runOnClient(mc -> mc.player.connection.sendCommand("speedrunner action " + action));
            } else if (action != null) {
                server("execute as @a[name=!Speedrunner] run speedrunner action " + action);
            }
            int left = -1;
            frame = 0;
            saved.set(0);
            for (int tick = 0; tick < most && left != 0; tick++) {
                game.waitTick();
                look();
                int number = tick;
                boolean there = game.computeOnClient(mc -> {
                    if (bot(mc) == null) return false;
                    camera.aim(mc, bot(mc));
                    if (speed == 1) for (int part = 1; part <= FRAMES_PER_TICK; part++) shoot(mc, (float) part / FRAMES_PER_TICK, frames);
                    else if (number % speed == 0) shoot(mc, 1, frames);
                    return true;
                });
                if (!there) break;
                if (left > 0) left--;
                else if (action != null && chat.stream().anyMatch(line -> line.contains("finished " + action) || line.contains("could not do") || line.contains("died during"))) left = speed == 1 ? 35 : 1;
            }
            Camera[] result = {null};
            for (int tick = 0; speed > 1 && tick < 80; tick++) { // the result, at normal speed and from the front
                game.waitTick();
                look();
                game.runOnClient(mc -> {
                    if (bot(mc) == null) return;
                    if (result[0] == null) {
                        cameraSpot = null;
                        cameraYaw = bot(mc).yBodyRot - 160; // from the front
                        result[0] = orbit(3, 1.6);
                    }
                    result[0].aim(mc, bot(mc));
                    for (int part = 1; part <= FRAMES_PER_TICK; part++) shoot(mc, (float) part / FRAMES_PER_TICK, frames);
                });
            }
            for (int wait = 0; saved.get() < frame; wait++) {
                if (wait > 200) throw new AssertionError("only " + saved + " of " + frame + " frames were saved");
                game.waitTick();
            }
            encode(name, frames);
            System.out.println("[speedrunner-test] ok: filmed " + name + ", " + frame + " frames, " + chat);
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** Takes over what he has for the overlay, and turns his head smoothly to where he really looks, which other players only see in steps. */
    private void look() {
        Overlay.State state = world.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().stream().filter(p -> p.getScoreboardName().equals("Speedrunner")).findFirst().map(Overlay.State::of).orElse(null));
        Overlay.show(state);
        game.runOnClient(mc -> {
            AbstractClientPlayer bot = mc.level == null || mc.player == null ? null : bot(mc);
            if (state == null || bot == null) {
                yaw = null;
                return;
            }
            if (yaw == null) {
                yaw = new double[] {state.yaw(), state.yaw()};
                pitch = new double[] {state.pitch(), state.pitch()};
            }
            float yawBefore = (float) yaw[1], pitchBefore = (float) pitch[1];
            // Twice, so that it also starts and stops turning gently.
            yaw[0] += Mth.wrapDegrees(state.yaw() - yaw[0]) * GENTLE;
            yaw[1] += (yaw[0] - yaw[1]) * GENTLE;
            pitch[0] += (state.pitch() - pitch[0]) * GENTLE;
            pitch[1] += (pitch[0] - pitch[1]) * GENTLE;
            bot.yHeadRotO = bot.yRotO = yawBefore;
            bot.yHeadRot = (float) yaw[1];
            bot.setYRot((float) yaw[1]);
            bot.xRotO = pitchBefore;
            bot.setXRot((float) pitch[1]);
        });
    }

    /** Renders one frame between two ticks. The game itself does not go on meanwhile, so the clip has the real speed. */
    private void shoot(Minecraft mc, float part, Path frames) {
        Path file = frames.resolve(String.format("%05d.png", frame));
        shoot(mc, part, image -> {
            try {
                image.writeToFile(file);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
    }

    private void shoot(Minecraft mc, float part, Consumer<NativeImage> sink) {
        DeltaTracker time = new DeltaTracker() {
            @Override
            public float getGameTimeDeltaTicks() {
                return 1f / FRAMES_PER_TICK;
            }

            @Override
            public float getGameTimeDeltaPartialTick(boolean ignoreFrozen) {
                return part;
            }

            @Override
            public float getRealtimeDeltaTicks() {
                return 1f / FRAMES_PER_TICK;
            }
        };
        int width = mc.getWindow().getWidth(), height = mc.getWindow().getHeight();
        mc.getWindow().setWidth(WIDTH);
        mc.getWindow().setHeight(HEIGHT);
        int scale = mc.getWindow().getGuiScale();
        mc.getWindow().setGuiScale(GUI_SCALE);
        mc.gameRenderer.mainRenderTarget().resize(WIDTH, HEIGHT);
        mc.gameRenderer.update(time);
        mc.gameRenderer.extract(time, true);
        mc.gameRenderer.render(time, true);
        RenderSystem.getDevice().createCommandEncoder().submit();
        frame++;
        Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                sink.accept(image);
            }
            saved.incrementAndGet();
        });
        mc.getWindow().setWidth(width);
        mc.getWindow().setHeight(height);
        mc.getWindow().setGuiScale(scale);
        mc.gameRenderer.mainRenderTarget().resize(width, height);
    }

    private void encode(String name, Path frames) throws IOException, InterruptedException {
        Files.createDirectories(out);
        String input = frames.resolve("%05d.png").toString();
        int result = new ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", "-framerate", String.valueOf(20 * FRAMES_PER_TICK), "-i", input, "-c:v", "libx264", "-crf", "26", "-preset", "medium",
                "-pix_fmt", "yuv420p", "-movflags", "+faststart", out.resolve(name + ".mp4").toString()).inheritIO().start().waitFor();
        if (result != 0) throw new AssertionError("ffmpeg failed for " + name);
        for (File file : frames.toFile().listFiles()) file.delete();
        Files.delete(frames);
    }

    /** Behind the bot, turning along slowly, and closer where a wall is in the way. */
    private Camera follow(double distance, double height) {
        return (mc, bot) -> {
            cameraYaw += Mth.wrapDegrees(bot.getYRot() + 25 - cameraYaw) * 0.06;
            Vec3 head = bot.position().add(0, 1.5, 0);
            Vec3 way = Vec3.directionFromRotation(0, (float) cameraYaw).scale(-distance).add(0, height, 0);
            HitResult wall = mc.level.clip(new ClipContext(head, head.add(way), ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, bot));
            double room = wall.getType() == HitResult.Type.MISS ? way.length() : Math.max(0.6, wall.getLocation().distanceTo(head) - 0.35);
            if (cameraDistance == 0) cameraDistance = room;
            cameraDistance = room < cameraDistance ? room : cameraDistance + (room - cameraDistance) * 0.1;
            // Without room to film from, for example in a tunnel, it shows what he sees.
            boolean inside = mc.getCameraEntity() == bot, tight = cameraDistance < (inside ? 2.6 : 1.5);
            // Not back and forth all the time.
            sinceSwitch++;
            if (tight != inside && (tight || sinceSwitch > OUTSIDE_AGAIN)) {
                mc.setCameraEntity(tight ? bot : mc.player);
                sinceSwitch = 0;
            }
            put(mc, head.add(way.normalize().scale(cameraDistance)), head);
        };
    }

    /** Behind him, and now and then from high above, where the whole maze shows. */
    private Camera overMaze() {
        Camera behind = follow(3.5, 1.7);
        int[] ticks = {0};
        return (mc, bot) -> {
            int now = ticks[0]++ % 1100;
            if (now < 700) {
                cameraSpot = null;
                behind.aim(mc, bot);
                return;
            }
            mc.setCameraEntity(mc.player);
            Vec3 spot = bot.position().add(0, 24, 7);
            cameraSpot = cameraSpot == null ? spot : cameraSpot.add(spot.subtract(cameraSpot).scale(0.12));
            put(mc, cameraSpot, cameraSpot.add(0, -24, -7));
        };
    }

    /** Goes round the bot only when something gets in between. */
    private Camera orbit(double distance, double height) {
        return (mc, bot) -> {
            Vec3 chest = bot.position().add(0, 1.2, 0), spot = null;
            for (int i = 0; i < 24; i++) {
                double yaw = cameraYaw + (i % 2 == 0 ? 1 : -1) * ((i + 1) / 2) * 15;
                Vec3 place = bot.position().add(Vec3.directionFromRotation(0, (float) yaw).scale(-distance)).add(0, height, 0);
                if (mc.level.clip(new ClipContext(chest, place, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, bot)).getType() != HitResult.Type.MISS) continue;
                cameraYaw = yaw;
                spot = place;
                break;
            }
            if (spot == null) spot = bot.position().add(0, distance, 0.1);
            cameraSpot = cameraSpot == null || cameraSpot.distanceTo(spot) > 6 ? spot : cameraSpot.add(spot.subtract(cameraSpot).scale(0.2));
            put(mc, cameraSpot, chest);
        };
    }

    /** Always on the same side of the bot. */
    private Camera beside(Vec3 offset) {
        return (mc, bot) -> {
            Vec3 spot = bot.position().add(offset);
            cameraSpot = cameraSpot == null ? spot : cameraSpot.add(spot.subtract(cameraSpot).scale(0.15));
            put(mc, cameraSpot, bot.position().add(0, 1.2, 0));
        };
    }

    /** From one spot, turning to keep the bot in view. */
    private Camera watch(double distance) {
        Vec3 spot = game.computeOnClient(mc -> {
            Vec3 feet = bot(mc).position();
            for (int i = 0; i < 16; i++) { // somewhere it can be seen from
                Vec3 place = feet.add(Vec3.directionFromRotation(0, 160 + i * 22.5f).scale(distance)).add(0, 3, 0);
                boolean free = mc.level.clip(new ClipContext(feet.add(0, 1.5, 0), place, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, bot(mc))).getType() == HitResult.Type.MISS;
                if (free) return place;
            }
            return feet.add(0, distance, 0.1);
        });
        return (mc, bot) -> put(mc, spot, bot.position().add(0, 1.2, 0));
    }

    private static void put(Minecraft mc, Vec3 eye, Vec3 target) {
        Vec3 way = target.subtract(eye);
        float yaw = (float) Math.toDegrees(Math.atan2(-way.x, way.z)), pitch = (float) -Math.toDegrees(Math.atan2(way.y, way.horizontalDistance()));
        mc.player.setPos(eye.subtract(0, mc.player.getEyeHeight(), 0));
        mc.player.setDeltaMovement(Vec3.ZERO);
        mc.player.setYRot(mc.player.yRotO + Mth.wrapDegrees(yaw - mc.player.yRotO));
        mc.player.setXRot(pitch);
    }

    private static AbstractClientPlayer bot(Minecraft mc) {
        return mc.level.players().stream().filter(p -> p != mc.player).findFirst().orElse(null);
    }

    private void server(String command) {
        world.getServer().runCommand(command);
    }
}
