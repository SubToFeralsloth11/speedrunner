package dev.speedrunner.mixin;

import dev.speedrunner.BotPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.SleepStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.List;

/** Without this, an awake bot would stop the night from being skipped. */
@Mixin(SleepStatus.class)
abstract class SleepStatusMixin {
    @ModifyVariable(method = "update", at = @At("HEAD"), argsOnly = true)
    private List<ServerPlayer> speedrunner$ignoreAwakeBot(List<ServerPlayer> players) {
        for (ServerPlayer player : players) {
            if (player instanceof BotPlayer && !player.isSleeping()) return players.stream().filter(p -> !(p instanceof BotPlayer) || p.isSleeping()).toList();
        }
        return players;
    }
}
