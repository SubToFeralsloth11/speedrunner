package dev.speedrunner;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongPredicate;
import java.util.function.Predicate;

/**
 * Everything the bot knows about one dimension. Only what it saw or touched goes in, and it can be out of date:
 * something that changed out of sight is remembered the way it was.
 */
public final class Memory {
    /** 8 KB each. Beyond this the farthest places are forgotten, except their landmarks. */
    private static final int MAX_SECTIONS = 4096;
    private static final int FORGET_AT_ONCE = 512;
    private static final int LAKE_DEPTH = 22, SEA = 61;
    /** What water in a cave costs more, in blocks to walk. */
    private static final int CAVE_WATER = 60;
    /** How far the ores of one place are apart, and what going to the next place costs. */
    private static final double VEIN = 9, NEXT_TRIP = 40;
    private static final int MAX_LANDMARKS = 20_000, FAR = 160;

    /** Something that moves, where it was last seen. */
    public record Sighting(UUID id, EntityType<?> type, String name, Vec3 pos, long tick, ItemStack item) {}

    /** A kind of landmark: how many are remembered and where the nearest one is. */
    public record Landmark(Block block, int count, BlockPos nearest) {}

    private final Long2ObjectOpenHashMap<char[]> sections = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Block> landmarks = new Long2ObjectOpenHashMap<>();
    private final Set<Block> knownKinds = new HashSet<>();
    private final Map<UUID, Sighting> creatures = new HashMap<>();
    private final Long2IntOpenHashMap visits = new Long2IntOpenHashMap();
    /** One reachable water source per area of 8 by 8 blocks. */
    private final Long2LongOpenHashMap water = new Long2LongOpenHashMap();
    /** One block of a fortress per section. */
    private final Long2LongOpenHashMap fortress = new Long2LongOpenHashMap();
    /** What it only knows from earlier runs, or did at first. */
    private final LongOpenHashSet expected = new LongOpenHashSet();
    private Vec3 curiosity;
    /** Whether falling off something here is usually the end. */
    private final boolean perilous;

    private long lastKey = Long.MIN_VALUE;
    private char[] lastSection;

    Memory(boolean perilous) {
        this.perilous = perilous;
    }

    boolean perilous() {
        return perilous;
    }

    char cell(int x, int y, int z) {
        char[] section = section(SectionPos.asLong(x >> 4, y >> 4, z >> 4));
        return section == null ? Cells.UNKNOWN_CELL : section[index(x, y, z)];
    }

    byte kind(int x, int y, int z) {
        return Cells.kind(cell(x, y, z));
    }

    private char[] section(long key) {
        if (key != lastKey) {
            lastKey = key;
            lastSection = sections.get(key);
        }
        return lastSection;
    }

    private static int index(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | x & 15;
    }

    void remember(int x, int y, int z, BlockState state) {
        long key = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
        char[] section = section(key);
        if (section == null) {
            section = new char[4096];
            sections.put(key, section);
            lastSection = section;
        }
        int index = index(x, y, z);
        char cell = Cells.of(state);
        if (section[index] == cell) return;
        section[index] = cell;

        long pos = BlockPos.asLong(x, y, z);
        if (Cells.kind(cell) == Cells.WATER && state.getFluidState().isSource() && kind(x, y + 1, z) != Cells.WATER) {
            water.put(SectionPos.asLong(x >> 3, 0, z >> 3), pos);
        }
        if (state.is(Blocks.NETHER_BRICKS)) fortress.put(key, pos);
        if (!Cells.isLandmark(state)) {
            landmarks.remove(pos);
        } else if (landmarks.size() < MAX_LANDMARKS || !isCommon(state.getBlock())) {
            landmarks.put(pos, state.getBlock());
            if (knownKinds.add(state.getBlock())) curiosity = Vec3.atCenterOf(new BlockPos(x, y, z));
        }
    }

    void remember(Entity entity, long tick) {
        Sighting before = creatures.put(entity.getUUID(), new Sighting(entity.getUUID(), entity.getType(), entity.getName().getString(),
                entity.position(), tick, entity instanceof ItemEntity drop ? drop.getItem().copy() : ItemStack.EMPTY));
        // Looking an enderman in the eyes makes it angry.
        if (before == null && entity.getType() != EntityTypes.ENDERMAN) curiosity = entity.getEyePosition();
    }

    Map<UUID, Sighting> creatures() {
        return creatures;
    }

    /** The last new thing seen, once. */
    Vec3 takeCuriosity() {
        Vec3 result = curiosity;
        curiosity = null;
        return result;
    }

    /** Counts the time spent in each 16 by 16 area, so that exploring can prefer new ground. */
    void visit(int x, int z) {
        visits.addTo(area(x, z), 1);
    }

    int visits(int x, int z) {
        return visits.get(area(x, z));
    }

    private static long area(int x, int z) {
        return SectionPos.asLong(x >> 4, 0, z >> 4);
    }

    /** There are thousands of these on a long way. */
    private static boolean isCommon(Block block) {
        return block == Blocks.GRAVEL || block == Blocks.LAVA || block.defaultBlockState().is(BlockTags.LOGS) || Want.isOre(block);
    }

    void forgetFarPlaces(BlockPos from) {
        if (landmarks.size() > MAX_LANDMARKS * 3 / 4) {
            landmarks.long2ObjectEntrySet().removeIf(entry -> isCommon(entry.getValue())
                    && Math.hypot(BlockPos.getX(entry.getLongKey()) - from.getX(), BlockPos.getZ(entry.getLongKey()) - from.getZ()) > FAR);
        }
        if (sections.size() <= MAX_SECTIONS) return;
        SectionPos here = SectionPos.of(from);
        List<Long> keys = new ArrayList<>(sections.keySet());
        keys.sort(Comparator.comparingDouble(key -> -here.distSqr(SectionPos.of(key))));
        for (Long key : keys.subList(0, FORGET_AT_ONCE)) sections.remove(key.longValue());
        lastKey = Long.MIN_VALUE;
        lastSection = null;
    }

    /** The remembered landmark that is cheapest to get to, or null. */
    BlockPos findLandmark(BlockPos from, Predicate<Block> what, LongPredicate skip) {
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (Long2ObjectMap.Entry<Block> entry : landmarks.long2ObjectEntrySet()) {
            if (!what.test(entry.getValue()) || skip.test(entry.getLongKey())) continue;
            BlockPos pos = BlockPos.of(entry.getLongKey());
            if (isWet(pos)) continue;
            double up = pos.getY() - from.getY();
            double cost = Math.hypot(pos.getX() - from.getX(), pos.getZ() - from.getZ()) + Math.abs(up) * (up > 4 ? 3 : 1.5);
            if (cost < bestCost) {
                bestCost = cost;
                best = pos;
            }
        }
        return best;
    }

    /** Like the last one, but rather goes a little farther to where there are several. */
    BlockPos findVein(BlockPos from, int need, Predicate<Block> what, LongPredicate skip) {
        List<BlockPos> all = new ArrayList<>();
        for (Long2ObjectMap.Entry<Block> entry : landmarks.long2ObjectEntrySet()) {
            if (!what.test(entry.getValue()) || skip.test(entry.getLongKey())) continue;
            BlockPos pos = BlockPos.of(entry.getLongKey());
            if (!isWet(pos) && !isUnderWater(pos.getX(), pos.getY(), pos.getZ())) all.add(pos);
        }
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (BlockPos pos : all) {
            double up = pos.getY() - from.getY();
            double cost = Math.hypot(pos.getX() - from.getX(), pos.getZ() - from.getZ()) + Math.abs(up) * (up > 4 ? 3 : 1.5);
            if (cost >= bestCost) continue;
            int around = 0;
            for (BlockPos other : all) if (other.closerThan(pos, VEIN)) around++;
            // With too few in one place there is another trip to make.
            cost += (Math.max(1.0, (double) need / around) - 1) * NEXT_TRIP;
            if (cost < bestCost) {
                bestCost = cost;
                best = pos;
            }
        }
        return best;
    }

    /** Under or next to water, where it cannot work. */
    boolean isWet(BlockPos pos) {
        for (Direction side : Direction.values()) {
            if (side != Direction.DOWN && kind(pos.getX() + side.getStepX(), pos.getY() + side.getStepY(), pos.getZ() + side.getStepZ()) == Cells.WATER) return true;
        }
        return false;
    }

    /** The closest lava source that can be reached from above, or null. */
    BlockPos findLava(BlockPos from, LongPredicate skip) {
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (Long2ObjectMap.Entry<Block> entry : landmarks.long2ObjectEntrySet()) {
            if (entry.getValue() != Blocks.LAVA || skip.test(entry.getLongKey())) continue;
            BlockPos pos = BlockPos.of(entry.getLongKey());
            if (!isOpenOrExpected(pos)) continue;
            // Digging down takes several times as long as walking.
            double cost = Math.hypot(pos.getX() - from.getX(), pos.getZ() - from.getZ()) + Math.abs(pos.getY() - from.getY()) * 3;
            if (cost >= bestCost) continue;
            best = pos;
            bestCost = cost;
        }
        return best;
    }

    int countLava(BlockPos around, int distance) {
        int count = 0;
        for (Long2ObjectMap.Entry<Block> entry : landmarks.long2ObjectEntrySet()) {
            if (entry.getValue() == Blocks.LAVA && BlockPos.of(entry.getLongKey()).closerThan(around, distance)) count++;
        }
        return count;
    }

    /** A part of a fortress it has not been in much, or null. */
    BlockPos findFortress(BlockPos from, LongPredicate skip) {
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (long key : fortress.values()) {
            BlockPos pos = BlockPos.of(key);
            if (skip.test(pos.asLong())) continue;
            double cost = Math.sqrt(pos.distSqr(from)) + visits(pos.getX(), pos.getZ()) / 4.0;
            if (cost < bestCost) {
                bestCost = cost;
                best = pos;
            }
        }
        return best;
    }

    BlockPos findWater(BlockPos from) {
        return findWater(from, from, key -> false);
    }

    /** The water with the shortest way over it to somewhere else. */
    BlockPos findWater(BlockPos from, BlockPos to, LongPredicate skip) {
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (long key : water.values()) {
            BlockPos pos = BlockPos.of(key);
            if (kind(pos.getX(), pos.getY(), pos.getZ()) != Cells.WATER || !isOpenOrExpected(pos) || skip.test(key)) continue;
            double cost = Math.sqrt(pos.distSqr(from)) + Math.sqrt(pos.distSqr(to)) + (pos.getY() < SEA ? CAVE_WATER : 0);
            if (cost >= bestCost) continue;
            best = pos;
            bestCost = cost;
        }
        return best;
    }

    /** Not far below a lake or river, whose bottom it may not have seen. */
    boolean isUnderWater(int x, int y, int z) {
        long key = SectionPos.asLong(x >> 3, 0, z >> 3);
        if (!water.containsKey(key)) return false;
        int above = BlockPos.getY(water.get(key)) - y;
        return above > 0 && above < LAKE_DEPTH;
    }

    /** Whether it knows this world from earlier runs. */
    boolean isPractised() {
        return !expected.isEmpty();
    }

    /** Something it saw in an earlier run of this world. */
    void expect(BlockPos pos, Block block) {
        expected.add(pos.asLong());
        remember(pos.getX(), pos.getY(), pos.getZ(), block.defaultBlockState());
        curiosity = null;
    }

    private boolean isOpenOrExpected(BlockPos pos) {
        byte above = kind(pos.getX(), pos.getY() + 1, pos.getZ());
        return above == Cells.OPEN || above == Cells.UNKNOWN && expected.contains(pos.asLong());
    }

    /** Everything worth knowing in the next run: ores and gravel, water, and lava that lies open. */
    Map<BlockPos, Block> worthTelling() {
        Map<BlockPos, Block> result = new HashMap<>();
        for (Long2ObjectMap.Entry<Block> entry : landmarks.long2ObjectEntrySet()) {
            Block block = entry.getValue();
            BlockPos pos = BlockPos.of(entry.getLongKey());
            if (expected.contains(entry.getLongKey())) continue;
            if (block == Blocks.CHEST && pos.getY() > SEA || Want.RAW_IRON.source.test(block) || Want.COAL.source.test(block) || Want.RAW_GOLD.source.test(block) || block == Blocks.GRAVEL && kind(pos.getX(), pos.getY() + 1, pos.getZ()) == Cells.OPEN
                    || block == Blocks.LAVA && kind(pos.getX(), pos.getY() + 1, pos.getZ()) == Cells.OPEN) result.put(pos, block);
        }
        // Water in a cave is often the top of a flooded one.
        for (long key : water.values()) {
            BlockPos pos = BlockPos.of(key);
            if (!expected.contains(key) && pos.getY() >= SEA && kind(pos.getX(), pos.getY() + 1, pos.getZ()) == Cells.OPEN) result.put(pos, Blocks.WATER);
        }
        return result;
    }

    void forgetWater(BlockPos pos) {
        water.remove(SectionPos.asLong(pos.getX() >> 3, 0, pos.getZ() >> 3));
    }

    /** The closest remembered block of a common kind, looking only close by. */
    BlockPos findNearby(BlockPos from, int radius, Predicate<BlockState> what, LongPredicate skip) {
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (int y = -Math.min(radius, 5); y <= Math.min(radius, 5); y++) {
            for (int x = -radius; x <= radius; x++) {
                for (int z = -radius; z <= radius; z++) {
                    double cost = x * x + y * y * 2 + z * z;
                    if (cost >= bestCost) continue;
                    int bx = from.getX() + x, by = from.getY() + y, bz = from.getZ() + z;
                    char cell = cell(bx, by, bz);
                    if (cell == Cells.UNKNOWN_CELL || !what.test(Cells.state(cell)) || skip.test(BlockPos.asLong(bx, by, bz))) continue;
                    BlockPos pos = new BlockPos(bx, by, bz);
                    if (isWet(pos)) continue;
                    best = pos;
                    bestCost = cost;
                }
            }
        }
        return best;
    }

    public boolean remembers(BlockPos pos, Block block) {
        char cell = cell(pos.getX(), pos.getY(), pos.getZ());
        return cell != Cells.UNKNOWN_CELL && Cells.state(cell).is(block);
    }

    public boolean remembersCreature(UUID id) {
        return creatures.containsKey(id);
    }

    public List<Landmark> landmarks(BlockPos from) {
        Map<Block, Landmark> result = new HashMap<>();
        for (Long2ObjectMap.Entry<Block> entry : landmarks.long2ObjectEntrySet()) {
            BlockPos pos = BlockPos.of(entry.getLongKey());
            result.merge(entry.getValue(), new Landmark(entry.getValue(), 1, pos), (a, b) -> new Landmark(a.block(),
                    a.count() + b.count(), a.nearest().distSqr(from) <= b.nearest().distSqr(from) ? a.nearest() : b.nearest()));
        }
        return result.values().stream().sorted(Comparator.comparingDouble(l -> l.nearest().distSqr(from))).toList();
    }
}
