package com.maxy.section;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

public final class SectionMap {
    private final Long2ObjectOpenHashMap<SectionHolder> holders = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<LongOpenHashSet> holdersByChunk = new Long2ObjectOpenHashMap<>();
    private final LongLinkedOpenHashSet pendingUnloads = new LongLinkedOpenHashSet();
    private final LongLinkedOpenHashSet changed = new LongLinkedOpenHashSet();

    /** Diagnostics: every holder. */
    public void forEachHolder(java.util.function.Consumer<SectionHolder> action) {
        this.holders.values().forEach(action);
    }

    public SectionHolder getSection(long pos) {
        return this.holders.get(pos);
    }

    public SectionHolder getOrCreate(long pos, int level) {
        SectionHolder holder = this.holders.get(pos);
        if (holder != null) {
            return holder;
        }

        holder = new SectionHolder(pos, level);
        this.holders.put(pos, holder);
        this.holdersByChunk
                .computeIfAbsent(SectionPosKey.chunkKey(pos), ignored -> new LongOpenHashSet())
                .add(pos);
        this.changed.add(pos);
        return holder;
    }

    /**
     * Returns an immutable snapshot of the holders in one column.
     *
     * <p>This is the only column-level enumeration the runtime should use; it never walks the
     * configured height range and never creates holders for absent sections.</p>
     */
    public List<SectionHolder> getByChunk(long chunkKey) {
        LongOpenHashSet positions = this.holdersByChunk.get(chunkKey);
        if (positions == null || positions.isEmpty()) {
            return List.of();
        }

        List<SectionHolder> result = new ArrayList<>(positions.size());
        LongIterator iterator = positions.iterator();
        while (iterator.hasNext()) {
            SectionHolder holder = this.holders.get(iterator.nextLong());
            if (holder != null) {
                result.add(holder);
            }
        }

        result.sort(Comparator.comparingInt(holder -> SectionPosKey.y(holder.getPos())));
        return List.copyOf(result);
    }

    public int chunkSize(long chunkKey) {
        LongOpenHashSet positions = this.holdersByChunk.get(chunkKey);
        return positions == null ? 0 : positions.size();
    }

    public int getLevel(long pos) {
        SectionHolder holder = this.holders.get(pos);
        return holder == null ? SectionLevel.MAX_LEVEL + 1 : holder.getTicketLevel();
    }

    public boolean setLevel(long pos, int level) {
        SectionHolder holder = this.holders.get(pos);
        if (holder == null) {
            return false;
        }

        int previous = holder.getTicketLevel();
        if (previous == level) {
            return false;
        }

        holder.setTicketLevel(level);
        this.pendingUnloads.remove(pos);
        this.changed.add(pos);
        return true;
    }

    public boolean remove(long pos) {
        SectionHolder removed = this.holders.remove(pos);
        if (removed != null) {
            this.removeFromChunkIndex(pos);
        }
        this.pendingUnloads.remove(pos);
        this.changed.remove(pos);
        return removed != null;
    }

    public void markPendingUnload(long pos) {
        if (this.holders.containsKey(pos)) {
            this.pendingUnloads.add(pos);
        }
    }

    public boolean isPendingUnload(long pos) {
        return this.pendingUnloads.contains(pos);
    }

    public int processUnloads(int budget, Consumer<SectionHolder> unloadAction) {
        Objects.requireNonNull(unloadAction, "unloadAction");
        if (budget < 0) {
            throw new IllegalArgumentException("budget must be >= 0");
        }

        int processed = 0;
        LongIterator iterator = this.pendingUnloads.iterator();
        while (iterator.hasNext() && processed < budget) {
            long pos = iterator.nextLong();
            SectionHolder holder = this.holders.get(pos);
            if (holder == null) {
                iterator.remove();
                continue;
            }

            if (holder.getTicketLevel() <= SectionLevel.FULL_SECTION_LEVEL
                    || holder.getReferenceCount() > 0
                    || holder.hasGenerationFuture()) {
                continue;
            }

            iterator.remove();
            this.holders.remove(pos);
            this.removeFromChunkIndex(pos);
            this.changed.remove(pos);
            unloadAction.accept(holder);
            processed++;
        }

        return processed;
    }

    private void removeFromChunkIndex(long pos) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        LongOpenHashSet positions = this.holdersByChunk.get(chunkKey);
        if (positions == null) {
            return;
        }

        positions.remove(pos);
        if (positions.isEmpty()) {
            this.holdersByChunk.remove(chunkKey);
        }
    }

    public Set<Long> getChanged() {
        return this.changed;
    }

    public Set<Long> drainChanged() {
        Set<Long> drained = new LongLinkedOpenHashSet(this.changed);
        this.changed.clear();
        return drained;
    }

    public void clearChanged() {
        this.changed.clear();
    }

    public List<SectionHolder> getAllSections() {
        return List.copyOf(new ArrayList<>(this.holders.values()));
    }

    public int pendingUnloadCount() {
        return this.pendingUnloads.size();
    }

    public int size() {
        return this.holders.size();
    }

    public boolean hasWork() {
        return !this.pendingUnloads.isEmpty() || !this.changed.isEmpty();
    }
}
