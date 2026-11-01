package com.maxy.section;

import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

public final class SectionDistanceManager {
    private final Map<Long, Integer> sourceLevels = new HashMap<>();
    private final Map<Long, Integer> levels = new HashMap<>();
    private final Set<Long> dirty = new HashSet<>();

    public void addTicket(long sectionPos, int level) {
        int clamped = Math.max(0, Math.min(level, SectionLevel.MAX_LEVEL));
        Integer current = this.sourceLevels.get(sectionPos);
        if (current != null && current <= clamped) {
            return;
        }

        this.sourceLevels.put(sectionPos, clamped);
        this.dirty.add(sectionPos);
    }

    public void removeTicket(long sectionPos) {
        if (this.sourceLevels.remove(sectionPos) != null) {
            this.dirty.add(sectionPos);
        }
    }

    public int getLevel(long sectionPos) {
        Integer level = this.levels.get(sectionPos);
        return level == null ? SectionLevel.MAX_LEVEL : level;
    }

    public Set<Long> runAllUpdates() {
        if (this.dirty.isEmpty()) {
            return Collections.emptySet();
        }

        this.dirty.clear();
        Map<Long, Integer> computed = new HashMap<>();
        PriorityQueue<QueueEntry> queue = new PriorityQueue<>(Comparator.comparingInt(QueueEntry::level));

        for (Map.Entry<Long, Integer> source : this.sourceLevels.entrySet()) {
            int level = source.getValue();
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
        return Map.copyOf(this.sourceLevels);
    }

    public int size() {
        return this.sourceLevels.size();
    }

    private record QueueEntry(long pos, int level) {
    }
}
