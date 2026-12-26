package com.maxy.section;

import java.util.BitSet;

import com.maxy.section.contract.LoadedSectionSet;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * Per-column index of sections that are known to the runtime.
 *
 * <p>{@code present} contains sections with any runtime state (generated, stored, or materialized).
 * {@code materialized} is the subset whose live {@code LevelChunkSection} is installed. The index
 * deliberately has no min/max range and no section-count accessor: callers can only iterate the
 * tracked positions or ask whether one position is present.</p>
 */
public final class ColumnSectionIndex {
    private final LongOpenHashSet present = new LongOpenHashSet();
    private final LongOpenHashSet materialized = new LongOpenHashSet();

    public void add(long sectionPos) {
        this.present.add(sectionPos);
    }

    public void markMaterialized(long sectionPos) {
        this.present.add(sectionPos);
        this.materialized.add(sectionPos);
    }

    public void clearMaterialized(long sectionPos) {
        this.materialized.remove(sectionPos);
    }

    public void remove(long sectionPos) {
        this.present.remove(sectionPos);
        this.materialized.remove(sectionPos);
    }

    public boolean contains(long sectionPos) {
        return this.present.contains(sectionPos);
    }

    public boolean isMaterialized(long sectionPos) {
        return this.materialized.contains(sectionPos);
    }

    public int presentSize() {
        return this.present.size();
    }

    public int materializedSize() {
        return this.materialized.size();
    }

    public boolean isEmpty() {
        return this.present.isEmpty();
    }

    public LoadedSectionSet presentSections() {
        return LoadedSectionSet.of(this.present);
    }

    public LoadedSectionSet materializedSections() {
        return LoadedSectionSet.of(this.materialized);
    }

    public void forEachPresent(LongConsumer consumer) {
        LongIterator iterator = this.present.iterator();
        while (iterator.hasNext()) {
            consumer.accept(iterator.nextLong());
        }
    }

    public boolean anyMaterialized(java.util.function.LongPredicate predicate) {
        LongIterator iterator = this.materialized.iterator();
        while (iterator.hasNext()) {
            if (predicate.test(iterator.nextLong())) {
                return true;
            }
        }
        return false;
    }

    public BitSet materializedIndexes(ChunkAccess chunk) {
        BitSet indexes = new BitSet();
        LongIterator iterator = this.materialized.iterator();
        while (iterator.hasNext()) {
            long pos = iterator.nextLong();
            int index = chunk.getSectionIndexFromSectionY(SectionPos.y(pos));
            if (index >= 0) {
                indexes.set(index);
            }
        }
        return indexes;
    }

    public void clear() {
        this.present.clear();
        this.materialized.clear();
    }

    @FunctionalInterface
    public interface LongConsumer {
        void accept(long value);
    }
}
