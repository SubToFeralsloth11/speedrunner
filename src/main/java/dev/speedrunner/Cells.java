package dev.speedrunner;

import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Set;

/** What a remembered block means to someone on foot. A cell is 0 when unknown, otherwise the block state id plus one. */
final class Cells {
    static final char UNKNOWN_CELL = 0;

    static final byte UNKNOWN = 1, OPEN = 2, /** Can be stood in, like a slab. */ LOW = 3, SOLID = 4,
            /** Too high to jump on, like a fence. */ TALL = 5, WATER = 6, DANGER = 7;

    private static final Set<Block> DANGERS = Set.of(Blocks.LAVA, Blocks.CACTUS, Blocks.MAGMA_BLOCK, Blocks.SWEET_BERRY_BUSH,
            Blocks.POWDER_SNOW, Blocks.COBWEB, Blocks.WITHER_ROSE, Blocks.POINTED_DRIPSTONE, Blocks.BUBBLE_COLUMN,
            Blocks.SCAFFOLDING, Blocks.NETHER_PORTAL, Blocks.END_PORTAL);

    private static final byte[] KINDS = new byte[Character.MAX_VALUE + 1];
    private static final float[] HEIGHTS = new float[Character.MAX_VALUE + 1];

    private Cells() {}

    static char of(BlockState state) {
        return (char) (Block.getId(state) + 1);
    }

    static BlockState state(char cell) {
        return Block.stateById(cell - 1);
    }

    static byte kind(char cell) {
        byte kind = KINDS[cell];
        return kind != 0 ? kind : classify(cell);
    }

    /** How high the block's top is above its bottom. Only useful for LOW cells. */
    static float height(char cell) {
        kind(cell);
        return HEIGHTS[cell];
    }

    private static byte classify(char cell) {
        byte kind = UNKNOWN;
        if (cell != UNKNOWN_CELL) {
            BlockState state = state(cell);
            VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            double height = shape.isEmpty() ? 0 : shape.max(Direction.Axis.Y);
            HEIGHTS[cell] = (float) height;
            if (DANGERS.contains(state.getBlock()) || state.is(BlockTags.FIRE) || state.is(BlockTags.CAMPFIRES)) kind = DANGER;
            else if (height == 0) kind = state.getFluidState().is(FluidTags.WATER) ? WATER : OPEN;
            else if (height > 1) kind = TALL;
            else kind = height > 0.8 ? SOLID : LOW;
        }
        return KINDS[cell] = kind;
    }

    /** Things worth remembering by name: a runner would want to find them again. */
    static boolean isLandmark(BlockState state) {
        Block block = state.getBlock();
        return state.is(BlockTags.LOGS) || state.is(BlockTags.BEDS) || state.is(BlockTags.PORTALS)
                || state.is(ConventionalBlockTags.ORES) || state.is(ConventionalBlockTags.VILLAGER_JOB_SITES)
                || block instanceof EntityBlock
                || block == Blocks.CRAFTING_TABLE || block == Blocks.OBSIDIAN || block == Blocks.END_PORTAL_FRAME || block == Blocks.PUMPKIN || block == Blocks.CARVED_PUMPKIN || block == Blocks.GRAVEL || block == Blocks.HAY_BLOCK
                || block == Blocks.LAVA && state.getFluidState().isSource();
    }
}
