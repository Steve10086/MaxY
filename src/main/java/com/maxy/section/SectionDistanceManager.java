package com.maxy.section;

import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;

public final class SectionDistanceManager {
    private final Map<Long, TreeSet<SectionTicket<?>>> tickets = new HashMap<>();
    private final Map<Long, Integer> levels = new HashMap<>();
    private final Set<Long> dirty = new HashSet<>();
    private long currentTick;

    public <T> void addTicket(SectionTicketType<T> type, long pos, int level, T key) {
        this.addTicket(type, pos, level, key, false);
    }

    public <T> void addTicket(SectionTicketType<T> type, long pos, int level, T key, boolean forceTicks) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(key, "key");
        int clamped = clampLevel(level);
        SectionTicket<T> candidate = new SectionTicket<>(type, clamped, key, forceTicks);
        TreeSet<SectionTicket<?>> sectionTickets = this.tickets.computeIfAbsent(pos, ignored -> new TreeSet<>());
        SectionTicket<?> existing = sectionTickets.ceiling(candidate);
        if (existing != null && existing.compareTo(candidate) == 0) {
            existing.refreshCreatedTick(this.currentTick);
            return;
        }

        candidate.refreshCreatedTick(this.currentTick);
        sectionTickets.add(candidate);
        this.dirty.add(pos);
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
        }
        this.dirty.add(pos);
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
        }
        this.dirty.add(pos);
    }

    public void removeAllTickets(long pos) {
        if (this.tickets.remove(pos) != null) {
            this.dirty.add(pos);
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
        TreeSet<SectionTicket<?>> sectionTickets = this.tickets.get(pos);
        return sectionTickets == null ? SectionLevel.MAX_LEVEL : effectiveLevel(sectionTickets);
    }

    public int getTicketCount(long pos) {
        TreeSet<SectionTicket<?>> sectionTickets = this.tickets.get(pos);
        return sectionTickets == null ? 0 : sectionTickets.size();
    }

    public int getLevel(long pos) {
        Integer level = this.levels.get(pos);
        return level == null ? SectionLevel.MAX_LEVEL : level;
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

            this.dirty.add(entry.getKey());
            if (sectionTickets.isEmpty()) {
                iterator.remove();
            }
        }
    }

    public Set<Long> runAllUpdates() {
        if (this.dirty.isEmpty()) {
            return Collections.emptySet();
        }

        this.dirty.clear();
        Map<Long, Integer> computed = new HashMap<>();
        PriorityQueue<QueueEntry> queue = new PriorityQueue<>(Comparator.comparingInt(QueueEntry::level));

        for (Map.Entry<Long, TreeSet<SectionTicket<?>>> source : this.tickets.entrySet()) {
            int level = effectiveLevel(source.getValue());
            computed.put(source.getKey(), level);
            queue.add(new QueueEntry(source.getKey(), level));
        }

        while (!queue.isEmpty()) {
            QueueEntry entry = queue.poll();
            Integer best = computed.get(entry.pos());
            if (best == null || best < entry.level()) {
                continue;
            }

            int neighborLevel = entry.level() + 1;
            if (neighborLevel > SectionLevel.MAX_LEVEL) {
                continue;
            }

            int x = SectionPosKey.x(entry.pos());
            int y = SectionPosKey.y(entry.pos());
            int z = SectionPosKey.z(entry.pos());

            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }

                        long neighbor = SectionPosKey.asLong(x + dx, y + dy, z + dz);
                        Integer known = computed.get(neighbor);
                        if (known == null || neighborLevel < known) {
                            computed.put(neighbor, neighborLevel);
                            queue.add(new QueueEntry(neighbor, neighborLevel));
                        }
                    }
                }
            }
        }

        Set<Long> changed = new HashSet<>();
        for (Map.Entry<Long, Integer> entry : computed.entrySet()) {
            Integer old = this.levels.get(entry.getKey());
            if (old == null || !old.equals(entry.getValue())) {
                changed.add(entry.getKey());
            }
        }

        for (Long pos : this.levels.keySet()) {
            if (!computed.containsKey(pos)) {
                changed.add(pos);
            }
        }

        this.levels.clear();
        this.levels.putAll(computed);
        return changed;
    }

    public Map<Long, Integer> getSourceLevels() {
        Map<Long, Integer> sources = new HashMap<>();
        for (Map.Entry<Long, TreeSet<SectionTicket<?>>> entry : this.tickets.entrySet()) {
            sources.put(entry.getKey(), effectiveLevel(entry.getValue()));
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

    private record QueueEntry(long pos, int level) {
    }
}
