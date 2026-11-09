package com.maxy.section;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;

public final class SectionMap {
    private final Long2ObjectOpenHashMap<SectionHolder> holders = new Long2ObjectOpenHashMap<>();
    private final LongLinkedOpenHashSet pendingUnloads = new LongLinkedOpenHashSet();
    private final LongLinkedOpenHashSet changed = new LongLinkedOpenHashSet();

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
        this.changed.add(pos);
        return holder;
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
            this.changed.remove(pos);
            unloadAction.accept(holder);
            processed++;
        }

        return processed;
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
