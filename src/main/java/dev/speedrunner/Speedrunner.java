package dev.speedrunner;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

public final class Speedrunner implements ModInitializer {
    @Override
    public void onInitialize() {
        // No permission check, so it also works in worlds without cheats.
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> dispatcher.register(
                Commands.literal("speedrunner")
                        .executes(Speedrunner::spawn)
                        .then(Commands.literal("remove").executes(Speedrunner::remove))));
    }

    private static int spawn(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        BotPlayer.summon(context.getSource().getPlayerOrException());
        return 1;
    }

    private static int remove(CommandContext<CommandSourceStack> context) {
        BotPlayer bot = BotPlayer.find(context.getSource().getServer());
        if (bot == null) {
            context.getSource().sendFailure(Component.literal("There is no speedrunner to remove"));
            return 0;
        }
        bot.leave();
        return 1;
    }
}
