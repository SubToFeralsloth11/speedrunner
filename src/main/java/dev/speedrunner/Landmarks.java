package dev.speedrunner;

import net.minecraft.core.BlockPos;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Where things roughly are in a world it has practised, like runners know a set seed by heart. It only sets out in their direction:
 * what is really there it still has to see. Other worlds have none.
 */
final class Landmarks {
    static final String VILLAGE = "village", SPAWNER = "spawner", WARPED = "warped", STRONGHOLD = "stronghold";

    private final Map<String, BlockPos> places = new HashMap<>();

    Landmarks(long seed) {
        try (InputStream file = Landmarks.class.getResourceAsStream("/routes/" + seed + ".txt")) {
            if (file == null) return;
            for (String line : new String(file.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String[] words = line.trim().split(" ");
                if (words.length == 4) places.put(words[0], new BlockPos(Integer.parseInt(words[1]), Integer.parseInt(words[2]), Integer.parseInt(words[3])));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Null when it does not know. */
    BlockPos find(String name) {
        return places.get(name);
    }
}
