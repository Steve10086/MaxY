package com.maxy.section.contract;

import java.util.Objects;

import it.unimi.dsi.fastutil.longs.LongConsumer;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongPredicate;
import it.unimi.dsi.fastutil.longs.LongSet;

/**
 * An immutable set of section positions that are known to be loaded.
 *
 * <p>This type deliberately exposes no column-wide surface: there is no
 * {@code getSectionsCount()}, no {@code getSections()} and no min/max range. Column-level code
 * must iterate {@link #forEach(LongConsumer)}; iterating a full column is not expressible through
 * this API.</p>
 */
public final class LoadedSectionSet {
    private final LongOpenHashSet positions;

    private LoadedSectionSet(LongOpenHashSet positions) {
        this.positions = positions;
    }

    public static LoadedSectionSet empty() {
        return new LoadedSectionSet(new LongOpenHashSet());
    }

    public static LoadedSectionSet of(LongSet source) {
        Objects.requireNonNull(source, "source");
        return new LoadedSectionSet(new LongOpenHashSet(source));
    }

    public static LoadedSectionSet of(long... positions) {
        Objects.requireNonNull(positions, "positions");
        return new LoadedSectionSet(new LongOpenHashSet(positions));
    }

    public static Builder builder() {
        return new Builder();
    }

    public int size() {
        return this.positions.size();
    }

    public boolean isEmpty() {
        return this.positions.isEmpty();
    }

    public boolean contains(long sectionPos) {
        return this.positions.contains(sectionPos);
    }

    public void forEach(LongConsumer action) {
        Objects.requireNonNull(action, "action");
        LongIterator iterator = this.positions.iterator();
        while (iterator.hasNext()) {
            action.accept(iterator.nextLong());
        }
    }

    public LoadedSectionSet filter(LongPredicate predicate) {
        Objects.requireNonNull(predicate, "predicate");
        LongOpenHashSet filtered = new LongOpenHashSet();
        LongIterator iterator = this.positions.iterator();
        while (iterator.hasNext()) {
            long pos = iterator.nextLong();
            if (predicate.test(pos)) {
                filtered.add(pos);
            }
        }

        return new LoadedSectionSet(filtered);
    }

    /**
     * Fails fast instead of silently reading an unloaded section. This is the runtime half of the
     * code-level column contract: callers may only ask for positions present in this set.
     */
    public void requireLoaded(long sectionPos, String operation) {
        if (!this.contains(sectionPos)) {
            throw SectionContractViolationException.unloadedSection(operation, sectionPos);
        }
    }

    public static final class Builder {
        private final LongOpenHashSet positions = new LongOpenHashSet();

        private Builder() {
        }

        public Builder add(long sectionPos) {
            this.positions.add(sectionPos);
            return this;
        }

        public Builder addAll(LongSet source) {
            Objects.requireNonNull(source, "source");
            this.positions.addAll(source);
            return this;
        }

        public LoadedSectionSet build() {
            return new LoadedSectionSet(new LongOpenHashSet(this.positions));
        }
    }
}
