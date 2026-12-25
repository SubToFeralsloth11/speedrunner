package dev.speedrunner;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** /speedrunner action: lists what the bot can do, or makes it do something. */
final class ActionCommand {
    private static final int LOGS = 4, STONES = 8, IRON = 3;
    private static final int BRIDGE = 16;
    /** How high it is lifted to show a clutch, when cheats are on. */
    private static final int LIFT = 24, OPEN_SKY_SEARCH = 8;

    private ActionCommand() {}

    static CompletableFuture<Suggestions> suggest(CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        return SharedSuggestionProvider.suggest(Arrays.stream(Action.values()).map(Action::id), builder);
    }

    static int list(CommandContext<CommandSourceStack> context) {
        MutableComponent text = Component.literal("The speedrunner can do:").withStyle(ChatFormatting.GREEN);
        for (Action action : Action.values()) if (action.works()) name(text, " + ", action, ChatFormatting.GREEN);
        text.append(Component.literal("\nThe speedrunner can't do reliably yet:").withStyle(ChatFormatting.RED));
        for (Action action : Action.values()) if (!action.works()) name(text, " x ", action, ChatFormatting.RED);
        text.append(Component.literal("\nOpen chat and point at a name to read about it, or use /speedrunner action <name>").withStyle(ChatFormatting.GRAY));
        context.getSource().sendSuccess(() -> text, false);
        return 1;
    }

    /** What it does shows up when pointing at it, and clicking it fills in the command. */
    private static void name(MutableComponent text, String mark, Action action, ChatFormatting color) {
        text.append(Component.literal(mark).withStyle(color)).append(Component.literal(action.id()).withStyle(style -> style.withColor(ChatFormatting.WHITE)
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(action.description)))
                .withClickEvent(new ClickEvent.SuggestCommand("/speedrunner action " + action.id()))));
    }

    static int run(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        String name = StringArgumentType.getString(context, "name");
        Action action = Action.find(name);
        if (action == null) return fail(source, "There is no action called " + name + ". Use /speedrunner action to see them all");
        boolean cheats = Commands.LEVEL_GAMEMASTERS.check(source.permissions());
        if (action == Action.DRAGON && !cheats) return fail(source, "Cheats need to be on to send the speedrunner to the End");
        BotPlayer bot = Speedrunner.findOrFail(context);
        if (bot == null) return 0;

        Brain brain = bot.brain();
        Strategy strategy = brain.strategy();
        Consumer<String> tell = teller(source, brain);
        return switch (action) {
            case WOOD -> until(source, brain, action, tell, Want.LOG, LOGS);
            case STONE -> until(source, brain, action, tell, Want.COBBLE, STONES);
            case CRAFT -> until(source, brain, action, tell, Want.STONE_PICKAXE, 1);
            case IRON -> until(source, brain, action, tell, Want.RAW_IRON, IRON);
            case SMELT -> until(source, brain, action, tell, Want.IRON, IRON);
            case SHIELD -> brain.count(Want.SHIELD) > 0 ? fail(source, "The speedrunner already has a shield")
                    : until(source, brain, action, tell, Want.SHIELD, 1);
            case IRON_ARMOR -> strategy.towardsArmor() == null ? fail(source, "The speedrunner already has full iron armor")
                    : start(source, brain, action, false, strategy::towardsArmor, tell);
            case WATER_BUCKET -> brain.count(Want.WATER_BUCKET) > 0 ? fail(source, "The speedrunner already has a water bucket")
                    : start(source, brain, action, false, strategy::towardsWater, tell);
            case NETHER_PORTAL -> strategy.towardsNether() == null ? fail(source, "The speedrunner is already in the Nether")
                    : start(source, brain, action, false, strategy::towardsNether, tell);
            case BLAZE_RODS -> {
                int rods = brain.count(Want.BLAZE_ROD) + strategy.rods();
                yield start(source, brain, action, false, () -> strategy.towardsRods(rods), tell);
            }
            case ENDER_PEARLS -> {
                int pearls = Strategy.KNOWN_PEARLS;
                yield start(source, brain, action, false, () -> strategy.towardsPearls(pearls), tell);
            }
            case STRONGHOLD -> !brain.knows(Landmarks.STRONGHOLD) ? fail(source, "The speedrunner can only find the stronghold in worlds he has practised so far")
                    : !strategy.hasAllForEyes() ? fail(source, "The speedrunner needs eyes of ender, or 6 blaze rods and 11 ender pearls to make them")
                    : start(source, brain, action, false, strategy::towardsEnd, tell);
            case CLUTCH -> clutch(source, bot, cheats, tell);
            case GOD_BRIDGE -> brain.hands.spareBlocks() < BRIDGE ? fail(source, "He needs " + BRIDGE + " blocks for that")
                    : start(source, brain, action, true, () -> new GodBridge(brain, bot.getDirection(), BRIDGE), tell);
            case HUNT -> {
                int food = brain.foodPoints();
                start(source, brain, action, false, () -> strategy.towardsFood(food), tell);
                if (!strategy.knowsPrey()) brain.lookAround();
                yield 1;
            }
            case EAT -> {
                if (brain.bestFood() == null) yield fail(source, "The speedrunner has no food. Try /speedrunner action hunt");
                if (!bot.getFoodData().needsFood()) yield fail(source, "The speedrunner is not hungry");
                yield start(source, brain, action, true, () -> new Activities.Eat(brain), tell);
            }
            case FIGHT -> {
                Memory.Sighting monster = strategy.nearestMonster();
                if (monster == null) yield fail(source, "The speedrunner has not seen a monster nearby");
                yield start(source, brain, action, true, () -> new Activities.Hunt(brain, monster), tell);
            }
            case EXPLORE -> start(source, brain, action, true, strategy::elsewhere, tell);
            case RUN -> {
                brain.order(null);
                source.sendSuccess(() -> Component.literal("The speedrunner goes on with his run"), false);
                yield 1;
            }
            case DRAGON -> dragon(source, bot);
            default -> throw new IllegalStateException(action + " is marked as working, but there is nothing to do it");
        };
    }

    /** Gets this many more of something. */
    private static int until(CommandSourceStack source, Brain brain, Action action, Consumer<String> tell, Want want, int more) {
        int count = brain.count(want) + more;
        return start(source, brain, action, false, () -> brain.strategy().towards(want, count), tell);
    }

    private static int start(CommandSourceStack source, Brain brain, Action action, boolean once, Supplier<Activity> steps, Consumer<String> tell) {
        brain.order(new Order(action.id(), once, steps, tell));
        source.sendSuccess(() -> action.works() ? Component.literal("The speedrunner starts with " + action.id())
                : Component.literal("The speedrunner can't do " + action.id() + " reliably yet, but he will try").withStyle(ChatFormatting.YELLOW), false);
        return 1;
    }

    private static int clutch(CommandSourceStack source, BotPlayer bot, boolean cheats, Consumer<String> tell) {
        Brain brain = bot.brain();
        if (bot.level().dimension() == Level.NETHER) return fail(source, "Water does not work in the Nether");
        int before = brain.clutches();
        boolean hasBucket = brain.count(Want.WATER_BUCKET) > 0;
        if (!cheats) {
            if (!hasBucket) return fail(source, "He needs a water bucket for that. Try /speedrunner action water_bucket, or turn cheats on");
            if (brain.hands.spareBlocks() < Activities.Clutch.BLOCKS) {
                return fail(source, "He needs " + Activities.Clutch.BLOCKS + " blocks to climb up. Try /speedrunner action stone, or turn cheats on");
            }
            return start(source, brain, Action.CLUTCH, true, () -> new Activities.Clutch(brain, before), tell);
        }
        // With cheats it gets a bucket and a lift, unless there is a roof.
        BlockPos open = openSky(bot);
        if (open == null) return fail(source, "The speedrunner needs open sky above him for that");
        if (!hasBucket) bot.addItem(new ItemStack(Items.WATER_BUCKET));
        if (brain.count(Want.WATER_BUCKET) == 0) return fail(source, "The speedrunner has no room for a water bucket");
        start(source, brain, Action.CLUTCH, true, () -> new Activities.Clutch(brain, before), tell);
        bot.teleportTo(bot.level(), open.getX() + 0.5, open.getY() + LIFT, open.getZ() + 0.5, Set.of(), bot.getYRot(), bot.getXRot(), true);
        return 1;
    }

    /** The closest spot of ground with nothing above it, or null. */
    private static BlockPos openSky(BotPlayer bot) {
        BlockPos feet = bot.blockPosition(), best = null;
        for (int x = -OPEN_SKY_SEARCH; x <= OPEN_SKY_SEARCH; x++) {
            for (int z = -OPEN_SKY_SEARCH; z <= OPEN_SKY_SEARCH; z++) {
                BlockPos top = bot.level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, feet.offset(x, 0, z));
                if (Math.abs(top.getY() - feet.getY()) <= 3 && (best == null || top.distSqr(feet) < best.distSqr(feet))) best = top;
            }
        }
        return best;
    }

    private static int dragon(CommandSourceStack source, BotPlayer bot) {
        if (bot.level().dimension() != Level.END) bot.teleportToEnd();
        Brain brain = bot.brain();
        // Anywhere else, for example after being called back, this is over.
        brain.order(new Order(Action.DRAGON.id(), false, () -> bot.level().dimension() == Level.END ? new DragonFight(brain) : null, line -> {}));
        int beds = brain.count(DragonFight::isBed), snowballs = brain.count(Want.SNOWBALL);
        source.sendSuccess(() -> Component.literal("The speedrunner is in the End and fights the dragon, with " + beds + " beds and " + snowballs + " snowballs. He loses most of the time"
                + (beds < 5 || snowballs < 20 ? ", and without about 6 beds and 48 snowballs he has no chance" : "")).withStyle(ChatFormatting.YELLOW), false);
        return 1;
    }

    private static int fail(CommandSourceStack source, String why) {
        source.sendFailure(Component.literal(why));
        return 0;
    }

    /** Orders can take minutes, so by then the player may have left or died. */
    private static Consumer<String> teller(CommandSourceStack source, Brain brain) {
        MinecraftServer server = source.getServer();
        UUID player = source.getPlayer() == null ? null : source.getPlayer().getUUID();
        return line -> {
            brain.note("* " + line);
            ServerPlayer listener = player == null ? null : server.getPlayerList().getPlayer(player);
            if (listener != null) listener.sendSystemMessage(Component.literal(line));
        };
    }
}
