package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * In-memory view of persisted column metadata. Entries are loaded by the column lifecycle and
 * dropped when the column unloads; the persisted file is never deleted by an unload.
 */
public final class ColumnMetadataStore {
    private final Long2ObjectOpenHashMap<ColumnMetadata> byColumn = new Long2ObjectOpenHashMap<>();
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

    public synchronized void put(ColumnMetadata metadata) {
        Objects.requireNonNull(metadata, "metadata");
        this.byColumn.put(metadata.columnKey(), metadata);
    }

    @Nullable
    public synchronized ColumnMetadata get(long columnKey) {
        return this.byColumn.get(columnKey);
    }

    /**
     * Reads the persisted metadata for this column into the memory store. It never generates
     * metadata; a column with no persisted record remains absent and its consumers fail closed.
     */
    @Nullable
    public synchronized ColumnMetadata load(long columnKey) {
        ColumnMetadata existing = this.byColumn.get(columnKey);
        if (existing != null) {
            return existing;
        }
        if (this.storage == null) {
            return null;
        }
        return this.storage.load(columnKey).map(metadata -> {
            this.byColumn.put(columnKey, metadata);
            return metadata;
        }).orElse(null);
    }

    /**
     * Persists metadata and installs it in memory. Returns false when persistence is unavailable or
     * fails; callers must treat that as a column initialization failure.
     */
    public synchronized boolean save(ColumnMetadata metadata) {
        Objects.requireNonNull(metadata, "metadata");
        if (this.storage != null && !this.storage.save(metadata)) {
            return false;
        }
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
        synchronized (this) {
            this.byColumn.put(metadata.columnKey(), metadata);
        }
        ColumnMetadataStorage storage = this.storage;
        if (storage != null) {
            net.minecraft.Util.ioPool().execute(() -> storage.save(metadata));
        }
    }

    @Nullable
    public synchronized ColumnMetadata remove(long columnKey) {
        return this.byColumn.remove(columnKey);
    }

    public synchronized boolean contains(long columnKey) {
        return this.byColumn.containsKey(columnKey);
    }

    public synchronized int size() {
        return this.byColumn.size();
    }

    public synchronized void clear() {
        this.byColumn.clear();
    }
}
