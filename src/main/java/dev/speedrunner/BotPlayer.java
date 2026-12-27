package dev.speedrunner;

import com.mojang.authlib.GameProfile;
import dev.speedrunner.mixin.RespawnAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndPortalBlock;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

/** A survival player run by the server instead of by a client. Its {@link Brain} presses the keys. */
public final class BotPlayer extends ServerPlayer {
    private static final String NAME = "Speedrunner";
    /** How many default skins the game picks from, by player id. */
    private static final int DEFAULT_SKINS = 18;
    private static final int DEATH_ANIMATION_TICKS = 19, MOST_DEATHS = 15;

    private final Brain brain = new Brain(this);
    private Vec3 pendingKnock;
    private boolean leaving;

    private BotPlayer(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation options) {
        super(server, level, profile, options);
    }

    static BotPlayer find(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player instanceof BotPlayer bot && !bot.leaving) return bot;
        }
        return null;
    }

    /** Puts the bot in front of the player, facing them. There is only ever one: a second call moves it. */
    static void summon(ServerPlayer owner) {
        MinecraftServer server = owner.level().getServer();
        Vec3 spot = spotInFrontOf(owner);
        float yaw = owner.getYRot() + 180;
        BotPlayer bot = find(server);
        if (bot != null && bot.isAlive()) {
            bot.teleportTo(owner.level(), spot.x, spot.y, spot.z, Set.of(), yaw, 0, true);
            bot.setYHeadRot(yaw);
            return;
        }
        if (bot != null) bot.removeNow();

        // Same signed skin and same visible skin layers as the player.
        GameProfile profile = new GameProfile(idFor(owner.getUUID()), NAME, owner.getGameProfile().properties());
        join(server, owner.level(), profile, owner.clientInformation(), spot, yaw);
    }

    /** A bot without an owner, for training. */
    static BotPlayer create(MinecraftServer server, ServerLevel level, Vec3 spot) {
        return join(server, level, new GameProfile(idFor(new UUID(0, 0)), NAME), ClientInformation.createDefault(), spot, 0);
    }

    private static BotPlayer join(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation options, Vec3 spot, float yaw) {
        BotPlayer bot = new BotPlayer(server, level, profile, options);
        bot.snapTo(spot.x, spot.y, spot.z, yaw, 0);
        bot.setYHeadRot(yaw);
        hideNameTag(server.getScoreboard());
        server.getPlayerList().placeNewPlayer(new BotConnection(bot), bot, new CommonListenerCookie(profile, 0, options, false));
        bot.setGameMode(GameType.SURVIVAL);
        bot.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket()); // it cannot be hurt until it has "loaded"
        return bot;
    }

    /** There is nobody to watch the credits, so it goes straight home. */
    @Override
    public void showEndCredits() {
        seenCredits = true;
        brain.reach("beat the game");
    }

    /** Through the End portal, without the portal. */
    void teleportToEnd() {
        teleport(((EndPortalBlock) Blocks.END_PORTAL).getPortalDestination(level(), this, blockPosition()));
    }

    Brain brain() {
        return brain;
    }

    /** A fixed id that also gives the same default skin, for players who never set one. */
    private static UUID idFor(UUID owner) {
        for (int i = 0; ; i++) {
            UUID id = UUID.nameUUIDFromBytes(("speedrunner:" + i).getBytes(StandardCharsets.UTF_8));
            if (Math.floorMod(id.hashCode(), DEFAULT_SKINS) == Math.floorMod(owner.hashCode(), DEFAULT_SKINS)) return id;
        }
    }

    private static Vec3 spotInFrontOf(ServerPlayer owner) {
        Vec3 ahead = owner.position().add(Vec3.directionFromRotation(0, owner.getYRot()).scale(2));
        for (int up : new int[] {0, 1, -1}) {
            Vec3 spot = ahead.add(0, up, 0);
            AABB body = owner.getDimensions(Pose.STANDING).makeBoundingBox(spot);
            boolean free = owner.level().noCollision(body), floor = !owner.level().noCollision(body.move(0, -0.2, 0));
            if (free && floor) return spot;
        }
        return owner.position();
    }

    /** Name tags can only be hidden through a team. */
    private static void hideNameTag(Scoreboard scoreboard) {
        PlayerTeam team = scoreboard.getPlayerTeam(NAME);
        if (team == null) team = scoreboard.addPlayerTeam(NAME);
        team.setNameTagVisibility(Team.Visibility.NEVER);
        scoreboard.addPlayerToTeam(NAME, team);
    }

    /** What it knows about the dimension it is in. */
    public Memory memory() {
        return brain.memory();
    }

    /** Sends it to a place. Null lets it go on with the run. */
    public void goTo(BlockPos goal) {
        brain.goTo(goal);
    }

    /** The place it was sent to, or null once it is there. */
    public BlockPos goal() {
        return brain.goal();
    }

    @Override
    public void die(DamageSource source) {
        brain.died(getCombatTracker().getDeathMessage().getString());
        super.die(source);
    }

    /** Like a player it can start again from its spawn point. In the End there would be no way back to its things. */
    boolean comesBack() {
        return !leaving && level().dimension() != Level.END && (brain.deaths() <= MOST_DEATHS || brain.isInMaze()) && System.getProperty("speedrunner.drill") == null;
    }

    private void comeBack() {
        dead = false;
        deathTime = 0;
        setHealth(getMaxHealth());
        removeAllEffects();
        clearFire();
        resetFallDistance();
        setAirSupply(getMaxAirSupply());
        getFoodData().setFoodLevel(20);
        getFoodData().setSaturation(5);
        setLastHurtByMob(null);
        setPose(Pose.STANDING);
        setDeltaMovement(Vec3.ZERO);
        teleport(findRespawnPositionAndUseSpawnBlock(true, TeleportTransition.DO_NOTHING));
        ((RespawnAccessor) connection).speedrunner$setWaitingForRespawn(false);
        connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket()); // until then nothing can hurt it, like when it joins
        // Players nearby still see it lying there dead, until it shows up for them as somebody new.
        level().getChunkSource().removeEntity(this);
        level().getChunkSource().addEntity(this);
        brain.cameBack();
    }

    void knock(Vec3 movement) {
        pendingKnock = movement;
    }

    /** Leaves at the end of this tick, because it may be called while the server is going through its players. */
    void leave() {
        if (leaving) return;
        leaving = true;
        MinecraftServer server = level().getServer();
        server.schedule(new TickTask(server.getTickCount(), this::removeNow));
    }

    private void removeNow() {
        MinecraftServer server = level().getServer();
        if (server.getPlayerList().getPlayer(getUUID()) != this) return;
        leaving = true;
        disconnect();
        server.getPlayerList().remove(this);
        PlayerTeam team = server.getScoreboard().getPlayerTeam(NAME);
        if (team != null) server.getScoreboard().removePlayerTeam(team);
    }

    @Override
    public void tick() {
        if (pendingKnock != null) {
            setDeltaMovement(pendingKnock);
            pendingKnock = null;
        }
        if (isAlive()) brain.tick();
        Vec3 before = position();
        super.tick();
        doTick(); // normally driven by the connection
        Vec3 moved = position().subtract(before);
        if (moved.lengthSqr() < 100) checkMovementStatistics(moved.x, moved.y, moved.z); // makes running cost food
        level().getChunkSource().move(this);
        if (deathTime >= DEATH_ANIMATION_TICKS) {
            if (comesBack()) comeBack();
            else leave();
        }
    }

    /** The server moves this player itself instead of waiting for movement packets. */
    @Override
    public boolean isClientAuthoritative() {
        return false;
    }

    @Override
    public ServerPlayer teleport(TeleportTransition transition) {
        ServerPlayer result = super.teleport(transition);
        if (isChangingDimension()) hasChangedDimension(); // a client would confirm this
        return result;
    }
}
