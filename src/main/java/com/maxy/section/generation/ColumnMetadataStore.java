package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;


/**
 * In-memory view of persisted column metadata. Entries are loaded by the column lifecycle and
 * dropped when the column unloads; the persisted file is never deleted by an unload. Lock-free:
 * every worker reads it for heightmaps, and a store-wide monitor held across file reads and
 * writes stalled them all.
 */
public final class ColumnMetadataStore {
    private final java.util.concurrent.ConcurrentHashMap<Long, ColumnMetadata> byColumn = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<Long> prefetching = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<Long> knownMissing = java.util.concurrent.ConcurrentHashMap.newKeySet();
    @Nullable
    private final ColumnMetadataStorage storage;

    public ColumnMetadataStore() {
        this(null);
    }

    public ColumnMetadataStore(@Nullable ColumnMetadataStorage storage) {
        this.storage = storage;
    }

    @Nullable
    public ColumnMetadataStorage storage() {
        return this.storage;
    }

    public void put(ColumnMetadata metadata) {
        Objects.requireNonNull(metadata, "metadata");
        this.knownMissing.remove(metadata.columnKey());
        this.byColumn.put(metadata.columnKey(), metadata);
    }

    @Nullable
    public ColumnMetadata get(long columnKey) {
        return this.byColumn.get(columnKey);
    }

    /**
     * Reads the persisted metadata for this column into the memory store. It never generates
     * metadata; a column with no persisted record remains absent and its consumers fail closed.
     */
    @Nullable
    public ColumnMetadata load(long columnKey) {
        ColumnMetadata existing = this.byColumn.get(columnKey);
        if (existing != null || this.storage == null) {
            return existing;
        }
        // Read outside any lock; a racing load of the same column keeps the first one installed.
        return this.storage.load(columnKey)
                .map(metadata -> {
                    ColumnMetadata raced = this.byColumn.putIfAbsent(columnKey, metadata);
                    return raced != null ? raced : metadata;
                })
                .orElse(null);
    }

    /**
     * If {@code columnKey} may exist on disk and is not in memory or known missing, starts an
     * asynchronous read on {@code Util.backgroundExecutor()} and returns {@code true}. Returns
     * {@code false} when the caller can proceed immediately (already in memory, no storage, or
     * definitely absent on disk).
     */
    public boolean prefetchAsync(long columnKey, Runnable onComplete) {
        if (this.byColumn.containsKey(columnKey) || this.knownMissing.contains(columnKey)) {
            return false;
        }
        ColumnMetadataStorage currentStorage = this.storage;
        if (currentStorage == null || !currentStorage.mayExistOnDisk(columnKey)) {
            return false;
        }
        if (this.prefetching.add(columnKey)) {
            net.minecraft.Util.backgroundExecutor().execute(() -> {
                try {
                    ColumnMetadata loaded = this.load(columnKey);
                    if (loaded == null) {
                        this.knownMissing.add(columnKey);
                    }
                } finally {
                    this.prefetching.remove(columnKey);
                    onComplete.run();
                }
            });
        }
        return true;
    }

    /**
     * Persists metadata and installs it in memory. Returns false when persistence is unavailable or
     * fails; callers must treat that as a column initialization failure.
     */
    public boolean save(ColumnMetadata metadata) {
        Objects.requireNonNull(metadata, "metadata");
        if (this.storage != null && !this.storage.save(metadata)) {
            return false;
        }
        this.knownMissing.remove(metadata.columnKey());
        this.byColumn.put(metadata.columnKey(), metadata);
        return true;
    }

    /**
     * Installs metadata in memory now and writes it on vanilla's IO pool, like vanilla saves
     * chunks off the generation path. Column generation used to write one compressed file per
     * column synchronously, which serialized column loading at ~16 columns/s. A lost write is
     * harmless: missing metadata is regenerated, deterministically, when the column loads again.
     */
    public void saveAsync(ColumnMetadata metadata) {
        Objects.requireNonNull(metadata, "metadata");
        this.knownMissing.remove(metadata.columnKey());
        this.byColumn.put(metadata.columnKey(), metadata);
        ColumnMetadataStorage storage = this.storage;
        if (storage != null) {
            net.minecraft.Util.ioPool().execute(() -> storage.save(metadata));
        }
    }

    @Nullable
    public ColumnMetadata remove(long columnKey) {
        return this.byColumn.remove(columnKey);
    }

    public boolean contains(long columnKey) {
        return this.byColumn.containsKey(columnKey);
    }

    public int size() {
        return this.byColumn.size();
    }

    public void clear() {
        this.byColumn.clear();
        this.prefetching.clear();
        this.knownMissing.clear();
    }
}
