package com.maxy.section.generation;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import javax.annotation.Nullable;

import com.maxy.section.SectionStatus;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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
 *
 * <p>Reservations: the scheduler reserves every position an admitted request will publish before
 * the request creates any task. A position is <em>protected</em> while it is reserved, or present
 * and pinned; protected positions are never evicted. Admission keeps
 * {@code protectedSlots <= capacity}, so a reserved position always finds a slot (by evicting an
 * unprotected entry) and its publication cannot be rejected. Unreserved publications (tests,
 * direct runtime calls) only use capacity outside outstanding reservations.</p>
 */
public final class VanillaSectionGeneratedWindow {
    public static final int DEFAULT_CAPACITY = 4096;

    private final int capacity;
    private final Long2ObjectLinkedOpenHashMap<Entry> sections = new Long2ObjectLinkedOpenHashMap<>();
    /** Per-column index into {@link #sections} so column discard/snapshot queries run in O(sections-in-column). */
    private final Long2ObjectOpenHashMap<LongOpenHashSet> byColumn = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap reservations = new Long2IntOpenHashMap();
    private final Long2IntOpenHashMap demand = new Long2IntOpenHashMap();
    private long evictedDemanded;
    /** Positions that are reserved, or present and pinned. Maintained incrementally. */
    private int protectedSlots;
    /** Reserved positions with no entry yet: slots promised to future publications. */
    private int reservedAbsent;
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
            if (status == SectionStatus.CARVERS && existing.status.isAfter(SectionStatus.CARVERS)) {
                // A dependency regenerated this section's CARVERS state after it already reached
                // FEATURES: keep the features, only (re)store the CARVERS snapshot neighbours read.
                existing.carvers = section;
            } else {
                if (status.isAfter(SectionStatus.CARVERS)
                        && existing.status == SectionStatus.CARVERS
                        && existing.section != section) {
                    existing.carvers = existing.section;
                }
                existing.section = section;
                existing.status = status;
            }
            this.replaced++;
            return true;
        }

        boolean reserved = this.reservations.get(key) > 0;
        // An unreserved entry must leave room for every reserved position still to be published.
        int limit = reserved ? this.capacity : this.capacity - this.reservedAbsent;
        this.evictOldestUnprotected(limit);
        if (this.sections.size() >= limit) {
            this.rejected++;
            return false;
        }

        this.sections.put(key, new Entry(section, status));
        this.indexAdd(key);
        if (reserved) {
            this.reservedAbsent--;
        }
        this.published++;
        return true;
    }

    /**
     * Reserves window slots for every distinct position in {@code positions}, all or nothing.
     * A position costs a slot only when it is not already protected (reserved, or present and
     * pinned). Each successful call must be paired with {@link #unreserve(long[])}.
     *
     * @return {@code false} when the reservation would push protected slots over capacity
     */
    public synchronized boolean tryReserve(long[] positions) {
        Objects.requireNonNull(positions, "positions");
        LongOpenHashSet distinct = new LongOpenHashSet(positions);
        int cost = 0;
        for (long key : distinct) {
            if (!this.isProtected(key)) {
                cost++;
            }
        }
        if (this.protectedSlots + cost > this.capacity) {
            return false;
        }
        for (long key : distinct) {
            boolean before = this.isProtected(key);
            if (this.reservations.addTo(key, 1) == 0 && !this.sections.containsKey(key)) {
                this.reservedAbsent++;
            }
            // Eviction walks insertion order; a reused entry moves to the back so snapshots that
            // keep being needed are not the first ones evicted (otherwise this is a FIFO).
            if (this.sections.containsKey(key)) {
                this.sections.getAndMoveToLast(key);
            }
            this.adjustProtected(before, key);
        }
        return true;
    }

    /** Releases one reservation of every distinct position in {@code positions}. */
    public synchronized void unreserve(long[] positions) {
        Objects.requireNonNull(positions, "positions");
        for (long key : new LongOpenHashSet(positions)) {
            int count = this.reservations.get(key);
            if (count <= 0) {
                continue;
            }
            boolean before = this.isProtected(key);
            if (count == 1) {
                this.reservations.remove(key);
                if (!this.sections.containsKey(key)) {
                    this.reservedAbsent--;
                }
            } else {
                this.reservations.put(key, count - 1);
            }
            this.adjustProtected(before, key);
        }
    }

    /**
     * Diagnostics: entry counts by {@code status/protection} (R = reserved, P = pinned,
     * D = discard pending, - = unprotected), plus {@code absent/R} for reserved positions without
     * an entry. Reserved positions are added to {@code reservedOut}.
     */
    public synchronized java.util.Map<String, Integer> census(it.unimi.dsi.fastutil.longs.LongCollection reservedOut) {
        java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
        for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<Entry> mapEntry : this.sections.long2ObjectEntrySet()) {
            Entry entry = mapEntry.getValue();
            boolean reserved = this.reservations.get(mapEntry.getLongKey()) > 0;
            String protection = (reserved ? "R" : "") + (entry.pins > 0 ? "P" : "") + (entry.discardPending ? "D" : "");
            counts.merge(entry.status + "/" + (protection.isEmpty() ? "-" : protection), 1, Integer::sum);
        }
        for (long key : this.reservations.keySet()) {
            reservedOut.add(key);
            if (!this.sections.containsKey(key)) {
                counts.merge("absent/R", 1, Integer::sum);
            }
        }
        return counts;
    }

    public synchronized int protectedSlotCount() {
        return this.protectedSlots;
    }

    public synchronized int reservedPositionCount() {
        return this.reservations.size();
    }

    public synchronized int reservedAbsentCount() {
        return this.reservedAbsent;
    }

    private boolean isProtected(long key) {
        if (this.reservations.get(key) > 0) {
            return true;
        }
        Entry entry = this.sections.get(key);
        return entry != null && entry.pins > 0;
    }

    private void adjustProtected(boolean before, long key) {
        boolean after = this.isProtected(key);
        if (before != after) {
            this.protectedSlots += after ? 1 : -1;
        }
    }

    private void indexAdd(long key) {
        long col = ChunkPos.asLong(SectionPos.x(key), SectionPos.z(key));
        LongOpenHashSet set = this.byColumn.get(col);
        if (set == null) {
            set = new LongOpenHashSet(8);
            this.byColumn.put(col, set);
        }
        set.add(key);
    }

    private void indexRemove(long key) {
        long col = ChunkPos.asLong(SectionPos.x(key), SectionPos.z(key));
        LongOpenHashSet set = this.byColumn.get(col);
        if (set != null) {
            set.remove(key);
            if (set.isEmpty()) {
                this.byColumn.remove(col);
            }
        }
    }

    /** Bookkeeping after an entry left the map: a still-reserved position is absent again. */
    private void noteRemoved(long key) {
        this.indexRemove(key);
        if (this.reservations.get(key) > 0) {
            this.reservedAbsent++;
        }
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

    /**
     * The section's CARVERS-stage blocks, the deterministic input FEATURES of neighbouring
     * sections read. It stays available after the section itself advanced to FEATURES.
     */
    @Nullable
    public synchronized LevelChunkSection getCarversSection(SectionPos sectionPos) {
        Entry entry = this.sections.get(Objects.requireNonNull(sectionPos, "sectionPos").asLong());
        return entry == null ? null : carversOf(entry);
    }

    /** Diagnostics: the entry's status, pin count and pending discard, or "absent". */
    public synchronized String describe(SectionPos sectionPos) {
        Entry entry = this.sections.get(Objects.requireNonNull(sectionPos, "sectionPos").asLong());
        if (entry == null) {
            return "absent";
        }
        return "status=" + entry.status + " pins=" + entry.pins + " discardPending=" + entry.discardPending
                + " carvers=" + (entry.carvers != null);
    }

    /**
     * Every CARVERS snapshot the window holds for a column, by section Y: what a column unload
     * persists so a reload need not regenerate NOISE..CARVERS. Sections without one are absent.
     */
    public synchronized Map<Integer, LevelChunkSection> carverSnapshotsInColumn(ChunkPos chunkPos) {
        long columnKey = Objects.requireNonNull(chunkPos, "chunkPos").toLong();
        LongOpenHashSet columnKeys = this.byColumn.get(columnKey);
        if (columnKeys == null || columnKeys.isEmpty()) {
            return Map.of();
        }
        Map<Integer, LevelChunkSection> snapshots = new HashMap<>(columnKeys.size() * 2);
        LongIterator iterator = columnKeys.iterator();
        while (iterator.hasNext()) {
            long key = iterator.nextLong();
            Entry entry = this.sections.get(key);
            if (entry == null) {
                continue;
            }
            LevelChunkSection snapshot = carversOf(entry);
            if (snapshot != null) {
                snapshots.put(SectionPos.y(key), snapshot);
            }
        }
        return snapshots;
    }

    @Nullable
    private static LevelChunkSection carversOf(Entry entry) {
        if (entry.carvers != null) {
            return entry.carvers;
        }
        return entry.status == SectionStatus.CARVERS ? entry.section : null;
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
        long key = sectionPos.asLong();
        boolean before = this.isProtected(key);
        entry.pins++;
        this.adjustProtected(before, key);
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

        boolean before = this.isProtected(key);
        entry.pins--;
        this.released++;
        if (entry.pins == 0 && entry.discardPending) {
            this.sections.remove(key);
            this.noteRemoved(key);
            this.discarded++;
        }
        this.adjustProtected(before, key);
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
            this.noteRemoved(key);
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
        LongOpenHashSet columnKeys = this.byColumn.get(columnKey);
        if (columnKeys == null || columnKeys.isEmpty()) {
            return 0;
        }
        int removed = 0;
        LongIterator iterator = columnKeys.iterator();
        while (iterator.hasNext()) {
            long key = iterator.nextLong();
            Entry entry = this.sections.get(key);
            if (entry == null) {
                iterator.remove();
                continue;
            }
            if (entry.pins == 0) {
                this.sections.remove(key);
                iterator.remove();
                if (this.reservations.get(key) > 0) {
                    this.reservedAbsent++;
                }
                this.discarded++;
                removed++;
            } else {
                entry.discardPending = true;
            }
        }
        if (columnKeys.isEmpty()) {
            this.byColumn.remove(columnKey);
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
        LongOpenHashSet columnKeys = this.byColumn.get(columnKey);
        if (columnKeys == null || columnKeys.isEmpty()) {
            return 0;
        }
        int removed = 0;
        LongIterator iterator = columnKeys.iterator();
        while (iterator.hasNext()) {
            long key = iterator.nextLong();
            Entry entry = this.sections.get(key);
            if (entry == null) {
                iterator.remove();
                continue;
            }
            if (!entry.status.isBefore(threshold)) {
                continue;
            }

            if (entry.pins == 0) {
                this.sections.remove(key);
                iterator.remove();
                if (this.reservations.get(key) > 0) {
                    this.reservedAbsent++;
                }
                this.discarded++;
                removed++;
            } else {
                entry.discardPending = true;
            }
        }
        if (columnKeys.isEmpty()) {
            this.byColumn.remove(columnKey);
        }
        return removed;
    }

    /**
     * Clears the window for a level unload/shutdown. Pins do not survive a level clear.
     */
    public synchronized void clear() {
        this.sections.clear();
        this.byColumn.clear();
        this.reservations.clear();
        this.demand.clear();
        this.evictedDemanded = 0L;
        this.protectedSlots = 0;
        this.reservedAbsent = 0;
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

    private void evictOldestUnprotected(int limit) {
        if (this.sections.size() < limit) {
            return;
        }

        // First pass: entries no queued request still needs. A CARVERS snapshot whose interested
        // FEATURES requests were all admitted already is dead weight; one that a queued request
        // will reserve later would just be regenerated if evicted now.
        LongIterator iterator = this.sections.keySet().iterator();
        while (iterator.hasNext() && this.sections.size() >= limit) {
            long key = iterator.nextLong();
            if (!this.isProtected(key) && this.demand.get(key) <= 0) {
                iterator.remove();
                this.indexRemove(key);
                this.evicted++;
            }
        }
        // Then the oldest demanded ones: demand is a preference, never a pin, so admission can
        // always make room.
        iterator = this.sections.keySet().iterator();
        while (iterator.hasNext() && this.sections.size() >= limit) {
            long key = iterator.nextLong();
            if (!this.isProtected(key)) {
                iterator.remove();
                this.indexRemove(key);
                this.evicted++;
                this.evictedDemanded++;
            }
        }
    }

    /**
     * Adds {@code delta} to the queued-request demand of each distinct position: positions that
     * requests still waiting for admission will reserve. Used only to order eviction.
     */
    public synchronized void addDemand(long[] positions, int delta) {
        for (long key : new LongOpenHashSet(positions)) {
            int value = this.demand.addTo(key, delta) + delta;
            if (value <= 0) {
                this.demand.remove(key);
            }
        }
    }

    public synchronized long evictedDemandedCount() {
        return this.evictedDemanded;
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
        @Nullable
        private LevelChunkSection carvers;
        private SectionStatus status;
        private int pins;
        private boolean discardPending;

        private Entry(LevelChunkSection section, SectionStatus status) {
            this.section = section;
            this.status = status;
        }
    }
}
