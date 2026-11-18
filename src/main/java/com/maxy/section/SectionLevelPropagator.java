package com.maxy.section;

import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;

/**
 * Incremental min-level propagation over the 26-neighbourhood of section positions.
 *
 * <p>A port of vanilla's {@code DynamicGraphMinFixedPoint} + {@code LeveledPriorityQueue} as
 * specialised by {@code net.minecraft.server.level.SectionTracker} (the POI section tracker),
 * kept free of Minecraft classes so it runs in plain unit tests. A position's level is
 * {@code min(source level, neighbour level + 1)}, clamped to {@code levelCount - 1}; a source
 * change only re-evaluates the positions whose level it actually changes, instead of rebuilding
 * every ticket's neighbourhood.</p>
 */
abstract class SectionLevelPropagator {
    static final long SOURCE = Long.MAX_VALUE;
    private static final int NO_COMPUTED_LEVEL = 255;

    protected final int levelCount;
    private final LongLinkedOpenHashSet[] queues;
    private int firstQueuedLevel;
    private final Long2ByteMap computedLevels = new Long2ByteOpenHashMap();

    protected SectionLevelPropagator(int levelCount) {
        if (levelCount >= 254) {
            throw new IllegalArgumentException("Level count must be < 254.");
        }
        this.levelCount = levelCount;
        this.queues = new LongLinkedOpenHashSet[levelCount];
        for (int i = 0; i < levelCount; i++) {
            this.queues[i] = new LongLinkedOpenHashSet();
        }
        this.firstQueuedLevel = levelCount;
        this.computedLevels.defaultReturnValue((byte) -1);
    }

    /** The source level of {@code pos} ({@code levelCount - 1} or more when it has none). */
    protected abstract int getLevelFromSource(long pos);

    protected abstract int getLevel(long pos);

    protected abstract void setLevel(long pos, int level);

    /** The source level of {@code pos} changed to {@code level}. */
    public final void update(long pos, int level, boolean isDecreasing) {
        this.checkEdge(SOURCE, pos, level, isDecreasing);
    }

    public final boolean hasWork() {
        return this.firstQueuedLevel < this.levelCount;
    }

    public final void runAllUpdates() {
        while (this.hasWork()) {
            long pos = this.removeFirstQueued();
            int current = clamp(this.getLevel(pos), 0, this.levelCount - 1);
            int computed = this.computedLevels.remove(pos) & 255;
            if (computed < current) {
                this.setLevel(pos, computed);
                this.checkNeighborsAfterUpdate(pos, computed, true);
            } else if (computed > current) {
                this.setLevel(pos, this.levelCount - 1);
                if (computed != this.levelCount - 1) {
                    this.enqueue(pos, this.calculatePriority(this.levelCount - 1, computed));
                    this.computedLevels.put(pos, (byte) computed);
                }
                this.checkNeighborsAfterUpdate(pos, current, false);
            }
        }
    }

    private void checkNeighborsAfterUpdate(long pos, int level, boolean isDecreasing) {
        if (!isDecreasing || level < this.levelCount - 2) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        long neighbor = SectionPosKey.offset(pos, dx, dy, dz);
                        if (neighbor != pos) {
                            this.checkNeighbor(pos, neighbor, level, isDecreasing);
                        }
                    }
                }
            }
        }
    }

    private int getComputedLevel(long pos, long excludedSourcePos, int level) {
        int result = level;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    long neighbor = SectionPosKey.offset(pos, dx, dy, dz);
                    if (neighbor == pos) {
                        neighbor = SOURCE;
                    }
                    if (neighbor != excludedSourcePos) {
                        int candidate = this.computeLevelFromNeighbor(neighbor, pos, this.getLevel(neighbor));
                        if (result > candidate) {
                            result = candidate;
                        }
                        if (result == 0) {
                            return result;
                        }
                    }
                }
            }
        }
        return result;
    }

    private int computeLevelFromNeighbor(long startPos, long endPos, int startLevel) {
        return startPos == SOURCE ? this.getLevelFromSource(endPos) : startLevel + 1;
    }

    private int calculatePriority(int oldLevel, int newLevel) {
        return Math.min(Math.min(oldLevel, newLevel), this.levelCount - 1);
    }

    private void checkEdge(long fromPos, long toPos, int newLevel, boolean isDecreasing) {
        this.checkEdge(fromPos, toPos, newLevel, this.getLevel(toPos),
                this.computedLevels.get(toPos) & 255, isDecreasing);
    }

    private void checkEdge(long fromPos, long toPos, int newLevel, int previousLevel, int propagationLevel,
            boolean isDecreasing) {
        if (toPos == SOURCE) {
            return;
        }
        newLevel = clamp(newLevel, 0, this.levelCount - 1);
        previousLevel = clamp(previousLevel, 0, this.levelCount - 1);
        boolean notQueued = propagationLevel == NO_COMPUTED_LEVEL;
        if (notQueued) {
            propagationLevel = previousLevel;
        }

        int level = isDecreasing
                ? Math.min(propagationLevel, newLevel)
                : clamp(this.getComputedLevel(toPos, fromPos, newLevel), 0, this.levelCount - 1);
        int oldPriority = this.calculatePriority(previousLevel, propagationLevel);
        if (previousLevel != level) {
            int newPriority = this.calculatePriority(previousLevel, level);
            if (oldPriority != newPriority && !notQueued) {
                this.dequeue(toPos, oldPriority, newPriority);
            }
            this.enqueue(toPos, newPriority);
            this.computedLevels.put(toPos, (byte) level);
        } else if (!notQueued) {
            this.dequeue(toPos, oldPriority, this.levelCount);
            this.computedLevels.remove(toPos);
        }
    }

    private void checkNeighbor(long fromPos, long toPos, int sourceLevel, boolean isDecreasing) {
        int queued = this.computedLevels.get(toPos) & 255;
        int propagated = clamp(this.computeLevelFromNeighbor(fromPos, toPos, sourceLevel), 0, this.levelCount - 1);
        if (isDecreasing) {
            this.checkEdge(fromPos, toPos, propagated, this.getLevel(toPos), queued, true);
        } else {
            boolean notQueued = queued == NO_COMPUTED_LEVEL;
            int expected = notQueued ? clamp(this.getLevel(toPos), 0, this.levelCount - 1) : queued;
            if (propagated == expected) {
                this.checkEdge(fromPos, toPos, this.levelCount - 1,
                        notQueued ? expected : this.getLevel(toPos), queued, false);
            }
        }
    }

    // LeveledPriorityQueue

    private long removeFirstQueued() {
        LongLinkedOpenHashSet queue = this.queues[this.firstQueuedLevel];
        long pos = queue.removeFirstLong();
        if (queue.isEmpty()) {
            this.checkFirstQueuedLevel(this.levelCount);
        }
        return pos;
    }

    private void dequeue(long pos, int levelIndex, int endIndex) {
        LongLinkedOpenHashSet queue = this.queues[levelIndex];
        queue.remove(pos);
        if (queue.isEmpty() && this.firstQueuedLevel == levelIndex) {
            this.checkFirstQueuedLevel(endIndex);
        }
    }

    private void enqueue(long pos, int levelIndex) {
        this.queues[levelIndex].add(pos);
        if (this.firstQueuedLevel > levelIndex) {
            this.firstQueuedLevel = levelIndex;
        }
    }

    private void checkFirstQueuedLevel(int endLevelIndex) {
        int start = this.firstQueuedLevel;
        this.firstQueuedLevel = endLevelIndex;
        for (int level = start + 1; level < endLevelIndex; level++) {
            if (!this.queues[level].isEmpty()) {
                this.firstQueuedLevel = level;
                break;
            }
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
