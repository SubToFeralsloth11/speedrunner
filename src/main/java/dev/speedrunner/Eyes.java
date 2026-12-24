package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Sees by sending rays from the eyes through a game window, and stops each one at the first block that cannot be seen
 * through. This is the only way the bot learns about anything out of reach. Darkness does not matter: it has fullbright.
 */
final class Eyes {
    /** The window of the player whose recordings the bot is modelled on: FOV 110, 2560x1382. */
    private static final double HALF_HEIGHT = Math.tan(Math.toRadians(110 / 2.0));
    private static final double HALF_WIDTH = HALF_HEIGHT * 2560 / 1382;

    private static final int RAYS_PER_TICK = 320;
    private static final double RANGE = 96, UNDERWATER_RANGE = 24, UNDER_LAVA_RANGE = 1;
    /** Empty space farther than this is not worth remembering. */
    private static final double AIR_RANGE = 48;
    private static final int CREATURE_INTERVAL = 4;
    private static final double CREATURE_RANGE = 64;

    private final BotPlayer bot;
    private final RandomSource random = RandomSource.create();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private Vec3 eye, ahead, right, up;
    private double range;

    Eyes(BotPlayer bot) {
        this.bot = bot;
    }

    void look(Memory memory) {
        eye = bot.getEyePosition();
        ahead = Vec3.directionFromRotation(bot.getXRot(), bot.getYRot());
        right = Vec3.directionFromRotation(0, bot.getYRot() + 90);
        up = right.cross(ahead);
        range = bot.isEyeInFluid(FluidTags.LAVA) ? UNDER_LAVA_RANGE : bot.isEyeInFluid(FluidTags.WATER) ? UNDERWATER_RANGE : RANGE;

        ServerLevel level = bot.level();
        for (int i = 0; i < RAYS_PER_TICK; i++) {
            double focus = i % 3 == 0 ? 0.35 : 1; // a third of them near the crosshair
            double across = (random.nextDouble() * 2 - 1) * HALF_WIDTH * focus, above = (random.nextDouble() * 2 - 1) * HALF_HEIGHT * focus;
            trace(level, ahead.add(right.scale(across)).add(up.scale(above)).normalize(), range, memory);
        }
        feel(level, memory);
        if (bot.tickCount % CREATURE_INTERVAL == 0) lookForCreatures(level, memory);
    }

    /** It also knows what it is standing in and on. */
    private void feel(ServerLevel level, Memory memory) {
        int y = Ground.feetCell(bot.getY());
        for (int x = Mth.floor(bot.getX() - 0.3); x <= Mth.floor(bot.getX() + 0.3); x++) {
            for (int z = Mth.floor(bot.getZ() - 0.3); z <= Mth.floor(bot.getZ() + 0.3); z++) {
                for (int up = bot.onGround() ? -1 : 0; up <= 1; up++) memory.remember(x, y + up, z, level.getBlockState(cursor.set(x, y + up, z)));
            }
        }
    }

    private void lookForCreatures(ServerLevel level, Memory memory) {
        long now = level.getGameTime();
        Set<UUID> seen = new HashSet<>();
        for (Entity entity : level.getEntities(bot, bot.getBoundingBox().inflate(CREATURE_RANGE), e -> !e.isSpectator() && !e.isInvisible())) {
            Vec3 middle = entity.getBoundingBox().getCenter();
            if (sees(level, middle) || sees(level, entity.getEyePosition()) || sees(level, feet(entity.position()))) {
                seen.add(entity.getUUID());
                memory.remember(entity, now);
            }
        }
        // It is gone if the place where it was can be seen and it is not there.
        for (Iterator<Map.Entry<UUID, Memory.Sighting>> it = memory.creatures().entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Memory.Sighting> entry = it.next();
            if (!seen.contains(entry.getKey()) && sees(level, feet(entry.getValue().pos()))) it.remove();
        }
    }

    /** The same point for seeing a creature and for seeing that it is gone, so one standing still is never lost. */
    private static Vec3 feet(Vec3 pos) {
        return pos.add(0, 0.1, 0);
    }

    private boolean sees(ServerLevel level, Vec3 point) {
        Vec3 offset = point.subtract(eye);
        double distance = offset.length(), depth = offset.dot(ahead);
        if (distance > Math.min(range, CREATURE_RANGE) || depth <= 0) return false;
        if (Math.abs(offset.dot(right)) > depth * HALF_WIDTH || Math.abs(offset.dot(up)) > depth * HALF_HEIGHT) return false;
        return trace(level, offset.normalize(), distance, null) >= distance;
    }

    /** Follows one ray and returns how far it got. With a memory, everything along the way is remembered. */
    private double trace(ServerLevel level, Vec3 way, double max, Memory memory) {
        int x = Mth.floor(eye.x), y = Mth.floor(eye.y), z = Mth.floor(eye.z);
        int stepX = way.x > 0 ? 1 : -1, stepY = way.y > 0 ? 1 : -1, stepZ = way.z > 0 ? 1 : -1;
        double perX = Math.abs(1 / way.x), perY = Math.abs(1 / way.y), perZ = Math.abs(1 / way.z);
        double nextX = perX * (stepX > 0 ? x + 1 - eye.x : eye.x - x);
        double nextY = perY * (stepY > 0 ? y + 1 - eye.y : eye.y - y);
        double nextZ = perZ * (stepZ > 0 ? z + 1 - eye.z : eye.z - z);
        double travelled = 0;
        LevelChunk chunk = null;
        int chunkX = 0, chunkZ = 0;
        while (travelled < max) {
            if (chunk == null || x >> 4 != chunkX || z >> 4 != chunkZ) {
                chunkX = x >> 4;
                chunkZ = z >> 4;
                chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
                if (chunk == null) return travelled; // not loaded, so there is nothing to see
            }
            if (!level.isOutsideBuildHeight(y)) {
                BlockState state = chunk.getBlockState(cursor.set(x, y, z));
                if (state.isAir()) {
                    if (memory != null && travelled < AIR_RANGE) memory.remember(x, y, z, state);
                } else {
                    boolean opaque = state.isSolidRender(), hit = opaque;
                    if (!opaque) {
                        FluidState fluid = state.getFluidState();
                        opaque = fluid.is(FluidTags.LAVA);
                        hit = opaque || !fluid.isEmpty();
                        VoxelShape shape = state.getShape(level, cursor);
                        if (!opaque && !shape.isEmpty() && shape.clip(eye, eye.add(way.scale(max)), cursor) != null) {
                            hit = true;
                            opaque = state.canOcclude() || !state.getVisualShape(level, cursor, CollisionContext.empty()).isEmpty();
                        }
                    }
                    if (hit && memory != null) {
                        memory.remember(x, y, z, state);
                        // It hides what it lies on, but it always lies on something.
                        if (state.is(Blocks.SNOW) && memory.kind(x, y - 1, z) == Cells.UNKNOWN) memory.remember(x, y - 1, z, Blocks.DIRT.defaultBlockState());
                    }
                    if (opaque) return travelled;
                }
            }
            if (nextX < nextY && nextX < nextZ) {
                x += stepX;
                travelled = nextX;
                nextX += perX;
            } else if (nextY < nextZ) {
                y += stepY;
                travelled = nextY;
                nextY += perY;
            } else {
                z += stepZ;
                travelled = nextZ;
                nextZ += perZ;
            }
        }
        return max;
    }
}
