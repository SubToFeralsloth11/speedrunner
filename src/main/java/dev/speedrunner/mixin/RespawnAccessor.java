package dev.speedrunner.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A dead player waits for its respawn button, and nothing hurts it until then. The bot comes back without one. */
@Mixin(ServerGamePacketListenerImpl.class)
public interface RespawnAccessor {
    @Accessor("waitingForRespawn")
    void speedrunner$setWaitingForRespawn(boolean waiting);
}
