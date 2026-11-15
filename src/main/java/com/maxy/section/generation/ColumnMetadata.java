package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Immutable column-scoped 2D metadata.
 *
 * <p>This is the P3 column contract for the data that is safe to snapshot per column: 16x16
 * surface heights and surface biomes. It deliberately contains no section array, no block
 * storage, no structure starts/references and no live {@code LevelChunk}. 3D data (noise, carvers,
 * features, caves) stays in sparse section storage and is never copied here.</p>
 *
 * <p>The metadata is produced from the existing generator's base-height and biome source, not
 * from a live column's section array. That keeps a fresh, not-yet-materialized column usable
 * without a column fallback.</p>
 */
public final class ColumnMetadata {
    public static final int COLUMN_WIDTH = 16;
    public static final int SURFACE_VALUE_COUNT = COLUMN_WIDTH * COLUMN_WIDTH;

    private final long columnKey;
    private final int minSection;
    private final int maxSection;
    private final int[] surfaceHeights;
    private final Holder<Biome>[] surfaceBiomes;

    public ColumnMetadata(
            long columnKey,
            int minSection,
            int maxSection,
            int[] surfaceHeights,
            Holder<Biome>[] surfaceBiomes) {
        if (maxSection <= minSection) {
            throw new IllegalArgumentException("Column section range must not be empty");
        }
        if (surfaceHeights.length != SURFACE_VALUE_COUNT || surfaceBiomes.length != SURFACE_VALUE_COUNT) {
            throw new IllegalArgumentException("Column metadata requires a 16x16 height and biome grid");
        }

        this.columnKey = columnKey;
        this.minSection = minSection;
        this.maxSection = maxSection;
        this.surfaceHeights = surfaceHeights.clone();
        this.surfaceBiomes = surfaceBiomes.clone();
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
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(columnPos, "columnPos");
        Objects.requireNonNull(generator, "generator");
        Objects.requireNonNull(randomState, "randomState");
        int[] heights = new int[SURFACE_VALUE_COUNT];
        @SuppressWarnings("unchecked")
        Holder<Biome>[] biomes = new Holder[SURFACE_VALUE_COUNT];
        int minBlockX = columnPos.getMinBlockX();
        int minBlockZ = columnPos.getMinBlockZ();

        for (int z = 0; z < COLUMN_WIDTH; z++) {
            for (int x = 0; x < COLUMN_WIDTH; x++) {
                int index = index(x, z);
                int blockX = minBlockX + x;
                int blockZ = minBlockZ + z;
                int height = generator.getBaseHeight(
                        blockX,
                        blockZ,
                        Heightmap.Types.WORLD_SURFACE_WG,
                        level,
                        randomState);
                heights[index] = height;
                biomes[index] = generator.getBiomeSource().getNoiseBiome(
                        QuartPos.fromBlock(blockX),
                        QuartPos.fromBlock(height),
                        QuartPos.fromBlock(blockZ),
                        randomState.sampler());
            }
        }

        return new ColumnMetadata(
                columnPos.toLong(),
                level.getMinSection(),
                level.getMaxSection(),
                heights,
                biomes);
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

    public int surfaceHeight(int localX, int localZ) {
        return this.surfaceHeights[index(localX, localZ)];
    }

    @Nullable
    public Holder<Biome> surfaceBiome(int localX, int localZ) {
        return this.surfaceBiomes[index(localX, localZ)];
    }

    public int surfaceValueCount() {
        return this.surfaceHeights.length + this.surfaceBiomes.length;
    }

    private static int index(int localX, int localZ) {
        if (localX < 0 || localX >= COLUMN_WIDTH || localZ < 0 || localZ >= COLUMN_WIDTH) {
            throw new IndexOutOfBoundsException("Local column coordinate must be 0..15");
        }
        return localZ * COLUMN_WIDTH + localX;
    }
}
