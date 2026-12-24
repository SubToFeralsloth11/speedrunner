package dev.speedrunner;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;

/** Stands in for the network connection of a player who has no client: nothing is sent and nothing arrives. */
final class BotConnection extends Connection {
    private final BotPlayer bot;

    BotConnection(BotPlayer bot) {
        super(PacketFlow.SERVERBOUND);
        this.bot = bot;
        new EmbeddedChannel(this); // hands this connection an open channel
    }

    @Override
    public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
        // The server leaves knockback from other players to the client, so the bot has to act on it as a client would.
        if (packet instanceof ClientboundSetEntityMotionPacket motion && motion.id() == bot.getId()) bot.knock(motion.movement());
    }

    @Override
    public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocol, T listener) {}

    @Override
    public void setupOutboundProtocol(ProtocolInfo<?> protocol) {}

    @Override
    public void setReadOnly() {}

    /** Called when the bot is kicked or the server closes. */
    @Override
    public void handleDisconnection() {
        bot.leave();
    }
}
