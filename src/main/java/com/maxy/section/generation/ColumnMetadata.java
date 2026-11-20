package com.maxy.section.generation;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

import javax.annotation.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Immutable column-scoped 2D metadata.
 *
 * <p>This is column data, not a section-time sampler. It owns the 16x16 surface heightmaps and
 * surface biomes produced when the column enters generation, and it contains no level, generator
 * or random-state references. Section stages may only read this snapshot; a missing snapshot is a
 * column-initialization failure, not something a section is allowed to recreate.</p>
 */
public final class ColumnMetadata {
    public static final int COLUMN_WIDTH = 16;
    public static final int SURFACE_VALUE_COUNT = COLUMN_WIDTH * COLUMN_WIDTH;

    private final long columnKey;
    private final int minSection;
    private final int maxSection;
    private final Map<Heightmap.Types, int[]> heights;
    /** Heightmaps of the blocks below each band top (see {@link HeightBand}); empty for ordinary worlds. */
    private final Map<Integer, Map<Heightmap.Types, int[]>> bandHeights;
    private final Holder<Biome>[] surfaceBiomes;
    @Nullable
    private final ColumnNoiseProfile noiseProfile;
    // ponytail: in memory only (not persisted); metadata loaded from disk makes section NOISE
    // evaluate its noise again, which is correct, just not deduplicated.
    @Nullable
    private final ColumnNoiseBlocks noiseBlocks;
    private final int minBlockX;
    private final int minBlockZ;

    /**
     * Test/fixture constructor. It supplies the primary {@link Heightmap.Types#WORLD_SURFACE_WG}
     * grid only; production metadata is created through {@link #generate(ServerLevel, ChunkPos,
     * ChunkGenerator, RandomState)}.
     */
    public ColumnMetadata(
            long columnKey,
            int minSection,
            int maxSection,
            int[] surfaceHeights,
            Holder<Biome>[] surfaceBiomes) {
        this(columnKey, minSection, maxSection, primaryHeights(surfaceHeights), surfaceBiomes);
    }

    public ColumnMetadata(
            long columnKey,
            int minSection,
            int maxSection,
            Map<Heightmap.Types, int[]> heights,
            Holder<Biome>[] surfaceBiomes) {
        this(columnKey, minSection, maxSection, heights, surfaceBiomes, null);
    }

    public ColumnMetadata(
            long columnKey,
            int minSection,
            int maxSection,
            Map<Heightmap.Types, int[]> heights,
            Holder<Biome>[] surfaceBiomes,
            @Nullable ColumnNoiseProfile noiseProfile) {
        this(columnKey, minSection, maxSection, heights, surfaceBiomes, noiseProfile, null);
    }

    public ColumnMetadata(
            long columnKey,
            int minSection,
            int maxSection,
            Map<Heightmap.Types, int[]> heights,
            Holder<Biome>[] surfaceBiomes,
            @Nullable ColumnNoiseProfile noiseProfile,
            @Nullable ColumnNoiseBlocks noiseBlocks) {
        this(columnKey, minSection, maxSection, heights, surfaceBiomes, noiseProfile, noiseBlocks, Map.of());
    }

    public ColumnMetadata(
            long columnKey,
            int minSection,
            int maxSection,
            Map<Heightmap.Types, int[]> heights,
            Holder<Biome>[] surfaceBiomes,
            @Nullable ColumnNoiseProfile noiseProfile,
            @Nullable ColumnNoiseBlocks noiseBlocks,
            Map<Integer, Map<Heightmap.Types, int[]>> bandHeights) {
        if (maxSection <= minSection) {
            throw new IllegalArgumentException("Column section range must not be empty");
        }
        if (surfaceBiomes.length != SURFACE_VALUE_COUNT) {
            throw new IllegalArgumentException("Column metadata requires a 16x16 biome grid");
        }
        for (Map.Entry<Heightmap.Types, int[]> entry : heights.entrySet()) {
            if (entry.getValue().length != SURFACE_VALUE_COUNT) {
                throw new IllegalArgumentException(
                        "Column heightmap " + entry.getKey() + " requires a 16x16 grid");
            }
        }
        if (!heights.containsKey(Heightmap.Types.WORLD_SURFACE_WG)) {
            throw new IllegalArgumentException("Column metadata requires WORLD_SURFACE_WG heights");
        }

        this.columnKey = columnKey;
        this.minSection = minSection;
        this.maxSection = maxSection;
        this.heights = new EnumMap<>(Heightmap.Types.class);
        for (Map.Entry<Heightmap.Types, int[]> entry : heights.entrySet()) {
            this.heights.put(entry.getKey(), entry.getValue().clone());
        }
        this.surfaceBiomes = surfaceBiomes.clone();
        this.noiseProfile = noiseProfile;
        this.noiseBlocks = noiseBlocks;
        this.bandHeights = Map.copyOf(bandHeights);
        this.minBlockX = ChunkPos.getX(columnKey) * COLUMN_WIDTH;
        this.minBlockZ = ChunkPos.getZ(columnKey) * COLUMN_WIDTH;
    }

    public static ColumnMetadata generate(ServerLevel level, ChunkPos columnPos) {
        Objects.requireNonNull(level, "level");
        return generate(
                level,
                columnPos,
                level.getChunkSource().getGenerator(),
                level.getChunkSource().randomState());
    }

    public static ColumnMetadata generate(
            ServerLevel level,
            ChunkPos columnPos,
            ChunkGenerator generator,
            RandomState randomState) {
        return generate(level, columnPos, generator, randomState, true);
    }

    /**
     * Test-fixture variant. It computes only the primary surface grid and aliases it for the other
     * heightmap types. Production always uses {@link #generate(ServerLevel, ChunkPos,
     * ChunkGenerator, RandomState)} so section stages never see a partially populated snapshot.
     */
    public static ColumnMetadata generateSurfaceOnly(ServerLevel level, ChunkPos columnPos) {
        Objects.requireNonNull(level, "level");
        return generate(
                level,
                columnPos,
                level.getChunkSource().getGenerator(),
                level.getChunkSource().randomState(),
                false);
    }

    public static ColumnMetadata generateSurfaceOnly(
            ServerLevel level,
            ChunkPos columnPos,
            ChunkGenerator generator,
            RandomState randomState) {
        return generate(level, columnPos, generator, randomState, false);
    }

    /** Production metadata with an explicit (region-scoped, off-thread) structure manager. */
    public static ColumnMetadata generate(
            ServerLevel level,
            ChunkPos columnPos,
            ChunkGenerator generator,
            RandomState randomState,
            net.minecraft.world.level.StructureManager structureManager) {
        return generate(level, columnPos, generator, randomState, true, structureManager);
    }

    private static ColumnMetadata generate(
            ServerLevel level,
            ChunkPos columnPos,
            ChunkGenerator generator,
            RandomState randomState,
            boolean allHeightmaps) {
        return generate(level, columnPos, generator, randomState, allHeightmaps, level.structureManager());
    }

    private static ColumnMetadata generate(
            ServerLevel level,
            ChunkPos columnPos,
            ChunkGenerator generator,
            RandomState randomState,
            boolean allHeightmaps,
            net.minecraft.world.level.StructureManager structureManager) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(columnPos, "columnPos");
        Objects.requireNonNull(generator, "generator");
        Objects.requireNonNull(randomState, "randomState");

        Map<Heightmap.Types, int[]> heights = new EnumMap<>(Heightmap.Types.class);
        ColumnNoiseProfile noiseProfile = null;
        ColumnNoiseBlocks noiseBlocks = null;
        Map<Integer, Map<Heightmap.Types, int[]>> bandHeights = Map.of();
        if (generator instanceof NoiseBasedChunkGenerator noiseGenerator) {
            // One shared noise pass yields every heightmap and the raw NOISE-stage profile used
            // by section SURFACE. It is also far cheaper than 256 getBaseHeight calls, so the
            // surface-only fixture variant uses it as well.
            ColumnHeightmapSampler.Result sampled =
                    ColumnHeightmapSampler.sample(level, columnPos, noiseGenerator, randomState, structureManager, allHeightmaps);
            heights.putAll(sampled.heights());
            noiseProfile = sampled.noiseProfile();
            noiseBlocks = sampled.blocks();
            bandHeights = sampled.bandHeights();
        } else {
            int[] surface = new int[SURFACE_VALUE_COUNT];
            for (int z = 0; z < COLUMN_WIDTH; z++) {
                for (int x = 0; x < COLUMN_WIDTH; x++) {
                    surface[z * COLUMN_WIDTH + x] = generator.getBaseHeight(
                            columnPos.getMinBlockX() + x,
                            columnPos.getMinBlockZ() + z,
                            Heightmap.Types.WORLD_SURFACE_WG,
                            level,
                            randomState);
                }
            }
            heights.put(Heightmap.Types.WORLD_SURFACE_WG, surface);

            if (allHeightmaps) {
                for (Heightmap.Types type : Heightmap.Types.values()) {
                    if (type == Heightmap.Types.WORLD_SURFACE_WG) {
                        continue;
                    }
                    int[] values = new int[SURFACE_VALUE_COUNT];
                    for (int z = 0; z < COLUMN_WIDTH; z++) {
                        for (int x = 0; x < COLUMN_WIDTH; x++) {
                            values[z * COLUMN_WIDTH + x] = generator.getBaseHeight(
                                    columnPos.getMinBlockX() + x,
                                    columnPos.getMinBlockZ() + z,
                                    type,
                                    level,
                                    randomState);
                        }
                    }
                    heights.put(type, values);
                }
            } else {
                for (Heightmap.Types type : Heightmap.Types.values()) {
                    heights.putIfAbsent(type, surface);
                }
            }
        }

        int[] surface = heights.get(Heightmap.Types.WORLD_SURFACE_WG);
        if (surface == null) {
            throw new IllegalStateException("Column sampler did not produce WORLD_SURFACE_WG");
        }

        @SuppressWarnings("unchecked")
        Holder<Biome>[] biomes = new Holder[SURFACE_VALUE_COUNT];
        for (int z = 0; z < COLUMN_WIDTH; z++) {
            for (int x = 0; x < COLUMN_WIDTH; x++) {
                int index = z * COLUMN_WIDTH + x;
                biomes[index] = generator.getBiomeSource().getNoiseBiome(
                        QuartPos.fromBlock(columnPos.getMinBlockX() + x),
                        QuartPos.fromBlock(surface[index]),
                        QuartPos.fromBlock(columnPos.getMinBlockZ() + z),
                        randomState.sampler());
            }
        }

        return new ColumnMetadata(
                columnPos.toLong(),
                level.getMinSection(),
                level.getMaxSection(),
                heights,
                biomes,
                noiseProfile,
                noiseBlocks,
                bandHeights);
    }

    public long columnKey() {
        return this.columnKey;
    }

    public int minSection() {
        return this.minSection;
    }

    public int maxSection() {
        return this.maxSection;
    }

    public int minBlockX() {
        return this.minBlockX;
    }

    public int minBlockZ() {
        return this.minBlockZ;
    }

    public int surfaceHeight(int localX, int localZ) {
        return this.height(Heightmap.Types.WORLD_SURFACE_WG, localX, localZ);
    }

    public int height(Heightmap.Types type, int localX, int localZ) {
        Integer band = HeightBand.current();
        Map<Heightmap.Types, int[]> source = band == null ? this.heights : this.bandHeights.getOrDefault(band, this.heights);
        int[] values = source.get(Objects.requireNonNull(type, "type"));
        if (values == null) {
            throw new ColumnMetadataUnavailableException(
                    this.columnKey, "missing heightmap " + type);
        }
        return values[index(localX, localZ)];
    }

    /**
     * Resolves a heightmap query in world coordinates. The column must own the requested block
     * column; callers that need a neighbour must resolve that neighbour's metadata separately.
     */
    public int heightAtWorld(Heightmap.Types type, int worldX, int worldZ) {
        int localX = worldX - this.minBlockX;
        int localZ = worldZ - this.minBlockZ;
        if (localX < 0 || localX >= COLUMN_WIDTH || localZ < 0 || localZ >= COLUMN_WIDTH) {
            throw new ColumnMetadataUnavailableException(
                    this.columnKey, "block column (" + worldX + ", " + worldZ + ") is outside this column");
        }
        return this.height(type, localX, localZ);
    }

    @Nullable
    public Holder<Biome> surfaceBiome(int localX, int localZ) {
        return this.surfaceBiomes[index(localX, localZ)];
    }

    public int[] surfaceHeights() {
        return this.heights.get(Heightmap.Types.WORLD_SURFACE_WG).clone();
    }

    public Holder<Biome>[] surfaceBiomes() {
        return this.surfaceBiomes.clone();
    }

    /**
     * Raw {@code NOISE}-stage column profile, or {@code null} for non-noise generators and for
     * records persisted before the profile existed.
     */
    @Nullable
    public ColumnNoiseProfile noiseProfile() {
        return this.noiseProfile;
    }

    /** Exact NOISE-stage blocks for section NOISE to decode, or null (see {@link ColumnNoiseBlocks}). */
    @Nullable
    public ColumnNoiseBlocks noiseBlocks() {
        return this.noiseBlocks;
    }

    public Map<Integer, Map<Heightmap.Types, int[]>> bandHeights() {
        return this.bandHeights;
    }

    public int surfaceValueCount() {
        return SURFACE_VALUE_COUNT * 2;
    }

    private static Map<Heightmap.Types, int[]> primaryHeights(int[] surfaceHeights) {
        if (surfaceHeights.length != SURFACE_VALUE_COUNT) {
            throw new IllegalArgumentException("Column metadata requires a 16x16 height grid");
        }
        Map<Heightmap.Types, int[]> heights = new EnumMap<>(Heightmap.Types.class);
        heights.put(Heightmap.Types.WORLD_SURFACE_WG, surfaceHeights.clone());
        return heights;
    }

    private static int index(int localX, int localZ) {
        if (localX < 0 || localX >= COLUMN_WIDTH || localZ < 0 || localZ >= COLUMN_WIDTH) {
            throw new IndexOutOfBoundsException("Local column coordinate must be 0..15");
        }
        return localZ * COLUMN_WIDTH + localX;
    }
}
