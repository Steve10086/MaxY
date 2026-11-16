package com.maxy.section.generation;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

public final class ColumnGenerationContext {
    private final long columnKey;
    private final Map<Long, Object> twoDimensionalData = new HashMap<>();
    private final Map<Long, Object> secondaryData = new HashMap<>();
    private final ColumnFeaturePlanState featurePlan = new ColumnFeaturePlanState();

    public ColumnGenerationContext(long columnKey) {
        this.columnKey = columnKey;
    }

    public long columnKey() {
        return this.columnKey;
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

    public <T> T computeIfAbsent(long key, Supplier<T> supplier) {
        Object existing = this.twoDimensionalData.get(key);
        if (existing != null) {
            @SuppressWarnings("unchecked")
            T value = (T) existing;
            return value;
        }

        T value = supplier.get();
        if (value != null) {
            this.twoDimensionalData.put(key, value);
        }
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
