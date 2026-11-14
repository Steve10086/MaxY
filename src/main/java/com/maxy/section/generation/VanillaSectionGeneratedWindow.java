package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;

import com.maxy.section.SectionStatus;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Bounded per-level window of generated section terrain that is not yet materialized as part of a
 * loaded {@code LevelChunk}.
 *
 * <p>Entries are keyed by {@link SectionPos#asLong()} and carry the generated
 * {@link LevelChunkSection} plus the highest {@link SectionStatus} it has completed. They are
 * deliberately separate from {@code SectionStore}/{@code SectionMap}: publishing or reading a
 * window entry never creates a holder, marks a section FULL, materializes chunk state, or queues
 * network traffic.</p>
 *
 * <p>The window is bounded by entry count. Publishing evicts the oldest unpinned entries; when the
 * window is full of pinned entries the publication is rejected and counted. A pin protects an
 * entry from eviction and from column discard while a feature dependency is being read; releasing
 * the last pin removes an entry that was discarded meanwhile.</p>
 */
public final class VanillaSectionGeneratedWindow {
    public static final int DEFAULT_CAPACITY = 4096;

    private final int capacity;
    private final Long2ObjectLinkedOpenHashMap<Entry> sections = new Long2ObjectLinkedOpenHashMap<>();
    private long published;
    private long replaced;
    private long evicted;
    private long rejected;
    private long discarded;
    private long retained;
    private long released;

    public VanillaSectionGeneratedWindow() {
        this(DEFAULT_CAPACITY);
    }

    public VanillaSectionGeneratedWindow(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Generated-section window capacity must be positive");
        }
        this.capacity = capacity;
    }

    /**
     * Publishes generated terrain for a section, or replaces an existing entry in place.
     *
     * @return {@code true} when the entry was stored, {@code false} when the bounded window is
     *         full of pinned entries and the publication was rejected
     * @throws IllegalArgumentException when asked to store a FULL section
     */
    public synchronized boolean publish(
            SectionPos sectionPos,
            LevelChunkSection section,
            SectionStatus status) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        Objects.requireNonNull(section, "section");
        Objects.requireNonNull(status, "status");
        if (status == SectionStatus.FULL) {
            throw new IllegalArgumentException("Generated sections must not be published as FULL");
        }

        long key = sectionPos.asLong();
        Entry existing = this.sections.get(key);
        if (existing != null) {
            existing.section = section;
            existing.status = status;
            this.replaced++;
            return true;
        }

        this.evictOldestUnpinned();
        if (this.sections.size() >= this.capacity) {
            this.rejected++;
            return false;
        }

        this.sections.put(key, new Entry(section, status));
        this.published++;
        return true;
    }

    /**
     * Returns the generated section only when its status is at or after {@code requiredStatus}.
     * A section below the required status is treated as unavailable.
     */
    @Nullable
    public synchronized LevelChunkSection getSection(SectionPos sectionPos, SectionStatus requiredStatus) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        Objects.requireNonNull(requiredStatus, "requiredStatus");
        Entry entry = this.sections.get(sectionPos.asLong());
        return entry != null && entry.status.isOrAfter(requiredStatus) ? entry.section : null;
    }

    public synchronized boolean containsAtLeast(SectionPos sectionPos, SectionStatus requiredStatus) {
        return this.getSection(sectionPos, requiredStatus) != null;
    }

    @Nullable
    public synchronized SectionStatus status(SectionPos sectionPos) {
        Entry entry = this.sections.get(Objects.requireNonNull(sectionPos, "sectionPos").asLong());
        return entry == null ? null : entry.status;
    }

    /**
     * Pins an existing entry so eviction and column discard keep it available. Each successful
     * retain must be paired with a {@link #release(SectionPos)}.
     */
    public synchronized boolean retain(SectionPos sectionPos) {
        Entry entry = this.sections.get(Objects.requireNonNull(sectionPos, "sectionPos").asLong());
        if (entry == null) {
            return false;
        }
        entry.pins++;
        this.retained++;
        return true;
    }

    /**
     * Releases one pin. Releasing the last pin of an entry that was discarded while pinned removes
     * the entry.
     */
    public synchronized boolean release(SectionPos sectionPos) {
        long key = Objects.requireNonNull(sectionPos, "sectionPos").asLong();
        Entry entry = this.sections.get(key);
        if (entry == null || entry.pins <= 0) {
            return false;
        }

        entry.pins--;
        this.released++;
        if (entry.pins == 0 && entry.discardPending) {
            this.sections.remove(key);
            this.discarded++;
        }
        return true;
    }

    /**
     * Discards one entry. Pinned entries are marked for removal and disappear when their last pin
     * is released.
     *
     * @return the number of entries removed immediately
     */
    public synchronized int discard(SectionPos sectionPos) {
        long key = Objects.requireNonNull(sectionPos, "sectionPos").asLong();
        Entry entry = this.sections.get(key);
        if (entry == null) {
            return 0;
        }
        if (entry.pins == 0) {
            this.sections.remove(key);
            this.discarded++;
            return 1;
        }

        entry.discardPending = true;
        return 0;
    }

    /**
     * Discards every entry of a column that is not pinned. Pinned entries are marked for removal
     * and disappear when their last pin is released.
     *
     * @return the number of entries removed immediately
     */
    public synchronized int discardColumn(ChunkPos chunkPos) {
        long columnKey = Objects.requireNonNull(chunkPos, "chunkPos").toLong();
        int removed = 0;
        LongIterator iterator = this.sections.keySet().iterator();
        while (iterator.hasNext()) {
            long key = iterator.nextLong();
            if (ChunkPos.asLong(SectionPos.x(key), SectionPos.z(key)) != columnKey) {
                continue;
            }

            Entry entry = this.sections.get(key);
            if (entry.pins == 0) {
                iterator.remove();
                this.discarded++;
                removed++;
            } else {
                entry.discardPending = true;
            }
        }
        return removed;
    }

    /**
     * Discards every entry of a column whose completed status is before {@code threshold}.
     * Pinned entries are marked for removal and disappear when their last pin is released.
     *
     * <p>This walks the generated window, not the level height. Unloaded sections are not
     * represented here, so there is no reason to iterate {@code minSection..maxSection}.</p>
     *
     * @return the number of entries removed immediately
     */
    public synchronized int discardColumnBefore(ChunkPos chunkPos, SectionStatus threshold) {
        Objects.requireNonNull(chunkPos, "chunkPos");
        Objects.requireNonNull(threshold, "threshold");
        long columnKey = chunkPos.toLong();
        int removed = 0;
        LongIterator iterator = this.sections.keySet().iterator();
        while (iterator.hasNext()) {
            long key = iterator.nextLong();
            if (ChunkPos.asLong(SectionPos.x(key), SectionPos.z(key)) != columnKey) {
                continue;
            }

            Entry entry = this.sections.get(key);
            if (!entry.status.isBefore(threshold)) {
                continue;
            }

            if (entry.pins == 0) {
                iterator.remove();
                this.discarded++;
                removed++;
            } else {
                entry.discardPending = true;
            }
        }
        return removed;
    }

    /**
     * Clears the window for a level unload/shutdown. Pins do not survive a level clear.
     */
    public synchronized void clear() {
        this.sections.clear();
        this.published = 0L;
        this.replaced = 0L;
        this.evicted = 0L;
        this.rejected = 0L;
        this.discarded = 0L;
        this.retained = 0L;
        this.released = 0L;
    }

    public synchronized int size() {
        return this.sections.size();
    }

    public synchronized boolean isEmpty() {
        return this.sections.isEmpty();
    }

    public int capacity() {
        return this.capacity;
    }

    public synchronized int pinnedEntryCount() {
        int pinned = 0;
        for (Entry entry : this.sections.values()) {
            if (entry.pins > 0) {
                pinned++;
            }
        }
        return pinned;
    }

    public synchronized int discardPendingCount() {
        int pending = 0;
        for (Entry entry : this.sections.values()) {
            if (entry.discardPending) {
                pending++;
            }
        }
        return pending;
    }

    public synchronized Metrics metrics() {
        return new Metrics(
                this.sections.size(),
                this.capacity,
                this.pinnedEntryCount(),
                this.discardPendingCount(),
                this.published,
                this.replaced,
                this.evicted,
                this.rejected,
                this.discarded,
                this.retained,
                this.released);
    }

    private void evictOldestUnpinned() {
        if (this.sections.size() < this.capacity) {
            return;
        }

        LongIterator iterator = this.sections.keySet().iterator();
        while (iterator.hasNext() && this.sections.size() >= this.capacity) {
            long key = iterator.nextLong();
            Entry entry = this.sections.get(key);
            if (entry != null && entry.pins == 0) {
                iterator.remove();
                this.evicted++;
            }
        }
    }

    public record Metrics(
            int count,
            int capacity,
            int pinnedEntries,
            int discardPendingEntries,
            long published,
            long replaced,
            long evicted,
            long rejected,
            long discarded,
            long retained,
            long released) {
    }

    private static final class Entry {
        private LevelChunkSection section;
        private SectionStatus status;
        private int pins;
        private boolean discardPending;

        private Entry(LevelChunkSection section, SectionStatus status) {
            this.section = section;
            this.status = status;
        }
    }
}
