package com.maxy.section.generation;

import java.util.Objects;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Per-column generation metadata index. Entries are owned by the loaded-column lifecycle and are
 * removed with the column; the store does not expose a full-height section array.
 */
public final class ColumnMetadataStore {
    private final Long2ObjectOpenHashMap<ColumnMetadata> byColumn = new Long2ObjectOpenHashMap<>();

    public void put(ColumnMetadata metadata) {
        Objects.requireNonNull(metadata, "metadata");
        this.byColumn.put(metadata.columnKey(), metadata);
    }

    @Nullable
    public ColumnMetadata get(long columnKey) {
        return this.byColumn.get(columnKey);
    }

    public ColumnMetadata computeIfAbsent(long columnKey, Supplier<ColumnMetadata> supplier) {
        ColumnMetadata existing = this.byColumn.get(columnKey);
        if (existing != null) {
            return existing;
        }

        ColumnMetadata generated = Objects.requireNonNull(supplier.get(), "generated metadata");
        if (generated.columnKey() != columnKey) {
            throw new IllegalArgumentException(
                    "Column metadata key " + generated.columnKey() + " does not match " + columnKey);
        }
        this.byColumn.put(columnKey, generated);
        return generated;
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
    }
}
