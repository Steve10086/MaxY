package com.maxy.section.generation;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;

public final class ColumnGenerationContext {
    private final long columnKey;
    @Nullable
    private final ColumnMetadata metadata;
    @Nullable
    private final ColumnMetadataProvider metadataProvider;
    // Concurrent: section stages for one column may run on worker threads at the same time.
    private final Map<Long, Object> twoDimensionalData = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Long, Object> secondaryData = new java.util.concurrent.ConcurrentHashMap<>();
    private final ColumnFeaturePlanState featurePlan = new ColumnFeaturePlanState();

    public ColumnGenerationContext(long columnKey) {
        this(columnKey, null, null);
    }

    public ColumnGenerationContext(
            long columnKey,
            @Nullable ColumnMetadata metadata,
            @Nullable ColumnMetadataProvider metadataProvider) {
        this.columnKey = columnKey;
        this.metadata = metadata;
        this.metadataProvider = metadataProvider;
    }

    public long columnKey() {
        return this.columnKey;
    }

    @Nullable
    public ColumnMetadata metadata() {
        return this.metadata;
    }

    public ColumnFeaturePlanState featurePlan() {
        return this.featurePlan;
    }

    /**
     * Drops the cached column feature plan after a section rebuild. Two-dimensional metadata stays
     * valid; only the plan that depended on the replaced section content is invalidated.
     */
    public void resetFeaturePlan() {
        this.featurePlan.reset();
    }

    /**
     * Resolves a heightmap query from persisted column metadata. It never calls the generator and
     * never creates metadata; a missing column is a column-initialization failure.
     */
    public int height(Heightmap.Types type, int worldX, int worldZ) {
        Objects.requireNonNull(type, "type");
        int chunkX = SectionPos.blockToSectionCoord(worldX);
        int chunkZ = SectionPos.blockToSectionCoord(worldZ);
        long key = ChunkPos.asLong(chunkX, chunkZ);

        ColumnMetadata column = this.metadata;
        if (column == null || column.columnKey() != key) {
            if (this.metadataProvider == null) {
                throw new ColumnMetadataUnavailableException(
                        key, "generation context has no column metadata provider");
            }
            column = this.metadataProvider.get(key);
        }
        if (column == null) {
            throw new ColumnMetadataUnavailableException(
                    key, "no metadata for height query at (" + worldX + ", " + worldZ + ")");
        }
        return column.heightAtWorld(type, worldX, worldZ);
    }

    /**
     * Atomic per key: sections of one column run on parallel workers and must not all compute the
     * same column value (the decoration biome set samples ~14k biomes). The supplier must not touch
     * this context's own maps.
     */
    public <T> T computeIfAbsent(long key, Supplier<T> supplier) {
        Object existing = this.twoDimensionalData.get(key);
        if (existing == null) {
            // ConcurrentHashMap.computeIfAbsent: one thread computes, the others wait for it.
            existing = this.twoDimensionalData.computeIfAbsent(key, ignored -> supplier.get());
        }
        @SuppressWarnings("unchecked")
        T value = (T) existing;
        return value;
    }

    public <T> T computeSecondaryIfAbsent(long key, Supplier<T> supplier) {
        Object existing = this.secondaryData.get(key);
        if (existing != null) {
            @SuppressWarnings("unchecked")
            T value = (T) existing;
            return value;
        }

        T value = supplier.get();
        if (value != null) {
            this.secondaryData.put(key, value);
        }
        return value;
    }

    public int cachedEntryCount() {
        return this.twoDimensionalData.size();
    }

    public int secondaryCachedEntryCount() {
        return this.secondaryData.size();
    }
}
