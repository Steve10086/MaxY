package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;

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
    @Nullable
    private final ColumnStore column;
    private final ColumnMetadata metadata;
    private final ColumnGenerationContext cache;

    /**
     * Creates a generation context for a column that may not have a loaded {@link ColumnStore}.
     * The metadata is the authority; the live column is only an optional compatibility handle.
     */
    public VanillaColumnGenerationContext(long columnKey, ColumnMetadata metadata) {
        this(columnKey, metadata, key -> {
            throw new ColumnMetadataUnavailableException(key, "generation context has no metadata provider");
        });
    }

    public VanillaColumnGenerationContext(
            long columnKey, ColumnMetadata metadata, ColumnMetadataProvider metadataProvider) {
        this.column = null;
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        if (metadata.columnKey() != columnKey) {
            throw new IllegalArgumentException(
                    "Column metadata key " + metadata.columnKey() + " does not match " + columnKey);
        }
        this.cache = new ColumnGenerationContext(columnKey, metadata, metadataProvider);
    }

    public VanillaColumnGenerationContext(ColumnStore column, ColumnMetadata metadata) {
        this(column, metadata, key -> {
            throw new ColumnMetadataUnavailableException(key, "generation context has no metadata provider");
        });
    }

    public VanillaColumnGenerationContext(
            ColumnStore column, ColumnMetadata metadata, ColumnMetadataProvider metadataProvider) {
        this.column = Objects.requireNonNull(column, "column");
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        if (metadata.columnKey() != column.chunkKey()) {
            throw new IllegalArgumentException(
                    "Column metadata key " + metadata.columnKey()
                            + " does not match column " + column.chunkKey());
        }
        this.cache = new ColumnGenerationContext(column.chunkKey(), metadata, metadataProvider);
    }

    @Nullable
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
