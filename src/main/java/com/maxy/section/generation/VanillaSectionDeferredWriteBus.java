package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Deterministic cross-column ledger for feature writes that belong to another section.
 *
 * <p>A feature placement for the target chunk may write into a neighbouring chunk. Those writes
 * are not applied by the writing session; they are published here keyed by the owning section and
 * drained by that section's own {@code FEATURES} stage. Per-section writes are deduplicated by
 * block position, preserve insertion order, and last-write-wins for a repeated position. Draining
 * is destructive, so a deferred write is delivered exactly once unless the receiving stage rolls
 * back and republishes it.</p>
 *
 * <p>Once an owning section has successfully completed {@code FEATURES}, later publishes are
 * recorded in the late ledger instead of being applied by the writing stage. The late ledger is
 * explicitly readable/drainable, and the bus exposes an optional listener so the per-level
 * lifecycle can apply those writes to the owning section. Undeliverable late writes stay in the
 * ledger until a later drain, so an unavailable section never causes a silent drop. The bus itself
 * owns no static state; production instances are scoped to a level by {@code SectionRuntime} and
 * tests can inject a shared instance.</p>
 */
public final class VanillaSectionDeferredWriteBus {
    private final Long2ObjectLinkedOpenHashMap<SectionWrites> pendingBySection =
            new Long2ObjectLinkedOpenHashMap<>();
    private final Long2ObjectLinkedOpenHashMap<SectionWrites> lateBySection =
            new Long2ObjectLinkedOpenHashMap<>();
    // Late writes of unloaded columns: they leave memory for the level's store (see parkColumn). New late writes into a
    // parked column wait here until the level flushes them.
    private final LongOpenHashSet parkedColumns = new LongOpenHashSet();
    private final Long2ObjectLinkedOpenHashMap<SectionWrites> parkedBySection =
            new Long2ObjectLinkedOpenHashMap<>();
    private final SectionMarks marks = new SectionMarks();
    /** Every section key any of the maps above holds or held, by column: a column's cleanup reads it, not every Y. */
    private final com.maxy.section.ColumnKeyIndex keysByColumn = new com.maxy.section.ColumnKeyIndex();
    private final Long2ObjectLinkedOpenHashMap<LongOpenHashSet> rebuildTargetsByColumn =
            new Long2ObjectLinkedOpenHashMap<>();
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    @Nullable
    private Spill spill;
    /** Sections that got pending writes while their column may be unwanted: {@link #spillPending} looks at these only. */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet spillCandidates =
            new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
    private int spilledSections;
    private int spillReads;
    private long emptySkips;
    private int pendingWrites;
    private int deferredWrites;
    private int drainedWrites;
    private int overwrittenWrites;
    private int lateWrites;
    private int lateAppliedWrites;
    private int rebuildSuppressedWrites;
    private volatile LateWriteListener lateWriteListener;
    private long nextSequence;
    /** Bumped by every change to the pending, late or completed state; the saved copy follows it. */
    private long version;

    @FunctionalInterface
    public interface LateWriteListener {
        void onLateWrite(SectionPos sectionPos, DeferredWrite write);
    }

    public void publish(SectionPos sectionPos, BlockPos pos, BlockState state) {
        this.publish(sectionPos, pos, state, null);
    }

    /**
     * Publishes a write for another section. {@code blockEntity} is the full-metadata NBT of the
     * block entity the feature configured at {@code pos} (spawner mob, loot table, ...), installed
     * with the block when the owning section applies the write.
     */
    public void publish(SectionPos sectionPos, BlockPos pos, BlockState state, @Nullable CompoundTag blockEntity) {
        this.publish(sectionPos, pos, state, blockEntity, Long.MIN_VALUE);
    }

    /**
     * Publishes a write routed from {@code sourceSection}. When two sources write the same block
     * the one with the higher {@link WriteProvenance#sourceCode} is kept, independent of arrival
     * order.
     */
    public void publish(
            SectionPos sectionPos,
            BlockPos pos,
            BlockState state,
            @Nullable CompoundTag blockEntity,
            long sourceSection) {
        DeferredWrite late = this.publishInternal(sectionPos, pos, state, blockEntity, sourceSection);
        if (late != null) {
            LateWriteListener listener = this.lateWriteListener;
            if (listener != null) {
                listener.onLateWrite(sectionPos, late);
            }
        }
    }

    /** Pre-grouped writes targeting one section, built off the server thread during feature placement. */
    public static final class SectionWriteBatch {
        long[] posKeys;
        BlockState[] states;
        @Nullable
        CompoundTag[] blockEntities;
        int size;

        public SectionWriteBatch(int initialCapacity) {
            int cap = Math.max(4, initialCapacity);
            this.posKeys = new long[cap];
            this.states = new BlockState[cap];
        }

        public void add(long posKey, BlockState state, @Nullable CompoundTag blockEntity) {
            if (this.size == this.posKeys.length) {
                int next = this.posKeys.length << 1;
                this.posKeys = java.util.Arrays.copyOf(this.posKeys, next);
                this.states = java.util.Arrays.copyOf(this.states, next);
                if (this.blockEntities != null) {
                    this.blockEntities = java.util.Arrays.copyOf(this.blockEntities, next);
                }
            }
            if (blockEntity != null) {
                if (this.blockEntities == null) {
                    this.blockEntities = new CompoundTag[this.posKeys.length];
                }
                this.blockEntities[this.size] = blockEntity;
            }
            this.posKeys[this.size] = posKey;
            this.states[this.size] = state;
            this.size++;
        }

        public int size() {
            return this.size;
        }
    }

    /**
     * Publishes pre-grouped per-section writes under a single monitor acquisition, doing one
     * {@code marks}/{@code keysByColumn}/{@code computeIfAbsent} lookup per target section instead
     * of per block, and notifies the late-write listener at most once per affected target section.
     */
    public void publishBatchGrouped(
            Long2ObjectMap<SectionWriteBatch> grouped,
            long sourceSection) {
        if (grouped.isEmpty()) {
            return;
        }
        Long2ObjectLinkedOpenHashMap<DeferredWrite> lateByTarget = null;
        synchronized (this) {
            for (Long2ObjectMap.Entry<SectionWriteBatch> groupEntry : grouped.long2ObjectEntrySet()) {
                long sectionKey = groupEntry.getLongKey();
                SectionWriteBatch batch = groupEntry.getValue();
                int count = batch.size;
                if (count == 0) {
                    continue;
                }
                long columnKey = ChunkPos.asLong(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
                boolean completed = this.marks.completed(sectionKey);
                this.keysByColumn.add(sectionKey);
                this.version += count;
                this.deferredWrites += count;
                if (completed) {
                    this.lateWrites += count;
                }
                SectionWrites target = completed
                        ? (this.parkedColumns.contains(columnKey) ? this.parkedBySection : this.lateBySection)
                                .computeIfAbsent(sectionKey, ignored -> new SectionWrites())
                        : this.pendingBySection.computeIfAbsent(sectionKey, ignored -> new SectionWrites());
                int incomingCode = WriteProvenance.sourceCode(sourceSection, sectionKey);
                long[] posKeys = batch.posKeys;
                BlockState[] states = batch.states;
                CompoundTag[] blockEntities = batch.blockEntities;
                DeferredWrite lastLate = null;
                for (int i = 0; i < count; i++) {
                    long posKey = posKeys[i];
                    BlockState state = states[i];
                    CompoundTag be = blockEntities == null ? null : blockEntities[i];
                    DeferredWrite existing = target.get(posKey);
                    if (existing != null
                            && WriteProvenance.sourceCode(existing.source(), sectionKey) > incomingCode) {
                        this.overwrittenWrites++;
                        continue;
                    }
                    DeferredWrite write = new DeferredWrite(
                            BlockPos.of(posKey), state, ++this.nextSequence, be, sourceSection);
                    if (target.put(posKey, write) != null) {
                        this.overwrittenWrites++;
                    } else if (!completed) {
                        this.pendingWrites++;
                    }
                    if (completed) {
                        lastLate = write;
                    }
                }
                if (!completed && this.spill != null) {
                    this.spillCandidates.add(sectionKey);
                }
                if (lastLate != null) {
                    if (lateByTarget == null) {
                        lateByTarget = new Long2ObjectLinkedOpenHashMap<>(8);
                    }
                    lateByTarget.put(sectionKey, lastLate);
                }
            }
        }
        if (lateByTarget != null) {
            LateWriteListener listener = this.lateWriteListener;
            if (listener != null) {
                for (Long2ObjectMap.Entry<DeferredWrite> entry : lateByTarget.long2ObjectEntrySet()) {
                    listener.onLateWrite(SectionPos.of(entry.getLongKey()), entry.getValue());
                }
            }
        }
    }

    /**
     * Publishes a batch of routed feature writes under a single monitor acquisition and notifies
     * the late-write listener at most once per affected target section (instead of once per block).
     */
    public void publishBatch(
            Long2ObjectMap<BlockState> states,
            @Nullable Long2ObjectFunction<CompoundTag> blockEntitySerializer,
            long sourceSection) {
        if (states.isEmpty()) {
            return;
        }
        Long2ObjectLinkedOpenHashMap<DeferredWrite> lateByTarget = null;
        synchronized (this) {
            for (Long2ObjectMap.Entry<BlockState> entry : states.long2ObjectEntrySet()) {
                long posKey = entry.getLongKey();
                BlockState state = entry.getValue();
                Objects.requireNonNull(state, "state");
                int bx = BlockPos.getX(posKey);
                int by = BlockPos.getY(posKey);
                int bz = BlockPos.getZ(posKey);
                long sectionKey = SectionPos.asLong(
                        SectionPos.blockToSectionCoord(bx),
                        SectionPos.blockToSectionCoord(by),
                        SectionPos.blockToSectionCoord(bz));
                CompoundTag blockEntity = blockEntitySerializer == null ? null : blockEntitySerializer.get(posKey);
                DeferredWrite late = this.publishEntryLocked(
                        sectionKey, posKey, BlockPos.of(posKey), state, blockEntity, sourceSection);
                if (late != null) {
                    if (lateByTarget == null) {
                        lateByTarget = new Long2ObjectLinkedOpenHashMap<>(8);
                    }
                    lateByTarget.put(sectionKey, late);
                }
            }
        }
        if (lateByTarget != null) {
            LateWriteListener listener = this.lateWriteListener;
            if (listener != null) {
                for (Long2ObjectMap.Entry<DeferredWrite> entry : lateByTarget.long2ObjectEntrySet()) {
                    listener.onLateWrite(SectionPos.of(entry.getLongKey()), entry.getValue());
                }
            }
        }
    }

    @Nullable
    private synchronized DeferredWrite publishInternal(
            SectionPos sectionPos,
            BlockPos pos,
            BlockState state,
            @Nullable CompoundTag blockEntity,
            long sourceSection) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(state, "state");
        return this.publishEntryLocked(
                sectionPos.asLong(), pos.asLong(), pos.immutable(), state, blockEntity, sourceSection);
    }

    @Nullable
    private DeferredWrite publishEntryLocked(
            long sectionKey,
            long posKey,
            BlockPos immutablePos,
            BlockState state,
            @Nullable CompoundTag blockEntity,
            long sourceSection) {
        this.version++;
        long columnKey = ChunkPos.asLong(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
        boolean completed = this.marks.completed(sectionKey);
        this.keysByColumn.add(sectionKey);
        this.deferredWrites++;
        if (completed) {
            this.lateWrites++;
        }
        SectionWrites target = completed
                ? (this.parkedColumns.contains(columnKey) ? this.parkedBySection : this.lateBySection)
                        .computeIfAbsent(sectionKey, ignored -> new SectionWrites())
                : this.pendingBySection.computeIfAbsent(sectionKey, ignored -> new SectionWrites());
        DeferredWrite write = new DeferredWrite(immutablePos, state, ++this.nextSequence, blockEntity, sourceSection);
        DeferredWrite existing = target.get(posKey);
        if (existing != null
                && WriteProvenance.sourceCode(existing.source(), sectionKey)
                        > WriteProvenance.sourceCode(sourceSection, sectionKey)) {
            this.overwrittenWrites++;
            return null;
        }
        if (target.put(posKey, write) != null) {
            this.overwrittenWrites++;
        } else if (!completed) {
            this.pendingWrites++;
        }
        if (!completed && this.spill != null) {
            this.spillCandidates.add(sectionKey);
        }
        return completed ? write : null;
    }

    public void setLateWriteListener(@Nullable LateWriteListener listener) {
        this.lateWriteListener = listener;
    }

    /** Where pending writes of sections nothing needs soon wait, one record per section (see {@link #spill}). */
    public interface Spill {
        List<DeferredWrite> read(long sectionKey) throws java.io.IOException;

        /** Replaces the section's record; null or empty deletes it. */
        void write(long sectionKey, @Nullable List<DeferredWrite> writes) throws java.io.IOException;

        /**
         * Merges {@code newer} writes on top of any already spilled writes for {@code sectionKey}.
         * Implementations backed by async I/O can queue the merge off the calling thread.
         */
        default void mergeWrite(long sectionKey, List<DeferredWrite> newer) throws java.io.IOException {
            if (newer == null || newer.isEmpty()) {
                return;
            }
            List<DeferredWrite> merged = mergeLists(newer, this.read(sectionKey), sectionKey);
            this.write(sectionKey, merged);
        }
    }

    public synchronized void setSpill(@Nullable Spill spill) {
        this.spill = spill;
    }

    /** The section left every view: its pending writes, if any, are a candidate for spilling. */
    public synchronized void offerSpill(long sectionKey) {
        if (this.spill != null && this.pendingBySection.containsKey(sectionKey)) {
            this.spillCandidates.add(sectionKey);
        }
    }

    /**
     * Moves up to {@code max} candidate sections' pending writes to the spill, unless {@code held} says a view wants the
     * section. A section that is held stays in memory and is offered again when the last view lets it go. Returns how many
     * sections were spilled.
     */
    public synchronized int spillPending(java.util.function.LongPredicate held, int max) {
        Spill target = this.spill;
        if (target == null || this.spillCandidates.isEmpty()) {
            return 0;
        }
        int spilled = 0;
        LongIterator candidates = this.spillCandidates.iterator();
        for (int examined = 0; examined < max && candidates.hasNext(); examined++) {
            long sectionKey = candidates.nextLong();
            candidates.remove();
            SectionWrites writes = this.pendingBySection.get(sectionKey);
            long columnKey = ChunkPos.asLong(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
            LongOpenHashSet rebuilding = this.rebuildTargetsByColumn.get(columnKey);
            if (writes == null || held.test(sectionKey) || rebuilding != null && rebuilding.contains(sectionKey)) {
                continue;
            }
            try {
                writes.sortBySequence();
                target.mergeWrite(sectionKey, writes.snapshot());
            } catch (java.io.IOException | RuntimeException failure) {
                LOGGER.warn("MaxY: could not spill the pending writes of section {}; kept in memory", sectionKey, failure);
                continue;
            }
            this.pendingBySection.remove(sectionKey);
            this.pendingWrites -= writes.size();
            this.spilledSections++;
            this.version++;
            spilled++;
        }
        return spilled;
    }

    /** Sections whose pending writes went to the spill, and spilled records read back by a drain, so far. */
    public synchronized int spilledSectionCount() {
        return this.spilledSections;
    }

    public synchronized int spillReadCount() {
        return this.spillReads;
    }

    /** {@code stored} is older than what {@code target} holds: it fills what is missing and wins by source priority. */
    private static void mergeStored(SectionWrites target, List<DeferredWrite> stored, long sectionKey) {
        for (DeferredWrite old : stored) {
            long posKey = old.pos().asLong();
            DeferredWrite current = target.get(posKey);
            if (current == null || WriteProvenance.sourceCode(old.source(), sectionKey)
                    > WriteProvenance.sourceCode(current.source(), sectionKey)) {
                target.put(posKey, old);
            }
        }
    }

    /** Merges {@code newer} and {@code older} deferred write lists for {@code sectionKey} in deterministic order. */
    public static List<DeferredWrite> mergeLists(
            List<DeferredWrite> newer,
            List<DeferredWrite> older,
            long sectionKey) {
        if (older.isEmpty()) {
            return newer;
        }
        if (newer.isEmpty()) {
            return older;
        }
        SectionWrites merged = new SectionWrites();
        for (DeferredWrite write : newer) {
            merged.put(write.pos().asLong(), write);
        }
        mergeStored(merged, older, sectionKey);
        merged.sortBySequence();
        return merged.snapshot();
    }

    /**
     * Removes and returns every deferred write for the section in deterministic publish order.
     * A second drain without an intervening publish returns an empty list.
     */
    public synchronized List<DeferredWrite> drain(SectionPos sectionPos) {
        this.version++;
        Objects.requireNonNull(sectionPos, "sectionPos");
        long sectionKey = sectionPos.asLong();
        SectionWrites writes = this.pendingBySection.remove(sectionKey);
        int inMemory = writes == null ? 0 : writes.size();
        if (this.spill != null) {
            // Not caught: a section generated without its spilled writes would differ from one generated in another order.
            try {
                List<DeferredWrite> stored = this.spill.read(sectionKey);
                if (!stored.isEmpty()) {
                    if (writes == null) {
                        writes = new SectionWrites();
                    }
                    mergeStored(writes, stored, sectionKey);
                    writes.sortBySequence();
                    this.spill.write(sectionKey, null);
                    this.spillReads++;
                }
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }
        if (writes == null) {
            return List.of();
        }

        List<DeferredWrite> drained = writes.drain();
        this.pendingWrites -= inMemory;
        this.drainedWrites += drained.size();
        return drained;
    }

    public synchronized boolean hasLateWrites(long sectionKey) {
        SectionWrites writes = this.lateBySection.get(sectionKey);
        return writes != null && writes.size() > 0;
    }

    public synchronized List<DeferredWrite> lateWrites(SectionPos sectionPos) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        SectionWrites writes = this.lateBySection.get(sectionPos.asLong());
        return writes == null ? List.of() : writes.snapshot();
    }

    public synchronized List<DeferredWrite> drainLate(SectionPos sectionPos) {
        this.version++;
        Objects.requireNonNull(sectionPos, "sectionPos");
        SectionWrites writes = this.lateBySection.remove(sectionPos.asLong());
        return writes == null ? List.of() : writes.drain();
    }

    public synchronized void requeueLate(SectionPos sectionPos, List<DeferredWrite> writes) {
        this.version++;
        Objects.requireNonNull(sectionPos, "sectionPos");
        Objects.requireNonNull(writes, "writes");
        if (writes.isEmpty()) {
            return;
        }

        this.keysByColumn.add(sectionPos.asLong());
        SectionWrites target = this.lateBySection.computeIfAbsent(
                sectionPos.asLong(),
                ignored -> new SectionWrites());
        for (DeferredWrite write : writes) {
            target.put(write.pos().asLong(), write);
        }
        target.sortBySequence();
    }

    public synchronized void recordLateApplied(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
        this.lateAppliedWrites += count;
    }

    public synchronized void markCompleted(SectionPos sectionPos) {
        this.markCompleted(sectionPos, false);
    }

    /** Marks the section completed; {@code empty} says it is only air now (see {@link SectionMarks}). */
    public synchronized void markCompleted(SectionPos sectionPos, boolean empty) {
        this.version++;
        this.marks.complete(Objects.requireNonNull(sectionPos, "sectionPos").asLong(), empty);
    }

    /**
     * Sets the empty mark of a completed section, as its content stands when it leaves the loaded world: a section
     * that holds blocks is not empty, one that its players cleared is.
     */
    public synchronized void setEmpty(long sectionKey, boolean empty) {
        if (this.marks.empty(sectionKey) != empty) {
            this.version++;
            this.marks.setEmpty(sectionKey, empty);
        }
    }

    /**
     * Whether the section is known to be only air: it completed, came out empty and nothing waits to be written into it,
     * so none of its generation steps can add a block.
     */
    public synchronized boolean isKnownEmpty(long sectionKey) {
        return this.marks.empty(sectionKey) && !this.pendingBySection.containsKey(sectionKey);
    }

    public synchronized SectionMarks marks() {
        return this.marks;
    }

    /** A NOISE step that only filled biomes because its section is known empty. */
    public synchronized void recordEmptySkip() {
        this.emptySkips++;
    }

    public synchronized long emptySkipCount() {
        return this.emptySkips;
    }

    /**
     * Scopes the next feature plan to one rebuilt section. Writes that the plan would deliver to
     * other sections are dropped, so a debug rebuild cannot overwrite neighbouring player edits.
     */
    public synchronized void beginRebuild(SectionPos sectionPos) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        long columnKey = ChunkPos.asLong(sectionPos.x(), sectionPos.z());
        this.rebuildTargetsByColumn
                .computeIfAbsent(columnKey, ignored -> new LongOpenHashSet())
                .add(sectionPos.asLong());
    }

    public synchronized void endRebuild(SectionPos sectionPos) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        long columnKey = ChunkPos.asLong(sectionPos.x(), sectionPos.z());
        LongOpenHashSet targets = this.rebuildTargetsByColumn.get(columnKey);
        if (targets == null) {
            return;
        }
        targets.remove(sectionPos.asLong());
        if (targets.isEmpty()) {
            this.rebuildTargetsByColumn.remove(columnKey);
        }
    }

    public synchronized boolean isRebuildTarget(SectionPos sectionPos) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        LongOpenHashSet targets = this.rebuildTargetsByColumn.get(
                ChunkPos.asLong(sectionPos.x(), sectionPos.z()));
        return targets != null && targets.contains(sectionPos.asLong());
    }

    public synchronized int rebuildSuppressedWriteCount() {
        return this.rebuildSuppressedWrites;
    }

    public synchronized boolean isCompleted(SectionPos sectionPos) {
        return this.marks.completed(sectionPos.asLong());
    }

    public synchronized int pendingWriteCount() {
        return this.pendingWrites;
    }

    public synchronized int pendingWriteCount(SectionPos sectionPos) {
        SectionWrites writes = this.pendingBySection.get(sectionPos.asLong());
        return writes == null ? 0 : writes.size();
    }

    public synchronized int deferredWriteCount() {
        return this.deferredWrites;
    }

    public synchronized int drainedWriteCount() {
        return this.drainedWrites;
    }

    public synchronized int overwrittenWriteCount() {
        return this.overwrittenWrites;
    }

    public synchronized int lateWriteCount() {
        return this.lateWrites;
    }

    public synchronized int lateAppliedWriteCount() {
        return this.lateAppliedWrites;
    }

    public synchronized int latePendingWriteCount() {
        int pending = 0;
        for (SectionWrites writes : this.lateBySection.values()) {
            pending += writes.size();
        }
        return pending;
    }

    public synchronized int latePendingWriteCount(SectionPos sectionPos) {
        SectionWrites writes = this.lateBySection.get(sectionPos.asLong());
        return writes == null ? 0 : writes.size();
    }

    public synchronized Map<Long, Integer> pendingWritesBySection() {
        return countBySection(this.pendingBySection);
    }

    public synchronized Map<Long, Integer> lateWritesBySection() {
        return countBySection(this.lateBySection);
    }

    /**
     * Drops a column's ledger entries. Looks up the column's sections by Y in
     * {@code [minSection - 1, maxSection]} (feature writes reach one section past the build range)
     * instead of walking every tracked section of the level.
     */
    public synchronized void discardColumn(ChunkPos chunkPos, int minSection, int maxSection) {
        this.version++;
        for (long sectionKey : this.keysByColumn.drain(chunkPos.toLong())) {
            SectionWrites pending = this.pendingBySection.remove(sectionKey);
            if (pending != null) {
                this.pendingWrites -= pending.size();
            }
            this.lateBySection.remove(sectionKey);
            this.parkedBySection.remove(sectionKey);
        }
        this.marks.removeColumn(chunkPos.toLong());
        this.parkedColumns.remove(chunkPos.toLong());
        this.rebuildTargetsByColumn.remove(chunkPos.toLong());
    }

    /**
     * The column unloaded: its late writes (into sections already generated) leave memory. They are parked until the
     * level flushes them to its store ({@link #drainParked}); writes that arrive for the column meanwhile are parked
     * too, until the column loads again ({@link #unparkColumn}).
     */
    public synchronized void parkColumn(ChunkPos chunkPos, int minSection, int maxSection) {
        long columnKey = chunkPos.toLong();
        this.parkedColumns.add(columnKey);
        for (long sectionKey : this.keysByColumn.peek(columnKey).toLongArray()) {
            SectionWrites late = this.lateBySection.remove(sectionKey);
            if (late != null) {
                SectionWrites parked = this.parkedBySection.get(sectionKey);
                if (parked == null) {
                    this.parkedBySection.put(sectionKey, late);
                } else {
                    mergeOlder(parked, late);
                }
            }
        }
    }

    /**
     * The column loaded: its late writes are the ones the store kept ({@code stored}, by section) and the ones parked
     * since. Writes already in memory for it are newer, so they win over the stored ones.
     */
    public synchronized void unparkColumn(ChunkPos chunkPos, int minSection, int maxSection,
            Map<Long, List<DeferredWrite>> stored) {
        this.version++;
        this.parkedColumns.remove(chunkPos.toLong());
        for (Map.Entry<Long, List<DeferredWrite>> entry : stored.entrySet()) {
            this.keysByColumn.add(entry.getKey());
            SectionWrites target = this.lateBySection.computeIfAbsent(entry.getKey(), ignored -> new SectionWrites());
            for (DeferredWrite write : entry.getValue()) {
                target.put(write.pos().asLong(), write);
            }
        }
        for (long sectionKey : this.keysByColumn.peek(chunkPos.toLong()).toLongArray()) {
            SectionWrites parked = this.parkedBySection.remove(sectionKey);
            if (parked != null) {
                SectionWrites target = this.lateBySection.computeIfAbsent(sectionKey, ignored -> new SectionWrites());
                for (DeferredWrite write : parked.snapshot()) {
                    target.put(write.pos().asLong(), write);
                }
            }
        }
    }

    /** Whether any parked late writes wait for the store. */
    public synchronized boolean hasParked() {
        return !this.parkedBySection.isEmpty();
    }

    /** The late writes of a section that the bus still holds: in memory, or parked for the store. */
    public synchronized int retainedLateWriteCount(SectionPos sectionPos) {
        long sectionKey = sectionPos.asLong();
        SectionWrites late = this.lateBySection.get(sectionKey);
        SectionWrites parked = this.parkedBySection.get(sectionKey);
        return (late == null ? 0 : late.size()) + (parked == null ? 0 : parked.size());
    }

    /**
     * Takes the parked late writes out of memory, by column then section, for the store. The caller hands back what
     * it could not store ({@link #requeueParked}).
     */
    public synchronized Map<Long, Map<Long, List<DeferredWrite>>> drainParked() {
        if (this.parkedBySection.isEmpty()) {
            return Map.of();
        }
        this.version++;
        Map<Long, Map<Long, List<DeferredWrite>>> byColumn = new LinkedHashMap<>();
        for (Long2ObjectMap.Entry<SectionWrites> entry : this.parkedBySection.long2ObjectEntrySet()) {
            long sectionKey = entry.getLongKey();
            long columnKey = ChunkPos.asLong(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
            byColumn.computeIfAbsent(columnKey, ignored -> new LinkedHashMap<>())
                    .put(sectionKey, entry.getValue().snapshot());
        }
        this.parkedBySection.clear();
        return byColumn;
    }

    /** Puts back late writes {@link #drainParked} took but the store did not take. */
    public synchronized void requeueParked(Map<Long, List<DeferredWrite>> sections) {
        for (Map.Entry<Long, List<DeferredWrite>> entry : sections.entrySet()) {
            this.keysByColumn.add(entry.getKey());
            SectionWrites parked = this.parkedBySection.computeIfAbsent(entry.getKey(), ignored -> new SectionWrites());
            for (DeferredWrite write : entry.getValue()) {
                if (parked.get(write.pos().asLong()) == null) {
                    parked.put(write.pos().asLong(), write);
                }
            }
        }
    }

    /** Adds {@code older} to {@code newer} where {@code newer} has no write for the position yet. */
    private static void mergeOlder(SectionWrites newer, SectionWrites older) {
        for (DeferredWrite write : older.snapshot()) {
            if (newer.get(write.pos().asLong()) == null) {
                newer.put(write.pos().asLong(), write);
            }
        }
    }

    /**
     * Drops all deferred/late writes and the completed marker for one section. A section rebuild
     * replaces that section's authoritative content, so writes recorded against the old content
     * must not leak into the replacement.
     */
    public synchronized void discardSection(SectionPos sectionPos) {
        this.version++;
        long sectionKey = Objects.requireNonNull(sectionPos, "sectionPos").asLong();
        SectionWrites pending = this.pendingBySection.remove(sectionKey);
        if (pending != null) {
            this.pendingWrites -= pending.size();
        }
        if (this.spill != null) {
            try {
                if (!this.spill.read(sectionKey).isEmpty()) {
                    this.spill.write(sectionKey, null);
                }
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }
        this.lateBySection.remove(sectionKey);
        this.marks.remove(sectionKey);
        long columnKey = ChunkPos.asLong(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
        LongOpenHashSet targets = this.rebuildTargetsByColumn.get(columnKey);
        if (targets != null) {
            targets.remove(sectionKey);
            if (targets.isEmpty()) {
                this.rebuildTargetsByColumn.remove(columnKey);
            }
        }
    }

    public synchronized void clear() {
        this.pendingBySection.clear();
        this.lateBySection.clear();
        this.parkedBySection.clear();
        this.parkedColumns.clear();
        this.marks.clear();
        this.keysByColumn.clear();
        this.rebuildTargetsByColumn.clear();
        this.pendingWrites = 0;
        this.deferredWrites = 0;
        this.drainedWrites = 0;
        this.overwrittenWrites = 0;
        this.lateWrites = 0;
        this.lateAppliedWrites = 0;
        this.rebuildSuppressedWrites = 0;
        this.nextSequence = 0L;
    }

    private static Map<Long, Integer> countBySection(
            Long2ObjectLinkedOpenHashMap<SectionWrites> writesBySection) {
        Map<Long, Integer> counts = new LinkedHashMap<>();
        for (Long2ObjectMap.Entry<SectionWrites> entry : writesBySection.long2ObjectEntrySet()) {
            counts.put(Long.valueOf(entry.getLongKey()), Integer.valueOf(entry.getValue().size()));
        }
        return Collections.unmodifiableMap(counts);
    }

    public record DeferredWrite(
            BlockPos pos,
            BlockState state,
            long sequence,
            @Nullable CompoundTag blockEntity,
            long source) {
        public DeferredWrite(BlockPos pos, BlockState state, long sequence) {
            this(pos, state, sequence, null, Long.MIN_VALUE);
        }

        public DeferredWrite(BlockPos pos, BlockState state, long sequence, @Nullable CompoundTag blockEntity) {
            this(pos, state, sequence, blockEntity, Long.MIN_VALUE);
        }

        public DeferredWrite {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(state, "state");
        }
    }

    /** The version of the pending, late and completed state (see {@link #snapshot}). */
    public synchronized long version() {
        return this.version;
    }

    /**
     * The state a level save keeps: the pending and late writes by section, and the completed sections.
     * Writes are kept until their section applies them (drain, applyPendingLateWrites), so a column
     * that unloads before its target section generates loses nothing.
     */
    public synchronized Snapshot snapshot() {
        Map<Long, List<DeferredWrite>> pending = new LinkedHashMap<>();
        for (Long2ObjectMap.Entry<SectionWrites> entry : this.pendingBySection.long2ObjectEntrySet()) {
            pending.put(entry.getLongKey(), entry.getValue().snapshot());
        }
        Map<Long, List<DeferredWrite>> late = new LinkedHashMap<>();
        for (Long2ObjectMap.Entry<SectionWrites> entry : this.lateBySection.long2ObjectEntrySet()) {
            late.put(entry.getLongKey(), entry.getValue().snapshot());
        }
        // Parked writes not yet in the store belong to the saved state too; the store keeps the rest.
        for (Long2ObjectMap.Entry<SectionWrites> entry : this.parkedBySection.long2ObjectEntrySet()) {
            late.put(entry.getLongKey(), entry.getValue().snapshot());
        }
        return new Snapshot(pending, late, this.marks.copy(), this.nextSequence);
    }

    /**
     * Replaces the pending, late and completed state with a saved one (level load). With {@code parkLate}, the late
     * writes are parked (their columns are not loaded yet), and the level stores them.
     */
    public synchronized void restore(Snapshot saved, boolean parkLate) {
        Objects.requireNonNull(saved, "saved");
        this.pendingBySection.clear();
        this.lateBySection.clear();
        this.parkedBySection.clear();
        this.parkedColumns.clear();
        this.marks.clear();
        this.keysByColumn.clear();
        this.pendingWrites = 0;
        for (Map.Entry<Long, List<DeferredWrite>> entry : saved.pending().entrySet()) {
            this.keysByColumn.add(entry.getKey());
            SectionWrites writes = restored(entry.getValue());
            this.pendingBySection.put(entry.getKey().longValue(), writes);
            this.pendingWrites += writes.size();
        }
        for (Map.Entry<Long, List<DeferredWrite>> entry : saved.late().entrySet()) {
            long sectionKey = entry.getKey().longValue();
            this.keysByColumn.add(sectionKey);
            if (parkLate) {
                this.parkedBySection.put(sectionKey, restored(entry.getValue()));
                this.parkedColumns.add(ChunkPos.asLong(SectionPos.x(sectionKey), SectionPos.z(sectionKey)));
            } else {
                this.lateBySection.put(sectionKey, restored(entry.getValue()));
            }
        }
        this.marks.addAll(saved.marks());
        this.nextSequence = Math.max(this.nextSequence, saved.nextSequence());
        this.version++;
    }

    private static SectionWrites restored(List<DeferredWrite> list) {
        SectionWrites writes = new SectionWrites();
        for (DeferredWrite write : list) {
            writes.put(write.pos().asLong(), write);
        }
        return writes;
    }

    /**
     * A rebuild replaces the section's own content. The writes other sections made into it are part of the
     * world (a tree's crown written from the section below), so they wait for the new content: late writes move
     * to pending, and the completed marker goes, so the regenerated section applies them at its FEATURES.
     */
    public synchronized void reopenSection(SectionPos sectionPos) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        long sectionKey = sectionPos.asLong();
        this.version++;
        SectionWrites late = this.lateBySection.remove(sectionKey);
        if (late != null) {
            this.keysByColumn.add(sectionKey);
            SectionWrites pending = this.pendingBySection.computeIfAbsent(sectionKey, ignored -> new SectionWrites());
            for (DeferredWrite write : late.snapshot()) {
                long posKey = write.pos().asLong();
                if (pending.get(posKey) == null) {
                    pending.put(posKey, write);
                    this.pendingWrites++;
                }
            }
        }
        this.marks.remove(sectionKey);
    }

    /** A saved copy of the bus state: pending and late writes by section, and the completed sections. */
    public record Snapshot(
            Map<Long, List<DeferredWrite>> pending,
            Map<Long, List<DeferredWrite>> late,
            SectionMarks marks,
            long nextSequence) {
    }

    private static final class SectionWrites {
        private final Long2ObjectLinkedOpenHashMap<DeferredWrite> writes =
                new Long2ObjectLinkedOpenHashMap<>();

        private DeferredWrite put(long posKey, DeferredWrite write) {
            return this.writes.put(posKey, write);
        }

        @Nullable
        private DeferredWrite get(long posKey) {
            return this.writes.get(posKey);
        }

        private int size() {
            return this.writes.size();
        }

        private SectionWrites copy() {
            SectionWrites copy = new SectionWrites();
            copy.writes.putAll(this.writes);
            return copy;
        }

        private List<DeferredWrite> snapshot() {
            return List.copyOf(this.writes.values());
        }

        private List<DeferredWrite> drain() {
            List<DeferredWrite> drained = this.snapshot();
            this.writes.clear();
            return drained;
        }

        private void sortBySequence() {
            List<DeferredWrite> ordered = new ArrayList<>(this.writes.values());
            ordered.sort(Comparator.comparingLong(DeferredWrite::sequence));
            this.writes.clear();
            for (DeferredWrite write : ordered) {
                this.writes.put(write.pos().asLong(), write);
            }
        }
    }
}
