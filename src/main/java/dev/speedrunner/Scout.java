package dev.speedrunner;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;

import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * Looks for worlds that are good to speedrun, without creating them. Turned on with -Dspeedrunner.scout=[seconds]. It prints
 * the best seeds with where everything is, and a score: about how many seconds it takes to get from one to the next.
 */
final class Scout {
    private static final int VILLAGE_CHUNKS = 10, NETHER_CHUNKS = 11, FOREST_RANGE = 144, KEEP = 330, BASTION_FROM_PORTAL = 80, BASTION_FROM_WAY = 56;

    private final MinecraftServer server;
    private final RegistryAccess registries;

    private Scout(MinecraftServer server) {
        this.server = server;
        registries = server.registryAccess();
    }

    static void register() {
        Integer seconds = Integer.getInteger("speedrunner.scout");
        if (seconds != null) ServerLifecycleEvents.SERVER_STARTED.register(server -> new Scout(server).search(seconds));
    }

    private void search(int seconds) {
        Long only = Long.getLong("speedrunner.scoutSeed");
        if (only != null) {
            System.out.println("[run] scout " + check(only));
            server.halt(false);
            return;
        }
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        int checked = IntStream.range(0, Runtime.getRuntime().availableProcessors()).parallel().map(thread -> {
            Random random = new Random();
            int count = 0;
            for (; System.nanoTime() < end; count++) {
                long seed = random.nextLong();
                try {
                    String found = check(seed);
                    if (found != null) System.out.println("[run] scout " + found);
                } catch (RuntimeException e) {
                    System.out.println("[run] scout failed on " + seed + ": " + e);
                }
            }
            return count;
        }).sum();
        System.out.println("[run] scouted " + checked + " seeds");
        server.halt(false);
    }

    private record World(ServerLevel level, ChunkGenerator generator, RandomState random, ChunkGeneratorStructureState state, long seed) {}

    private World world(ResourceKey<Level> dimension, ResourceKey<NoiseGeneratorSettings> settings, long seed) {
        ServerLevel level = server.getLevel(dimension);
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        RandomState random = RandomState.create(registries, settings, seed);
        return new World(level, generator, random, generator.createState(registries.lookupOrThrow(Registries.STRUCTURE_SET), random, seed), seed);
    }

    /** Null when it is nothing special. */
    private String check(long seed) {
        World nether = world(Level.NETHER, NoiseGeneratorSettings.NETHER, seed);
        // The cheapest to rule out goes first. Spawn is close to 0, 0, and the Nether is eight times as small.
        StructureStart fortress = nearest(nether, "nether_complexes", "fortress", 0, 0, NETHER_CHUNKS);
        if (fortress == null) return null;
        BlockPos spawner = null;
        for (StructurePiece piece : fortress.getPieces()) {
            if (!(piece instanceof NetherFortressPieces.MonsterThrone)) continue;
            BlockPos at = piece.getBoundingBox().getCenter();
            if (spawner == null || at.distSqr(BlockPos.ZERO) < spawner.distSqr(BlockPos.ZERO)) spawner = at;
        }
        if (spawner == null) return null;
        World overworld = world(Level.OVERWORLD, NoiseGeneratorSettings.OVERWORLD, seed);
        BlockPos spawn = overworld.random.sampler().findSpawnPosition();
        StructureStart village = nearest(overworld, "villages", "village", spawn.getX() >> 4, spawn.getZ() >> 4, VILLAGE_CHUNKS);
        if (village == null) return null;
        BlockPos center = village.getPieces().getFirst().getBoundingBox().getCenter(), portal = new BlockPos(center.getX() / 8, 70, center.getZ() / 8);
        double toSpawner = across(portal, spawner);
        if (toSpawner > 150) return null;
        // Piglins at the portal are the end of most runs, and so is running into them on the way.
        if (!isCalm(nether, portal) || bastionClose(nether, portal, spawner)) return null;
        BlockPos forest = warpedForest(nether, spawner);
        if (forest == null) return null;
        int houses = 0;
        boolean smith = false;
        StringBuilder where = new StringBuilder();
        for (StructurePiece piece : village.getPieces()) {
            if (!(piece instanceof PoolElementStructurePiece pool)) continue;
            String name = pool.getElement().toString();
            if (name.contains("house")) houses++;
            smith |= name.contains("weaponsmith");
            if (name.contains("smith") || name.contains("armorer") || name.contains("golem")) where.append(", ").append(name.replaceAll(".*/|].*", "")).append(" at ").append(piece.getBoundingBox().getCenter().toShortString());
        }
        BlockPos stronghold = null;
        for (Holder<StructureSet> set : overworld.state.possibleStructureSets()) {
            if (!(set.value().placement() instanceof ConcentricRingsStructurePlacement rings)) continue;
            for (ChunkPos chunk : overworld.state.getRingPositionsFor(rings)) {
                BlockPos at = chunk.getMiddleBlockPosition(30);
                if (stronghold == null || across(at, center) < across(stronghold, center)) stronghold = at;
            }
        }
        double score = across(spawn, center) / 5 + toSpawner / 3 + across(spawner, forest) / 3 + across(center, stronghold) / 5 + (smith ? 0 : 60) + (houses < 7 ? 60 : 0);
        if (score > KEEP) return null;
        BlockPos room = portalRoom(overworld, new ChunkPos(stronghold.getX() >> 4, stronghold.getZ() >> 4));
        return String.format("%.0f seed %d, spawn %s, village %s with %d houses%s, blaze spawner %s, warped forest %s, end portal %s, %.0f blocks from the village", score, seed,
                spawn.toShortString(), center.toShortString(), houses, smith ? " and a smith" : "", spawner.toShortString(), forest.toShortString(),
                room == null ? "?" : room.toShortString(), across(center, stronghold)) + where;
    }

    private static double across(BlockPos a, BlockPos b) {
        return Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
    }

    /** The nearest structure of a set whose name has this in it. */
    private StructureStart nearest(World world, String setName, String name, int x, int z, int radius) {
        StructureSet set = registries.lookupOrThrow(Registries.STRUCTURE_SET).getOrThrow(ResourceKey.create(Registries.STRUCTURE_SET, Identifier.withDefaultNamespace(setName))).value();
        RandomSpreadStructurePlacement placement = (RandomSpreadStructurePlacement) set.placement();
        StructureStart best = null;
        int spacing = placement.spacing();
        for (int rx = Math.floorDiv(x - radius, spacing); rx <= Math.floorDiv(x + radius, spacing); rx++) {
            for (int rz = Math.floorDiv(z - radius, spacing); rz <= Math.floorDiv(z + radius, spacing); rz++) {
                ChunkPos chunk = placement.getPotentialStructureChunk(world.seed, rx * spacing, rz * spacing);
                if (Math.abs(chunk.x() - x) > radius || Math.abs(chunk.z() - z) > radius || !placement.isStructureChunk(world.state, chunk.x(), chunk.z())) continue;
                StructureStart start = generate(world, set, name, chunk);
                if (start != null && (best == null || distance(start, x, z) < distance(best, x, z))) best = start;
            }
        }
        return best;
    }

    private static double distance(StructureStart start, int x, int z) {
        return Math.hypot(start.getChunkPos().x() - x, start.getChunkPos().z() - z);
    }

    /** Like the game does it: tries the structures of the set in a random order until one fits. */
    private StructureStart generate(World world, StructureSet set, String name, ChunkPos chunk) {
        List<StructureSet.StructureSelectionEntry> left = new java.util.ArrayList<>(set.structures());
        var random = new net.minecraft.world.level.levelgen.WorldgenRandom(new net.minecraft.world.level.levelgen.LegacyRandomSource(0));
        random.setLargeFeatureSeed(world.seed, chunk.x(), chunk.z());
        int total = left.stream().mapToInt(StructureSet.StructureSelectionEntry::weight).sum();
        while (!left.isEmpty()) {
            int index = 0;
            if (set.structures().size() > 1) for (int roll = random.nextInt(total); (roll -= left.get(index).weight()) >= 0; index++) {}
            StructureSet.StructureSelectionEntry entry = left.remove(index);
            total -= entry.weight();
            Holder<Structure> structure = entry.structure();
            StructureStart start = structure.value().generate(structure, world.level.dimension(), registries, world.generator, world.generator.getBiomeSource(), world.random,
                    server.getStructureManager(), world.seed, chunk, 0, world.level, biome -> structure.value().biomes().contains(biome));
            if (start.isValid()) return structure.getRegisteredName().contains(name) ? start : null;
        }
        return null;
    }

    /** Whether it comes out in one of the biomes without hoglins and without basalt or soul sand. */
    private static boolean isCalm(World nether, BlockPos portal) {
        for (int dx = -16; dx <= 16; dx += 16) {
            for (int dz = -16; dz <= 16; dz += 16) {
                var biome = nether.generator.getBiomeSource().getNoiseBiome(portal.getX() + dx >> 2, 12, portal.getZ() + dz >> 2, nether.random.sampler());
                if (!biome.is(Biomes.WARPED_FOREST) && !biome.is(Biomes.NETHER_WASTES)) return false;
            }
        }
        return true;
    }

    /** Whether a bastion stands near the straight way between these. */
    private boolean bastionClose(World nether, BlockPos from, BlockPos to) {
        StructureSet set = registries.lookupOrThrow(Registries.STRUCTURE_SET).getOrThrow(ResourceKey.create(Registries.STRUCTURE_SET, Identifier.withDefaultNamespace("nether_complexes"))).value();
        RandomSpreadStructurePlacement placement = (RandomSpreadStructurePlacement) set.placement();
        int spacing = placement.spacing();
        for (int rx = Math.floorDiv(-24, spacing); rx <= Math.floorDiv(24, spacing); rx++) {
            for (int rz = Math.floorDiv(-24, spacing); rz <= Math.floorDiv(24, spacing); rz++) {
                ChunkPos chunk = placement.getPotentialStructureChunk(nether.seed, rx * spacing, rz * spacing);
                if (!placement.isStructureChunk(nether.state, chunk.x(), chunk.z())) continue;
                StructureStart start = generate(nether, set, "bastion", chunk);
                if (start == null) continue;
                for (int i = 0; i <= 8; i++) {
                    double x = from.getX() + (to.getX() - from.getX()) * i / 8.0, z = from.getZ() + (to.getZ() - from.getZ()) * i / 8.0;
                    var box = start.getBoundingBox();
                    double dx = Math.max(0, Math.max(box.minX() - x, x - box.maxX())), dz = Math.max(0, Math.max(box.minZ() - z, z - box.maxZ()));
                    if (Math.hypot(dx, dz) < (i == 0 ? BASTION_FROM_PORTAL : BASTION_FROM_WAY)) return true;
                }
            }
        }
        return false;
    }

    /** The middle of the nearest part of one that is big enough, or null. */
    private BlockPos warpedForest(World nether, BlockPos from) {
        BlockPos best = null;
        for (int dx = -FOREST_RANGE; dx <= FOREST_RANGE; dx += 16) {
            for (int dz = -FOREST_RANGE; dz <= FOREST_RANGE; dz += 16) {
                BlockPos at = from.offset(dx, 0, dz);
                if (best != null && across(at, from) >= across(best, from)) continue;
                boolean whole = true;
                for (int i = 0; i < 5 && whole; i++) {
                    int x = at.getX() + (i == 1 ? 20 : i == 2 ? -20 : 0), z = at.getZ() + (i == 3 ? 20 : i == 4 ? -20 : 0);
                    whole = nether.generator.getBiomeSource().getNoiseBiome(x >> 2, 16, z >> 2, nether.random.sampler()).is(Biomes.WARPED_FOREST);
                }
                if (whole) best = at;
            }
        }
        return best;
    }

    private BlockPos portalRoom(World overworld, ChunkPos chunk) {
        for (Holder<StructureSet> set : overworld.state.possibleStructureSets()) {
            if (!(set.value().placement() instanceof ConcentricRingsStructurePlacement)) continue;
            StructureStart start = generate(overworld, set.value(), "stronghold", chunk);
            if (start == null) return null;
            for (StructurePiece piece : start.getPieces()) if (piece instanceof StrongholdPieces.PortalRoom) return piece.getBoundingBox().getCenter();
        }
        return null;
    }
}
