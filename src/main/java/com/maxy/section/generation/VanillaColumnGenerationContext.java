package com.maxy.section.generation;

import java.util.Objects;

import com.maxy.section.SectionPosKey;
import com.maxy.section.store.ColumnStore;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

/**
 * Column-scoped generation reads. Surface heights and surface biomes come from the immutable
 * {@link ColumnMetadata} snapshot, not from live {@code LevelChunkSection} state. The runtime cache
 * only memoizes the values already present in that snapshot.
 */
public final class VanillaColumnGenerationContext {
    private final ColumnStore column;
    private final ColumnMetadata metadata;
    private final ColumnGenerationContext cache;

    public VanillaColumnGenerationContext(ColumnStore column) {
        this(column, ColumnMetadata.capture(column));
    }

    public VanillaColumnGenerationContext(ColumnStore column, ColumnMetadata metadata) {
        this.column = Objects.requireNonNull(column, "column");
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        if (metadata.columnKey() != column.chunkKey()) {
            throw new IllegalArgumentException(
                    "Column metadata key " + metadata.columnKey()
                            + " does not match column " + column.chunkKey());
        }
        this.cache = new ColumnGenerationContext(column.chunkKey());
    }

    public ColumnStore column() {
        return this.column;
    }

    public ColumnMetadata metadata() {
        return this.metadata;
    }

    public ColumnGenerationContext cache() {
        return this.cache;
    }

    public int surfaceHeight(int localX, int localZ) {
        long key = SectionPosKey.asLong(localX, 0, localZ);
        return this.cache.computeIfAbsent(
                key,
                () -> this.metadata.surfaceHeight(localX, localZ));
    }

    public Holder<Biome> surfaceBiome(int localX, int localZ) {
        long key = SectionPosKey.asLong(localX, -1, localZ);
        return this.cache.computeIfAbsent(
                key,
                () -> this.metadata.surfaceBiome(localX, localZ));
    }

    public int minSection() {
        return this.metadata.minSection();
    }

    public int maxSection() {
        return this.metadata.maxSection();
    }

    public int cachedEntryCount() {
        return this.cache.cachedEntryCount();
    }
}
