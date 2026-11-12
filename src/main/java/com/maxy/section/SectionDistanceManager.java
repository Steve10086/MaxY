package com.maxy.section;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

public final class SectionDistanceManager {
    private static final int[] NEIGHBOR_DX = new int[26];
    private static final int[] NEIGHBOR_DY = new int[26];
    private static final int[] NEIGHBOR_DZ = new int[26];

    static {
        int index = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }

                    NEIGHBOR_DX[index] = dx;
                    NEIGHBOR_DY[index] = dy;
                    NEIGHBOR_DZ[index] = dz;
                    index++;
                }
            }
        }
    }

    private final Map<Long, TreeSet<SectionTicket<?>>> tickets = new HashMap<>();
    private final Long2ObjectOpenHashMap<LongOpenHashSet> ticketPositionsByChunk = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap sourceLevels = new Long2IntOpenHashMap();
    private final Long2IntOpenHashMap levels = new Long2IntOpenHashMap();
    private final Long2IntOpenHashMap computed = new Long2IntOpenHashMap();
    private final LongArrayList[] bfsQueues = new LongArrayList[SectionLevel.MAX_LEVEL + 1];
    private final SectionMap holders;
    private final Set<Long> dirty = new HashSet<>();
    private final LongOpenHashSet computedPositions = new LongOpenHashSet();
    private boolean shrinkPossible;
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
        this.sourceLevels.put(pos, effectiveLevel(sectionTickets));
        this.dirty.add(pos);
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

        if (sectionTickets.isEmpty()) {
            this.tickets.remove(pos);
            this.sourceLevels.remove(pos);
            this.unindexTicketPosition(pos);
        } else {
            this.sourceLevels.put(pos, effectiveLevel(sectionTickets));
        }
        this.dirty.add(pos);
        this.shrinkPossible = true;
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

        if (sectionTickets.isEmpty()) {
            this.tickets.remove(pos);
            this.sourceLevels.remove(pos);
            this.unindexTicketPosition(pos);
        } else {
            this.sourceLevels.put(pos, effectiveLevel(sectionTickets));
        }
        this.dirty.add(pos);
        this.shrinkPossible = true;
    }

    public void removeAllTickets(long pos) {
        if (this.tickets.remove(pos) != null) {
            this.sourceLevels.remove(pos);
            this.unindexTicketPosition(pos);
            this.dirty.add(pos);
            this.shrinkPossible = true;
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

            if (sectionTickets.isEmpty()) {
                this.tickets.remove(pos);
                this.sourceLevels.remove(pos);
                this.unindexTicketPosition(pos);
            } else {
                this.sourceLevels.put(pos, effectiveLevel(sectionTickets));
            }
            this.dirty.add(pos);
            this.shrinkPossible = true;
        }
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
        return this.levels.getOrDefault(pos, SectionLevel.MAX_LEVEL + 1);
    }

    public void purgeExpiredTickets(long currentTick) {
        this.currentTick = currentTick;
        Iterator<Map.Entry<Long, TreeSet<SectionTicket<?>>>> iterator = this.tickets.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, TreeSet<SectionTicket<?>>> entry = iterator.next();
            TreeSet<SectionTicket<?>> sectionTickets = entry.getValue();
            if (!sectionTickets.removeIf(ticket -> ticket.timedOut(currentTick))) {
                continue;
            }

            long pos = entry.getKey();
            this.dirty.add(pos);
            this.shrinkPossible = true;
            if (sectionTickets.isEmpty()) {
                this.sourceLevels.remove(pos);
                this.unindexTicketPosition(pos);
                iterator.remove();
            } else {
                this.sourceLevels.put(pos, effectiveLevel(sectionTickets));
            }
        }
    }

    public Set<Long> runAllUpdates() {
        if (this.dirty.isEmpty()) {
            return Collections.emptySet();
        }

        this.dirty.clear();
        this.computed.clear();
        for (LongArrayList queue : this.bfsQueues) {
            if (queue != null) {
                queue.clear();
            }
        }

        for (Map.Entry<Long, TreeSet<SectionTicket<?>>> source : this.tickets.entrySet()) {
            long pos = source.getKey();
            int level = this.sourceLevels.getOrDefault(pos, SectionLevel.MAX_LEVEL);
            this.computed.put(pos, level);
            if (level <= SectionLevel.FULL_SECTION_LEVEL) {
                if (this.bfsQueues[level] == null) {
                    this.bfsQueues[level] = new LongArrayList();
                }
                this.bfsQueues[level].add(pos);
            }
        }

        for (int level = 0; level <= SectionLevel.FULL_SECTION_LEVEL; level++) {
            LongArrayList queue = this.bfsQueues[level];
            if (queue == null) {
                continue;
            }

            int neighborLevel = level + 1;
            if (neighborLevel > SectionLevel.FULL_SECTION_LEVEL) {
                continue;
            }

            for (int index = 0; index < queue.size(); index++) {
                long pos = queue.getLong(index);
                if (this.computed.get(pos) != level) {
                    continue;
                }

                int x = SectionPosKey.x(pos);
                int y = SectionPosKey.y(pos);
                int z = SectionPosKey.z(pos);

                for (int neighborIndex = 0; neighborIndex < NEIGHBOR_DX.length; neighborIndex++) {
                    long neighbor = SectionPosKey.asLong(
                            x + NEIGHBOR_DX[neighborIndex],
                            y + NEIGHBOR_DY[neighborIndex],
                            z + NEIGHBOR_DZ[neighborIndex]);
                    int known = this.computed.getOrDefault(neighbor, Integer.MAX_VALUE);
                    if (neighborLevel < known) {
                        this.computed.put(neighbor, neighborLevel);
                        if (this.bfsQueues[neighborLevel] == null) {
                            this.bfsQueues[neighborLevel] = new LongArrayList();
                        }
                        this.bfsQueues[neighborLevel].add(neighbor);
                    }
                }
            }
        }

        LongOpenHashSet changed = new LongOpenHashSet();
        for (LongIterator iterator = this.computed.keySet().iterator(); iterator.hasNext();) {
            long pos = iterator.nextLong();
            int level = this.computed.get(pos);
            this.levels.put(pos, level);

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

        if (this.shrinkPossible) {
            for (LongIterator iterator = this.computedPositions.iterator(); iterator.hasNext();) {
                long pos = iterator.nextLong();
                if (this.computed.containsKey(pos)) {
                    continue;
                }

                this.levels.remove(pos);
                SectionHolder holder = this.holders.getSection(pos);
                if (holder != null) {
                    this.holders.setLevel(pos, SectionLevel.MAX_LEVEL + 1);
                    changed.add(pos);
                }
            }
            this.shrinkPossible = false;
        }

        this.computedPositions.clear();
        this.computedPositions.addAll(this.computed.keySet());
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
