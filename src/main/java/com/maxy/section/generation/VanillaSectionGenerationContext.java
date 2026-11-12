package com.maxy.section.generation;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import com.maxy.section.SectionAccess;

public final class VanillaSectionGenerationContext implements SectionGenerationContext {
    private final VanillaSectionGenerationSession session;
    private final SectionStep step;
    private final Map<Long, Object> deferred = new HashMap<>();

    public VanillaSectionGenerationContext(VanillaSectionGenerationSession session, SectionStep step) {
        this.session = Objects.requireNonNull(session, "session");
        this.step = Objects.requireNonNull(step, "step");
    }

    public VanillaSectionGenerationSession session() {
        return this.session;
    }

    public SectionStep step() {
        return this.step;
    }

    @Override
    public long sectionPos() {
        return this.session.sectionPos();
    }

    @Override
    public SectionAccess access() {
        return this.session.access();
    }

    @Override
    public ColumnGenerationContext column() {
        return this.session.column();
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
