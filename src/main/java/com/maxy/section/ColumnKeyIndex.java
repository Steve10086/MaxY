package com.maxy.section;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * The section keys a level's per-section maps hold, grouped by their column. When a column unloads, its entries are
 * found here and removed, instead of probing every section Y of the dimension: the work follows what the column
 * held, not the dimension's height. A key may stay in the index after its entry is removed from its map (a stale key is
 * only a no-op removal later), so a call site adds a key whenever it creates an entry; a long-lived column that sheds
 * entries before it unloads (section eviction) removes the key too, or the index grows with what the column has held.
 * Not thread-safe: the owner's own lock or thread covers it.
 */
public final class ColumnKeyIndex {
    private final Long2ObjectOpenHashMap<LongOpenHashSet> byColumn = new Long2ObjectOpenHashMap<>();

    /** Records that a map holds (or held) an entry for {@code sectionKey} ({@link net.minecraft.core.SectionPos#asLong}). */
    public void add(long sectionKey) {
        this.byColumn.computeIfAbsent(SectionPosKey.chunkKey(sectionKey), ignored -> new LongOpenHashSet()).add(sectionKey);
    }

    /** Forgets one key (its maps no longer hold an entry for it), and the column's set when it empties. */
    public void remove(long sectionKey) {
        long chunkKey = SectionPosKey.chunkKey(sectionKey);
        LongOpenHashSet keys = this.byColumn.get(chunkKey);
        if (keys != null && keys.remove(sectionKey) && keys.isEmpty()) {
            this.byColumn.remove(chunkKey);
        }
    }

    /** Takes the keys recorded for a column out of the index; the caller removes each from its maps. */
    public LongOpenHashSet drain(long chunkKey) {
        LongOpenHashSet keys = this.byColumn.remove(chunkKey);
        return keys == null ? EMPTY : keys;
    }

    /** The keys recorded for a column, left in the index. */
    public LongOpenHashSet peek(long chunkKey) {
        LongOpenHashSet keys = this.byColumn.get(chunkKey);
        return keys == null ? EMPTY : keys;
    }

    public void clear() {
        this.byColumn.clear();
    }

    private static final LongOpenHashSet EMPTY = new LongOpenHashSet(0);
}
