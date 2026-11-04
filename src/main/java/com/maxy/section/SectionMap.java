package com.maxy.section;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

public final class SectionMap {
    private final LinkedHashMap<Long, SectionHolder> updatingSections = new LinkedHashMap<>();
    private final LinkedHashMap<Long, SectionHolder> visibleSections = new LinkedHashMap<>();
    private final LinkedHashMap<Long, SectionHolder> pendingUnloads = new LinkedHashMap<>();
    private final Set<Long> toDrop = new LinkedHashSet<>();
    private boolean modified;

    public SectionHolder getUpdatingSection(long pos) {
        return this.updatingSections.get(pos);
    }

    public SectionHolder getVisibleSection(long pos) {
        return this.visibleSections.get(pos);
    }

    public SectionHolder getSection(long pos) {
        SectionHolder holder = this.updatingSections.get(pos);
        if (holder == null) {
            holder = this.visibleSections.get(pos);
        }
        if (holder == null) {
            holder = this.pendingUnloads.get(pos);
        }

        return holder;
    }

    public SectionHolder ensureSection(long pos, FullSectionStatus status) {
        Objects.requireNonNull(status, "status");
        if (status == FullSectionStatus.INACCESSIBLE) {
            throw new IllegalArgumentException("ensureSection only supports loadable statuses");
        }

        int ticketLevel = SectionLevel.byStatus(status);
        SectionHolder holder = this.updatingSections.get(pos);
        if (holder != null) {
            if (ticketLevel < holder.getTicketLevel()) {
                holder.setTicketLevel(ticketLevel);
                this.modified = true;
            }

            return holder;
        }

        holder = this.visibleSections.get(pos);
        if (holder == null) {
            holder = this.pendingUnloads.get(pos);
        }
        if (holder == null) {
            holder = new SectionHolder(pos, ticketLevel);
        } else if (ticketLevel < holder.getTicketLevel()) {
            holder.setTicketLevel(ticketLevel);
        }

        this.putUpdatingSection(pos, holder);
        return holder;
    }

    public SectionHolder putUpdatingSection(long pos, SectionHolder holder) {
        Objects.requireNonNull(holder, "holder");
        SectionHolder previous = this.updatingSections.put(pos, holder);
        this.pendingUnloads.remove(pos);
        this.toDrop.remove(pos);
        this.modified = true;
        return previous;
    }

    public SectionHolder removeUpdatingSection(long pos) {
        SectionHolder removed = this.updatingSections.remove(pos);
        if (removed != null) {
            this.modified = true;
        }

        return removed;
    }

    public boolean promote() {
        boolean changed = !this.visibleSections.equals(this.updatingSections);
        if (changed) {
            this.visibleSections.clear();
            this.visibleSections.putAll(this.updatingSections);
        }

        this.modified = false;
        return changed;
    }

    public void scheduleUnload(long pos, SectionHolder holder) {
        Objects.requireNonNull(holder, "holder");
        if (this.updatingSections.get(pos) == holder) {
            this.updatingSections.remove(pos);
        }

        this.pendingUnloads.put(pos, holder);
        this.modified = true;
    }

    public void markToDrop(long pos) {
        this.toDrop.add(pos);
    }

    public int processUnloads(int budget, Consumer<SectionHolder> unloadAction) {
        Objects.requireNonNull(unloadAction, "unloadAction");
        if (budget < 0) {
            throw new IllegalArgumentException("budget must be >= 0");
        }

        int processed = 0;
        Iterator<Map.Entry<Long, SectionHolder>> iterator = this.pendingUnloads.entrySet().iterator();
        while (iterator.hasNext() && processed < budget) {
            Map.Entry<Long, SectionHolder> entry = iterator.next();
            iterator.remove();

            long pos = entry.getKey();
            SectionHolder holder = entry.getValue();
            this.toDrop.remove(pos);
            if (this.updatingSections.get(pos) == holder) {
                this.updatingSections.remove(pos);
            }
            if (this.visibleSections.get(pos) == holder) {
                this.visibleSections.remove(pos);
            }

            unloadAction.accept(holder);
            processed++;
        }

        Iterator<Long> dropIterator = this.toDrop.iterator();
        while (dropIterator.hasNext()) {
            long pos = dropIterator.next();
            dropIterator.remove();

            SectionHolder holder = this.pendingUnloads.remove(pos);
            SectionHolder updating = this.updatingSections.remove(pos);
            SectionHolder visible = this.visibleSections.remove(pos);
            if (holder == null) {
                holder = updating;
            }
            if (holder == null) {
                holder = visible;
            }

            if (holder != null) {
                unloadAction.accept(holder);
                processed++;
            }
        }

        return processed;
    }

    public List<SectionHolder> getVisibleSections() {
        return List.copyOf(this.visibleSections.values());
    }

    public List<SectionHolder> getUpdatingSections() {
        return List.copyOf(this.updatingSections.values());
    }

    public List<SectionHolder> getPendingUnloadSections() {
        return List.copyOf(this.pendingUnloads.values());
    }

    public List<SectionHolder> getAllSections() {
        LinkedHashMap<Long, SectionHolder> all = new LinkedHashMap<>(this.pendingUnloads);
        all.putAll(this.updatingSections);
        all.putAll(this.visibleSections);
        return List.copyOf(all.values());
    }

    public Set<Long> getToDrop() {
        return Set.copyOf(this.toDrop);
    }

    public int pendingUnloadCount() {
        return this.pendingUnloads.size();
    }

    public int size() {
        return this.updatingSections.size();
    }

    public int visibleSize() {
        return this.visibleSections.size();
    }

    public boolean hasWork() {
        return this.modified
                || !this.pendingUnloads.isEmpty()
                || !this.toDrop.isEmpty()
                || !this.visibleSections.equals(this.updatingSections);
    }

    public void markModified() {
        this.modified = true;
    }

    public boolean isModified() {
        return this.modified;
    }
}
