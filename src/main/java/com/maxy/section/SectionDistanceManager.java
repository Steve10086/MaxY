package com.maxy.section;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

public final class SectionDistanceManager {
    /**
     * Per-section ticket storage without boxing {@code long} keys or allocating a {@code TreeSet} for
     * the common single-ticket case: each value is either a single {@link SectionTicket} directly or
     * a small {@link ArrayList} when two or more tickets occupy the same section.
     */
    private final Long2ObjectOpenHashMap<Object> tickets = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<LongOpenHashSet> ticketPositionsByChunk = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap sourceLevels = new Long2IntOpenHashMap();
    // Propagated levels <= FULL_SECTION_LEVEL; absent means above it.
    private final Long2IntOpenHashMap levels = new Long2IntOpenHashMap();
    private final SectionMap holders;
    // Positions whose source or propagated level changed since the last runAllUpdates.
    private final LongOpenHashSet touched = new LongOpenHashSet();
    // Timed tickets by the tick they can first expire at; refreshed tickets are rescheduled
    // lazily when their entry comes up, so a purge only visits tickets that may have expired.
    private final Long2ObjectAVLTreeMap<LongArrayList> expiries = new Long2ObjectAVLTreeMap<>();
    private final SectionLevelPropagator propagator =
            new SectionLevelPropagator(SectionLevel.FULL_SECTION_LEVEL + 2) {
                @Override
                protected int getLevelFromSource(long pos) {
                    return SectionDistanceManager.this.sourceLevels.getOrDefault(pos, SectionLevel.MAX_LEVEL);
                }

                @Override
                protected int getLevel(long pos) {
                    return SectionDistanceManager.this.levels.getOrDefault(pos, this.levelCount - 1);
                }

                @Override
                protected void setLevel(long pos, int level) {
                    if (level > SectionLevel.FULL_SECTION_LEVEL) {
                        SectionDistanceManager.this.levels.remove(pos);
                    } else {
                        SectionDistanceManager.this.levels.put(pos, level);
                    }
                    SectionDistanceManager.this.touched.add(pos);
                }
            };
    private long currentTick;

    public SectionDistanceManager(SectionMap holders) {
        this.holders = Objects.requireNonNull(holders, "holders");
    }

    public <T> boolean addTicket(SectionTicketType<T> type, long pos, int level, T key) {
        return this.addTicket(type, pos, level, key, false);
    }

    @SuppressWarnings("unchecked")
    public <T> boolean addTicket(SectionTicketType<T> type, long pos, int level, T key, boolean forceTicks) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(key, "key");
        int clamped = clampLevel(level);
        Object entry = this.tickets.get(pos);
        if (entry == null) {
            SectionTicket<T> candidate = new SectionTicket<>(type, clamped, key, forceTicks);
            candidate.refreshCreatedTick(this.currentTick);
            this.tickets.put(pos, candidate);
            this.indexTicketPosition(pos);
            if (type.timeout() != 0L) {
                this.scheduleExpiry(pos, this.currentTick + type.timeout() + 1L);
            }
            this.refreshSourceLevel(pos, clamped);
            return true;
        }

        SectionTicket<T> candidate = new SectionTicket<>(type, clamped, key, forceTicks);
        if (entry instanceof SectionTicket<?> existing) {
            if (existing.compareTo(candidate) == 0) {
                existing.refreshCreatedTick(this.currentTick);
                return false;
            }
            candidate.refreshCreatedTick(this.currentTick);
            ArrayList<SectionTicket<?>> list = new ArrayList<>(2);
            list.add(existing);
            list.add(candidate);
            this.tickets.put(pos, list);
            if (type.timeout() != 0L) {
                this.scheduleExpiry(pos, this.currentTick + type.timeout() + 1L);
            }
            this.refreshSourceLevel(pos, Math.min(existing.getTicketLevel(), clamped));
            return true;
        }

        ArrayList<SectionTicket<?>> list = (ArrayList<SectionTicket<?>>) entry;
        for (int i = 0; i < list.size(); i++) {
            SectionTicket<?> existing = list.get(i);
            if (existing.compareTo(candidate) == 0) {
                existing.refreshCreatedTick(this.currentTick);
                return false;
            }
        }
        candidate.refreshCreatedTick(this.currentTick);
        list.add(candidate);
        if (type.timeout() != 0L) {
            this.scheduleExpiry(pos, this.currentTick + type.timeout() + 1L);
        }
        this.refreshSourceLevel(pos, effectiveLevel(list));
        return true;
    }

    public <T> void removeTicket(SectionTicketType<T> type, long pos, int level, T key) {
        this.removeTicket(type, pos, level, key, false);
    }

    @SuppressWarnings("unchecked")
    public <T> void removeTicket(SectionTicketType<T> type, long pos, int level, T key, boolean forceTicks) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(key, "key");
        Object entry = this.tickets.get(pos);
        if (entry == null) {
            return;
        }

        int clamped = clampLevel(level);
        if (entry instanceof SectionTicket<?> single) {
            if (!matchesTicket(single, type, clamped, key, forceTicks)) {
                return;
            }
            this.clearSource(pos);
            return;
        }

        ArrayList<SectionTicket<?>> list = (ArrayList<SectionTicket<?>>) entry;
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (matchesTicket(list.get(i), type, clamped, key, forceTicks)) {
                list.remove(i);
                removed = true;
            }
        }
        if (!removed) {
            return;
        }
        this.refreshAfterListMutation(pos, list);
    }

    public void addTicket(long pos, int level) {
        this.addTicket(SectionTicketType.ACTIVE, pos, level, pos);
    }

    @SuppressWarnings("unchecked")
    public void removeTicket(long pos) {
        Object entry = this.tickets.get(pos);
        if (entry == null) {
            return;
        }

        if (entry instanceof SectionTicket<?> single) {
            if (single.getType() == SectionTicketType.ACTIVE
                    && single.getKey() instanceof Long keyLong
                    && keyLong.longValue() == pos) {
                this.clearSource(pos);
            }
            return;
        }

        ArrayList<SectionTicket<?>> list = (ArrayList<SectionTicket<?>>) entry;
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            SectionTicket<?> ticket = list.get(i);
            if (ticket.getType() == SectionTicketType.ACTIVE
                    && ticket.getKey() instanceof Long keyLong
                    && keyLong.longValue() == pos) {
                list.remove(i);
                removed = true;
            }
        }
        if (!removed) {
            return;
        }
        this.refreshAfterListMutation(pos, list);
    }

    public void removeAllTickets(long pos) {
        if (this.tickets.containsKey(pos)) {
            this.clearSource(pos);
        }
    }

    /**
     * Removes all tickets of one type from a column using the per-chunk ticket index. This is the
     * column-unload path; it must not walk the configured height range.
     */
    @SuppressWarnings("unchecked")
    public void removeTicketsForChunk(long chunkKey, SectionTicketType<?> type) {
        Objects.requireNonNull(type, "type");
        LongOpenHashSet positions = this.ticketPositionsByChunk.get(chunkKey);
        if (positions == null || positions.isEmpty()) {
            return;
        }

        LongArrayList snapshot = new LongArrayList(positions);
        for (LongIterator iterator = snapshot.iterator(); iterator.hasNext();) {
            long pos = iterator.nextLong();
            Object entry = this.tickets.get(pos);
            if (entry == null) {
                this.unindexTicketPosition(pos);
                continue;
            }

            if (entry instanceof SectionTicket<?> single) {
                if (single.getType() == type) {
                    this.clearSource(pos);
                }
                continue;
            }

            ArrayList<SectionTicket<?>> list = (ArrayList<SectionTicket<?>>) entry;
            boolean removed = false;
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i).getType() == type) {
                    list.remove(i);
                    removed = true;
                }
            }
            if (removed) {
                this.refreshAfterListMutation(pos, list);
            }
        }
    }

    private void clearSource(long pos) {
        int oldLevel = this.sourceLevels.getOrDefault(pos, SectionLevel.MAX_LEVEL);
        this.tickets.remove(pos);
        this.sourceLevels.remove(pos);
        this.unindexTicketPosition(pos);
        this.touched.add(pos);
        if (SectionLevel.MAX_LEVEL != oldLevel) {
            this.propagator.update(pos, SectionLevel.MAX_LEVEL, false);
        }
    }

    private void refreshSourceLevel(long pos, int newLevel) {
        int oldLevel = this.sourceLevels.getOrDefault(pos, SectionLevel.MAX_LEVEL);
        this.sourceLevels.put(pos, newLevel);
        // Holder creation depends on having a source, so re-evaluate even when the level is unchanged.
        this.touched.add(pos);
        if (newLevel != oldLevel) {
            this.propagator.update(pos, newLevel, newLevel < oldLevel);
        }
    }

    private void refreshAfterListMutation(long pos, ArrayList<SectionTicket<?>> list) {
        int size = list.size();
        if (size == 0) {
            this.clearSource(pos);
        } else if (size == 1) {
            SectionTicket<?> remaining = list.get(0);
            this.tickets.put(pos, remaining);
            this.refreshSourceLevel(pos, remaining.getTicketLevel());
        } else {
            this.refreshSourceLevel(pos, effectiveLevel(list));
        }
    }

    private void scheduleExpiry(long pos, long tick) {
        LongArrayList positions = this.expiries.get(tick);
        if (positions == null) {
            positions = new LongArrayList();
            this.expiries.put(tick, positions);
        }
        positions.add(pos);
    }

    private void indexTicketPosition(long pos) {
        this.ticketPositionsByChunk
                .computeIfAbsent(SectionPosKey.chunkKey(pos), ignored -> new LongOpenHashSet())
                .add(pos);
    }

    private void unindexTicketPosition(long pos) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        LongOpenHashSet positions = this.ticketPositionsByChunk.get(chunkKey);
        if (positions == null) {
            return;
        }

        positions.remove(pos);
        if (positions.isEmpty()) {
            this.ticketPositionsByChunk.remove(chunkKey);
        }
    }

    @SuppressWarnings("unchecked")
    public boolean hasTicket(long pos, SectionTicketType<?> type) {
        Objects.requireNonNull(type, "type");
        Object entry = this.tickets.get(pos);
        if (entry == null) {
            return false;
        }
        if (entry instanceof SectionTicket<?> single) {
            return single.getType() == type;
        }
        ArrayList<SectionTicket<?>> list = (ArrayList<SectionTicket<?>>) entry;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getType() == type) {
                return true;
            }
        }
        return false;
    }

    public int getTicketLevelAt(long pos) {
        return this.sourceLevels.getOrDefault(pos, SectionLevel.MAX_LEVEL);
    }

    @SuppressWarnings("unchecked")
    public int getTicketCount(long pos) {
        Object entry = this.tickets.get(pos);
        if (entry == null) {
            return 0;
        }
        if (entry instanceof SectionTicket<?>) {
            return 1;
        }
        return ((ArrayList<SectionTicket<?>>) entry).size();
    }

    public int getLevel(long pos) {
        if (this.levels.containsKey(pos)) {
            return this.levels.get(pos);
        }
        // Above FULL only sources keep a level (their own); propagation stops at FULL.
        return this.sourceLevels.getOrDefault(pos, SectionLevel.MAX_LEVEL + 1);
    }

    @SuppressWarnings("unchecked")
    public void purgeExpiredTickets(long currentTick) {
        this.currentTick = currentTick;
        while (!this.expiries.isEmpty() && this.expiries.firstLongKey() <= currentTick) {
            LongArrayList positions = this.expiries.remove(this.expiries.firstLongKey());
            for (int index = 0; index < positions.size(); index++) {
                long pos = positions.getLong(index);
                Object entry = this.tickets.get(pos);
                if (entry == null) {
                    continue;
                }
                if (entry instanceof SectionTicket<?> single) {
                    if (single.timedOut(currentTick)) {
                        this.clearSource(pos);
                    } else {
                        long timeout = single.getType().timeout();
                        if (timeout != 0L) {
                            this.scheduleExpiry(pos, Math.max(single.getCreatedTick() + timeout + 1L, currentTick + 1L));
                        }
                    }
                    continue;
                }

                ArrayList<SectionTicket<?>> list = (ArrayList<SectionTicket<?>>) entry;
                boolean removed = false;
                for (int i = list.size() - 1; i >= 0; i--) {
                    if (list.get(i).timedOut(currentTick)) {
                        list.remove(i);
                        removed = true;
                    }
                }
                if (removed) {
                    this.refreshAfterListMutation(pos, list);
                }
                // Refreshed timed tickets: come back when the earliest of them can expire.
                long next = Long.MAX_VALUE;
                for (int i = 0; i < list.size(); i++) {
                    SectionTicket<?> ticket = list.get(i);
                    long timeout = ticket.getType().timeout();
                    if (timeout != 0L) {
                        next = Math.min(next, ticket.getCreatedTick() + timeout + 1L);
                    }
                }
                if (next != Long.MAX_VALUE) {
                    this.scheduleExpiry(pos, Math.max(next, currentTick + 1L));
                }
            }
        }
    }

    public Set<Long> runAllUpdates() {
        if (!this.propagator.hasWork() && this.touched.isEmpty()) {
            return Collections.emptySet();
        }

        this.propagator.runAllUpdates();
        LongOpenHashSet changed = new LongOpenHashSet();
        for (LongIterator iterator = this.touched.iterator(); iterator.hasNext();) {
            long pos = iterator.nextLong();
            int level = this.levels.getOrDefault(pos, SectionLevel.MAX_LEVEL + 1);
            SectionHolder holder = this.holders.getSection(pos);
            boolean sourced = this.sourceLevels.containsKey(pos);
            if (holder == null) {
                if (level <= SectionLevel.FULL_SECTION_LEVEL && sourced) {
                    this.holders.getOrCreate(pos, level);
                    changed.add(pos);
                }
                continue;
            }

            if (!sourced || level > SectionLevel.FULL_SECTION_LEVEL) {
                this.holders.setLevel(pos, SectionLevel.MAX_LEVEL + 1);
                changed.add(pos);
                continue;
            }

            if (this.holders.setLevel(pos, level)) {
                changed.add(pos);
            }
        }
        this.touched.clear();
        return changed;
    }

    public Map<Long, Integer> getSourceLevels() {
        Map<Long, Integer> sources = new HashMap<>(this.sourceLevels.size());
        for (LongIterator iterator = this.sourceLevels.keySet().iterator(); iterator.hasNext();) {
            long pos = iterator.nextLong();
            sources.put(pos, this.sourceLevels.get(pos));
        }

        return Map.copyOf(sources);
    }

    public int size() {
        return this.tickets.size();
    }

    private static boolean matchesTicket(
            SectionTicket<?> ticket,
            SectionTicketType<?> type,
            int clampedLevel,
            Object key,
            boolean forceTicks) {
        return ticket.getTicketLevel() == clampedLevel
                && ticket.isForceTicks() == forceTicks
                && Objects.equals(ticket.getType(), type)
                && Objects.equals(ticket.getKey(), key);
    }

    private static int clampLevel(int level) {
        return Math.max(0, Math.min(level, SectionLevel.MAX_LEVEL));
    }

    private static int effectiveLevel(ArrayList<SectionTicket<?>> tickets) {
        int level = SectionLevel.MAX_LEVEL;
        for (int i = 0; i < tickets.size(); i++) {
            int ticketLevel = tickets.get(i).getTicketLevel();
            if (ticketLevel < level) {
                level = ticketLevel;
            }
        }

        return level;
    }
}
