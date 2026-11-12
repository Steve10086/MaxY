package com.maxy.section.generation;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import com.maxy.section.SectionAccess;

public final class DefaultSectionGenerationContext implements SectionGenerationContext {
    private final long sectionPos;
    private final SectionAccess access;
    private final ColumnGenerationContext column;
    private final Map<Long, Object> deferred = new HashMap<>();

    public DefaultSectionGenerationContext(
            long sectionPos,
            SectionAccess access,
            ColumnGenerationContext column) {
        this.sectionPos = sectionPos;
        this.access = access;
        this.column = Objects.requireNonNull(column, "column");
    }

    @Override
    public long sectionPos() {
        return this.sectionPos;
    }

    @Override
    public SectionAccess access() {
        return this.access;
    }

    @Override
    public ColumnGenerationContext column() {
        return this.column;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T deferred(long key, Supplier<T> supplier) {
        Object existing = this.deferred.get(key);
        if (existing != null) {
            return (T) existing;
        }

        T value = supplier.get();
        if (value != null) {
            this.deferred.put(key, value);
        }
        return value;
    }

    public int deferredEntryCount() {
        return this.deferred.size();
    }
}
