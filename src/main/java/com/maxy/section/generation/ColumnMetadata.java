package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;

import com.maxy.section.store.ColumnStore;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Immutable column-scoped 2D metadata.
 *
 * <p>This is the P3 column contract for the data that is safe to snapshot per column: 16x16
 * surface heights and surface biomes. It deliberately contains no section array, no block
 * storage, no structure starts/references and no live {@code LevelChunk}. 3D data (noise, carvers,
 * features, caves) stays in sparse section storage and is never copied here.</p>
 *
 * <p>The runtime creates the snapshot lazily on the first generation read for a loaded column.
 * Fresh-world column-stage generation and structure metadata are P3-A1 work; a missing snapshot
 * must not fall back to a whole-column block scan.</p>
 */
public final class ColumnMetadata {
    public static final int COLUMN_WIDTH = 16;
    public static final int SURFACE_VALUE_COUNT = COLUMN_WIDTH * COLUMN_WIDTH;

    private static final Heightmap.Types SURFACE_HEIGHT = Heightmap.Types.WORLD_SURFACE;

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

    public static ColumnMetadata capture(ColumnStore column) {
        Objects.requireNonNull(column, "column");
        int[] heights = new int[SURFACE_VALUE_COUNT];
        @SuppressWarnings("unchecked")
        Holder<Biome>[] biomes = new Holder[SURFACE_VALUE_COUNT];
        int minBlockX = column.getChunk().getPos().getMinBlockX();
        int minBlockZ = column.getChunk().getPos().getMinBlockZ();

        for (int z = 0; z < COLUMN_WIDTH; z++) {
            for (int x = 0; x < COLUMN_WIDTH; x++) {
                int index = index(x, z);
                int height = column.getHeight(SURFACE_HEIGHT, x, z);
                heights[index] = height;
                biomes[index] = column.getBiomeAt(minBlockX + x, height, minBlockZ + z);
            }
        }

        return new ColumnMetadata(
                column.chunkKey(),
                column.getMinSection(),
                column.getMaxSection(),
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
