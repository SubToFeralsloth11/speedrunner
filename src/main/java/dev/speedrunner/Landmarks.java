package dev.speedrunner;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Where things roughly are in a world it has practised, like runners know a set seed by heart. It only sets out in their direction:
 * what is really there it still has to see. Other worlds have none.
 */
final class Landmarks {
    static final String VILLAGE = "village", SPAWNER = "spawner", WARPED = "warped", STRONGHOLD = "stronghold", EYES = "eyes", SNOW = "snow";
    /** How far down the tower under the spawner is solid, right under its hole there. */
    static final String SHAFT = "shaft";
    /** Not a place: 1 0 0 for a portal along x, and 0 0 1 along z. */
    static final String PORTAL_WAY = "portalway";

    private static final Block[] BLOCKS = {Blocks.IRON_ORE, Blocks.COAL_ORE, Blocks.GRAVEL, Blocks.LAVA, Blocks.WATER, Blocks.GOLD_ORE, Blocks.CHEST, Blocks.BED.white(), Blocks.PUMPKIN};

    private final Map<String, List<BlockPos>> places = new HashMap<>();
    private final Map<BlockPos, Block> blocks = new HashMap<>();
    private final LongOpenHashSet avoid = new LongOpenHashSet();

    Landmarks(long seed) {
        try (InputStream file = Landmarks.class.getResourceAsStream("/routes/" + seed + ".txt")) {
            if (file == null) return;
            List<String> kinds = List.of("iron", "coal", "gravel", "lava", "water", "gold", "chest", "bed", "pumpkin");
            for (String line : new String(file.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String[] words = line.trim().split(" ");
                if (words.length != 4) continue;
                BlockPos pos = new BlockPos(Integer.parseInt(words[1]), Integer.parseInt(words[2]), Integer.parseInt(words[3]));
                int kind = kinds.indexOf(words[0]);
                if (words[0].equals("avoid")) avoid.add(pos.asLong());
                else if (kind < 0) places.computeIfAbsent(words[0], name -> new ArrayList<>()).add(pos);
                else blocks.put(pos, BLOCKS[kind]);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Blocks in the Overworld that it saw in earlier runs. */
    void recall(Memory memory) {
        blocks.forEach(memory::expect);
    }

    /** Whether this only cost time or its life in earlier runs. */
    boolean avoids(long pos) {
        return avoid.contains(pos);
    }

    int count(String name) {
        return places.getOrDefault(name, List.of()).size();
    }

    /** Null when it does not know. With more than one, this goes round them. */
    BlockPos find(String name, int turn) {
        List<BlockPos> known = places.get(name);
        return known == null ? null : known.get(turn % known.size());
    }
}
