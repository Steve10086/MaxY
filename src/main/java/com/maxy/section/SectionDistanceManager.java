package com.maxy.section;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

public final class SectionDistanceManager {
    private final Map<Long, TreeSet<SectionTicket<?>>> tickets = new HashMap<>();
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

    public <T> boolean addTicket(SectionTicketType<T> type, long pos, int level, T key, boolean forceTicks) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(key, "key");
        int clamped = clampLevel(level);
        SectionTicket<T> candidate = new SectionTicket<>(type, clamped, key, forceTicks);
        TreeSet<SectionTicket<?>> sectionTickets = this.tickets.computeIfAbsent(pos, ignored -> new TreeSet<>());
        SectionTicket<?> existing = sectionTickets.ceiling(candidate);
        if (existing != null && existing.compareTo(candidate) == 0) {
            existing.refreshCreatedTick(this.currentTick);
            return false;
        }

        candidate.refreshCreatedTick(this.currentTick);
        sectionTickets.add(candidate);
        this.indexTicketPosition(pos);
        if (type.timeout() != 0L) {
            this.scheduleExpiry(pos, this.currentTick + type.timeout() + 1L);
        }
        this.refreshSource(pos, sectionTickets);
        return true;
    }

    public <T> void removeTicket(SectionTicketType<T> type, long pos, int level, T key) {
        this.removeTicket(type, pos, level, key, false);
    }

    public <T> void removeTicket(SectionTicketType<T> type, long pos, int level, T key, boolean forceTicks) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(key, "key");
        TreeSet<SectionTicket<?>> sectionTickets = this.tickets.get(pos);
        if (sectionTickets == null) {
            return;
        }

        SectionTicket<T> candidate = new SectionTicket<>(type, clampLevel(level), key, forceTicks);
        if (!sectionTickets.removeIf(ticket -> ticket.equals(candidate))) {
            return;
        }

        this.refreshSource(pos, sectionTickets);
    }

    public void addTicket(long pos, int level) {
        this.addTicket(SectionTicketType.ACTIVE, pos, level, pos);
    }

    public void removeTicket(long pos) {
        TreeSet<SectionTicket<?>> sectionTickets = this.tickets.get(pos);
        if (sectionTickets == null) {
            return;
        }

        Long key = pos;
        boolean removed = sectionTickets.removeIf(ticket ->
                ticket.getType() == SectionTicketType.ACTIVE && key.equals(ticket.getKey()));
        if (!removed) {
            return;
        }

        this.refreshSource(pos, sectionTickets);
    }

    public void removeAllTickets(long pos) {
        TreeSet<SectionTicket<?>> sectionTickets = this.tickets.get(pos);
        if (sectionTickets != null) {
            sectionTickets.clear();
            this.refreshSource(pos, sectionTickets);
        }
    }

    /**
     * Removes all tickets of one type from a column using the per-chunk ticket index. This is the
     * column-unload path; it must not walk the configured height range.
     */
    public void removeTicketsForChunk(long chunkKey, SectionTicketType<?> type) {
        Objects.requireNonNull(type, "type");
        LongOpenHashSet positions = this.ticketPositionsByChunk.get(chunkKey);
        if (positions == null || positions.isEmpty()) {
            return;
        }

        LongArrayList snapshot = new LongArrayList(positions);
        for (LongIterator iterator = snapshot.iterator(); iterator.hasNext();) {
            long pos = iterator.nextLong();
            TreeSet<SectionTicket<?>> sectionTickets = this.tickets.get(pos);
            if (sectionTickets == null) {
                this.unindexTicketPosition(pos);
                continue;
            }

            if (!sectionTickets.removeIf(ticket -> ticket.getType() == type)) {
                continue;
            }

            this.refreshSource(pos, sectionTickets);
        }
    }

    /**
     * Applies a change to the tickets of {@code pos}: stores the new source level and propagates
     * the difference, as vanilla's {@code DistanceManager} does through its ticket tracker.
     */
    private void refreshSource(long pos, TreeSet<SectionTicket<?>> sectionTickets) {
        int oldLevel = this.sourceLevels.getOrDefault(pos, SectionLevel.MAX_LEVEL);
        int newLevel;
        if (sectionTickets.isEmpty()) {
            this.tickets.remove(pos);
            this.sourceLevels.remove(pos);
            this.unindexTicketPosition(pos);
            newLevel = SectionLevel.MAX_LEVEL;
        } else {
            newLevel = effectiveLevel(sectionTickets);
            this.sourceLevels.put(pos, newLevel);
        }
        // Holder creation depends on having a source, so re-evaluate even when the level is unchanged.
        this.touched.add(pos);
        if (newLevel != oldLevel) {
            this.propagator.update(pos, newLevel, newLevel < oldLevel);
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

    public boolean hasTicket(long pos, SectionTicketType<?> type) {
        Objects.requireNonNull(type, "type");
        TreeSet<SectionTicket<?>> sectionTickets = this.tickets.get(pos);
        if (sectionTickets == null) {
            return false;
        }

        for (SectionTicket<?> ticket : sectionTickets) {
            if (ticket.getType() == type) {
                return true;
            }
        }

        return false;
    }

    public int getTicketLevelAt(long pos) {
        return this.sourceLevels.getOrDefault(pos, SectionLevel.MAX_LEVEL);
    }

    public int getTicketCount(long pos) {
        TreeSet<SectionTicket<?>> sectionTickets = this.tickets.get(pos);
        return sectionTickets == null ? 0 : sectionTickets.size();
    }

    public int getLevel(long pos) {
        if (this.levels.containsKey(pos)) {
            return this.levels.get(pos);
        }
        // Above FULL only sources keep a level (their own); propagation stops at FULL.
        return this.sourceLevels.getOrDefault(pos, SectionLevel.MAX_LEVEL + 1);
    }

    public void purgeExpiredTickets(long currentTick) {
        this.currentTick = currentTick;
        while (!this.expiries.isEmpty() && this.expiries.firstLongKey() <= currentTick) {
            LongArrayList positions = this.expiries.remove(this.expiries.firstLongKey());
            for (int index = 0; index < positions.size(); index++) {
                long pos = positions.getLong(index);
                TreeSet<SectionTicket<?>> sectionTickets = this.tickets.get(pos);
                if (sectionTickets == null) {
                    continue;
                }
                if (sectionTickets.removeIf(ticket -> ticket.timedOut(currentTick))) {
                    this.refreshSource(pos, sectionTickets);
                }
                // Refreshed timed tickets: come back when the earliest of them can expire.
                long next = Long.MAX_VALUE;
                for (SectionTicket<?> ticket : sectionTickets) {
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

    private static int clampLevel(int level) {
        return Math.max(0, Math.min(level, SectionLevel.MAX_LEVEL));
    }

    private static int effectiveLevel(TreeSet<SectionTicket<?>> tickets) {
        int level = SectionLevel.MAX_LEVEL;
        for (SectionTicket<?> ticket : tickets) {
            if (ticket.getTicketLevel() < level) {
                level = ticket.getTicketLevel();
            }
        }

        return level;
    }
}
