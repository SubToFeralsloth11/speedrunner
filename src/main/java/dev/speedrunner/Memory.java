package dev.speedrunner;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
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

/**
 * Everything the bot knows about one dimension. Only what it saw or touched goes in, and it can be out of date:
 * something that changed out of sight is remembered the way it was.
 */
public final class Memory {
    /** 8 KB each. Beyond this the farthest places are forgotten, except their landmarks. */
    private static final int MAX_SECTIONS = 4096;
    private static final int FORGET_AT_ONCE = 512;
    private static final int MAX_LANDMARKS = 20_000;

    /** Something that moves, where it was last seen. */
    public record Sighting(String name, Vec3 pos, long tick) {}

    /** A kind of landmark: how many are remembered and where the nearest one is. */
    public record Landmark(Block block, int count, BlockPos nearest) {}

    private final Long2ObjectOpenHashMap<char[]> sections = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Block> landmarks = new Long2ObjectOpenHashMap<>();
    private final Set<Block> knownKinds = new HashSet<>();
    private final Map<UUID, Sighting> creatures = new HashMap<>();
    private final Long2IntOpenHashMap visits = new Long2IntOpenHashMap();
    private Vec3 curiosity;

    private long lastKey = Long.MIN_VALUE;
    private char[] lastSection;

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
        if (!Cells.isLandmark(state)) {
            landmarks.remove(pos);
        } else if (landmarks.size() < MAX_LANDMARKS) {
            landmarks.put(pos, state.getBlock());
            if (knownKinds.add(state.getBlock())) curiosity = Vec3.atCenterOf(new BlockPos(x, y, z));
        }
    }

    void remember(Entity entity, long tick) {
        Sighting before = creatures.put(entity.getUUID(), new Sighting(entity.getName().getString(), entity.position(), tick));
        if (before == null) curiosity = entity.getEyePosition();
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

    void forgetFarPlaces(BlockPos from) {
        if (sections.size() <= MAX_SECTIONS) return;
        SectionPos here = SectionPos.of(from);
        List<Long> keys = new ArrayList<>(sections.keySet());
        keys.sort(Comparator.comparingDouble(key -> -here.distSqr(SectionPos.of(key))));
        for (Long key : keys.subList(0, FORGET_AT_ONCE)) sections.remove(key.longValue());
        lastKey = Long.MIN_VALUE;
        lastSection = null;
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
