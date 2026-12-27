package dev.speedrunner;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.Comparator;

public final class Speedrunner implements ModInitializer {
    private static final int MEMORY_LINES = 12;

    @Override
    public void onInitialize() {
        Trainer.register();
        Drill.register();
        Scout.register();
        // No permission check, so it also works in worlds without cheats.
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> dispatcher.register(
                Commands.literal("speedrunner")
                        .executes(Speedrunner::spawn)
                        .then(Commands.literal("memory").executes(Speedrunner::memory))
                        .then(Commands.literal("action").executes(ActionCommand::list)
                                .then(Commands.argument("name", StringArgumentType.word()).suggests(ActionCommand::suggest).executes(ActionCommand::run)))
                        .then(Commands.literal("goto").then(Commands.argument("place", BlockPosArgument.blockPos()).executes(Speedrunner::goTo)))
                        .then(Commands.literal("maze").then(Commands.argument("place", BlockPosArgument.blockPos()).executes(Speedrunner::maze)))
                        .then(Commands.literal("remove").executes(Speedrunner::remove))));
    }

    private static int spawn(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        BotPlayer.summon(context.getSource().getPlayerOrException());
        return 1;
    }

    private static int goTo(CommandContext<CommandSourceStack> context) {
        BotPlayer bot = findOrFail(context);
        if (bot == null) return 0;
        bot.goTo(BlockPosArgument.getBlockPos(context, "place"));
        return 1;
    }

    /** Like goto, but without digging or building: it has to find the way. */
    private static int maze(CommandContext<CommandSourceStack> context) {
        BotPlayer bot = findOrFail(context);
        if (bot == null) return 0;
        bot.brain().walkTo(BlockPosArgument.getBlockPos(context, "place"));
        return 1;
    }

    /** Lists what the bot remembers, nearest first. */
    private static int memory(CommandContext<CommandSourceStack> context) {
        BotPlayer bot = findOrFail(context);
        if (bot == null) return 0;
        Memory memory = bot.memory();
        MutableComponent text = Component.literal("The speedrunner remembers:");
        for (Memory.Landmark landmark : memory.landmarks(bot.blockPosition()).stream().limit(MEMORY_LINES).toList()) {
            BlockPos nearest = landmark.nearest();
            text.append("\n" + landmark.count() + " ").append(landmark.block().getName())
                    .append(", nearest at " + nearest.getX() + " " + nearest.getY() + " " + nearest.getZ());
        }
        long now = bot.level().getGameTime();
        memory.creatures().values().stream().sorted(Comparator.comparingLong(sighting -> -sighting.tick())).limit(MEMORY_LINES)
                .forEach(sighting -> text.append("\n" + sighting.name() + ", seen " + (now - sighting.tick()) / 20 + " seconds ago, "
                        + Math.round(sighting.pos().distanceTo(bot.position())) + " blocks away"));
        context.getSource().sendSuccess(() -> text, false);
        return 1;
    }

    private static int remove(CommandContext<CommandSourceStack> context) {
        BotPlayer bot = findOrFail(context);
        if (bot == null) return 0;
        bot.leave();
        return 1;
    }

    static BotPlayer findOrFail(CommandContext<CommandSourceStack> context) {
        BotPlayer bot = BotPlayer.find(context.getSource().getServer());
        if (bot == null) context.getSource().sendFailure(Component.literal("There is no speedrunner. Use /speedrunner first"));
        return bot;
    }
}
