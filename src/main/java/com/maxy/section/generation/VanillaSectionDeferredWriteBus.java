package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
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
    private final LongSet completedSections = new LongOpenHashSet();
    private final Long2ObjectLinkedOpenHashMap<LongOpenHashSet> rebuildTargetsByColumn =
            new Long2ObjectLinkedOpenHashMap<>();
    private int pendingWrites;
    private int deferredWrites;
    private int drainedWrites;
    private int overwrittenWrites;
    private int lateWrites;
    private int lateAppliedWrites;
    private int rebuildSuppressedWrites;
    private volatile LateWriteListener lateWriteListener;
    private long nextSequence;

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
        long sectionKey = sectionPos.asLong();
        long posKey = pos.asLong();
        long columnKey = ChunkPos.asLong(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
        LongOpenHashSet rebuildTargets = this.rebuildTargetsByColumn.get(columnKey);
        if (rebuildTargets != null && !rebuildTargets.contains(sectionKey)) {
            this.rebuildSuppressedWrites++;
            return null;
        }
        boolean completed = this.completedSections.contains(sectionKey);
        this.deferredWrites++;
        if (completed) {
            this.lateWrites++;
        }
        SectionWrites target = completed
                ? this.lateBySection.computeIfAbsent(sectionKey, ignored -> new SectionWrites())
                : this.pendingBySection.computeIfAbsent(sectionKey, ignored -> new SectionWrites());
        DeferredWrite write = new DeferredWrite(pos.immutable(), state, ++this.nextSequence, blockEntity, sourceSection);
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
        return completed ? write : null;
    }

    public void setLateWriteListener(@Nullable LateWriteListener listener) {
        this.lateWriteListener = listener;
    }

    /**
     * Removes and returns every deferred write for the section in deterministic publish order.
     * A second drain without an intervening publish returns an empty list.
     */
    public synchronized List<DeferredWrite> drain(SectionPos sectionPos) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        SectionWrites writes = this.pendingBySection.remove(sectionPos.asLong());
        if (writes == null) {
            return List.of();
        }

        List<DeferredWrite> drained = writes.drain();
        this.pendingWrites -= drained.size();
        this.drainedWrites += drained.size();
        return drained;
    }

    public synchronized List<DeferredWrite> lateWrites(SectionPos sectionPos) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        SectionWrites writes = this.lateBySection.get(sectionPos.asLong());
        return writes == null ? List.of() : writes.snapshot();
    }

    public synchronized List<DeferredWrite> drainLate(SectionPos sectionPos) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        SectionWrites writes = this.lateBySection.remove(sectionPos.asLong());
        return writes == null ? List.of() : writes.drain();
    }

    public synchronized void requeueLate(SectionPos sectionPos, List<DeferredWrite> writes) {
        Objects.requireNonNull(sectionPos, "sectionPos");
        Objects.requireNonNull(writes, "writes");
        if (writes.isEmpty()) {
            return;
        }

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
        this.completedSections.add(Objects.requireNonNull(sectionPos, "sectionPos").asLong());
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
        return this.completedSections.contains(sectionPos.asLong());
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
        for (int y = minSection - 1; y <= maxSection; y++) {
            long sectionKey = SectionPos.asLong(chunkPos.x, y, chunkPos.z);
            SectionWrites pending = this.pendingBySection.remove(sectionKey);
            if (pending != null) {
                this.pendingWrites -= pending.size();
            }
            this.lateBySection.remove(sectionKey);
            this.completedSections.remove(sectionKey);
        }
        this.rebuildTargetsByColumn.remove(chunkPos.toLong());
    }

    /**
     * Drops all deferred/late writes and the completed marker for one section. A section rebuild
     * replaces that section's authoritative content, so writes recorded against the old content
     * must not leak into the replacement.
     */
    public synchronized void discardSection(SectionPos sectionPos) {
        long sectionKey = Objects.requireNonNull(sectionPos, "sectionPos").asLong();
        SectionWrites pending = this.pendingBySection.remove(sectionKey);
        if (pending != null) {
            this.pendingWrites -= pending.size();
        }
        this.lateBySection.remove(sectionKey);
        this.completedSections.remove(sectionKey);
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
        this.completedSections.clear();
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
