package com.maxy.section;

import java.util.Arrays;
import java.util.function.IntFunction;

import javax.annotation.Nullable;

import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * The sections one chunk column holds, keyed by section Y: only the sections that exist, at any height, so the table
 * grows with what is loaded and not with the dimension's height, and two players at different heights of one column
 * need no common window.
 *
 * <p>The sections live in an immutable snapshot (sorted Ys and their sections) replaced as a whole when one is added
 * or removed. A reader on any thread (the light engine, generation) takes the snapshot reference once and sees either
 * the table before a change or after it, never a torn state. A section's blocks are mutated in place as before; only
 * the set changes through the snapshot.</p>
 */
public final class SectionTable {
    private static final class Snapshot {
        final int[] ys;
        final LevelChunkSection[] sections;
        final int baseY;
        final boolean contiguous;

        Snapshot(int[] ys, LevelChunkSection[] sections) {
            this.ys = ys;
            this.sections = sections;
            int len = ys.length;
            if (len > 0) {
                this.baseY = ys[0];
                // Strictly sorted unique Ys are contiguous iff last - first == length - 1.
                this.contiguous = (ys[len - 1] - this.baseY) == (len - 1);
            } else {
                this.baseY = 0;
                this.contiguous = false;
            }
        }
    }

    private static final Snapshot EMPTY = new Snapshot(new int[0], new LevelChunkSection[0]);

    private volatile Snapshot snapshot = EMPTY;

    /** The section at {@code sectionY}, or null when the column holds none there. */
    @Nullable
    public LevelChunkSection get(int sectionY) {
        Snapshot current = this.snapshot;
        if (current.contiguous) {
            int slot = sectionY - current.baseY;
            return slot >= 0 && slot < current.sections.length ? current.sections[slot] : null;
        }
        int slot = Arrays.binarySearch(current.ys, sectionY);
        return slot >= 0 ? current.sections[slot] : null;
    }

    /**
     * The section at {@code sectionY}, or the vertically nearest held section when {@code sectionY} is unloaded
     * (null only when the table is completely empty). Zero-allocation binary search on the immutable snapshot.
     */
    @Nullable
    public LevelChunkSection nearest(int sectionY) {
        Snapshot current = this.snapshot;
        int len = current.ys.length;
        if (len == 0) {
            return null;
        }
        if (current.contiguous) {
            int slot = sectionY - current.baseY;
            if (slot <= 0) {
                return current.sections[0];
            }
            if (slot >= len) {
                return current.sections[len - 1];
            }
            return current.sections[slot];
        }
        int slot = Arrays.binarySearch(current.ys, sectionY);
        if (slot >= 0) {
            return current.sections[slot];
        }
        int ins = -slot - 1;
        if (ins <= 0) {
            return current.sections[0];
        }
        if (ins >= len) {
            return current.sections[len - 1];
        }
        int belowDist = sectionY - current.ys[ins - 1];
        int aboveDist = current.ys[ins] - sectionY;
        return belowDist <= aboveDist ? current.sections[ins - 1] : current.sections[ins];
    }

    /** The section at {@code sectionY}, created by {@code factory} when the column holds none there. */
    public LevelChunkSection getOrCreate(int sectionY, IntFunction<LevelChunkSection> factory) {
        LevelChunkSection existing = this.get(sectionY);
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            existing = this.get(sectionY);
            if (existing != null) {
                return existing;
            }
            LevelChunkSection created = factory.apply(sectionY);
            this.insert(sectionY, created);
            return created;
        }
    }

    /** Sets the section at {@code sectionY}; returns the one it replaces, if any. */
    @Nullable
    public synchronized LevelChunkSection put(int sectionY, LevelChunkSection section) {
        LevelChunkSection previous = this.get(sectionY);
        if (previous == null) {
            this.insert(sectionY, section);
        } else {
            Snapshot current = this.snapshot;
            LevelChunkSection[] sections = current.sections.clone();
            sections[Arrays.binarySearch(current.ys, sectionY)] = section;
            this.snapshot = new Snapshot(current.ys, sections);
        }
        return previous;
    }

    /** Removes the section at {@code sectionY}; returns it, or null when there was none. */
    @Nullable
    public synchronized LevelChunkSection remove(int sectionY) {
        Snapshot current = this.snapshot;
        int slot = Arrays.binarySearch(current.ys, sectionY);
        if (slot < 0) {
            return null;
        }
        int length = current.ys.length;
        int[] ys = new int[length - 1];
        LevelChunkSection[] sections = new LevelChunkSection[length - 1];
        System.arraycopy(current.ys, 0, ys, 0, slot);
        System.arraycopy(current.ys, slot + 1, ys, slot, length - slot - 1);
        System.arraycopy(current.sections, 0, sections, 0, slot);
        System.arraycopy(current.sections, slot + 1, sections, slot, length - slot - 1);
        this.snapshot = new Snapshot(ys, sections);
        return current.sections[slot];
    }

    /** A table holding the same sections now; later changes to either set do not show in the other. */
    public SectionTable copy() {
        SectionTable copy = new SectionTable();
        copy.snapshot = this.snapshot;
        return copy;
    }

    /** True when {@code other} currently shares the exact same immutable snapshot (zero-copy fast path). */
    boolean sameSnapshot(SectionTable other) {
        return this.snapshot == other.snapshot;
    }

    /** Adds every section of {@code other} (this table takes the sections, it does not copy them). */
    public void putAll(SectionTable other) {
        Snapshot source = other.snapshot;
        for (int i = 0; i < source.ys.length; i++) {
            this.put(source.ys[i], source.sections[i]);
        }
    }

    public int size() {
        return this.snapshot.ys.length;
    }

    /** Visits the sections from the lowest Y up, over one snapshot: changes made meanwhile are not seen. */
    public void forEach(SectionConsumer consumer) {
        Snapshot current = this.snapshot;
        for (int i = 0; i < current.ys.length; i++) {
            consumer.accept(current.ys[i], current.sections[i]);
        }
    }

    /** The Ys of the sections, ascending (a copy). */
    public int[] ys() {
        return this.snapshot.ys.clone();
    }

    /**
     * Read-only view of the current immutable snapshot's sorted section Ys (zero-copy). Callers
     * MUST NOT mutate the returned array. Reference identity changes whenever the table changes.
     */
    public int[] rawYs() {
        return this.snapshot.ys;
    }

    /** The sections from the lowest Y up (a copy). */
    public LevelChunkSection[] sections() {
        return this.snapshot.sections.clone();
    }

    /** The highest Y holding a section that {@code filter} accepts, or {@link Integer#MIN_VALUE}. */
    public int highestMatching(java.util.function.Predicate<LevelChunkSection> filter) {
        Snapshot current = this.snapshot;
        for (int i = current.ys.length - 1; i >= 0; i--) {
            if (filter.test(current.sections[i])) {
                return current.ys[i];
            }
        }
        return Integer.MIN_VALUE;
    }

    private void insert(int sectionY, LevelChunkSection section) {
        Snapshot current = this.snapshot;
        int slot = -Arrays.binarySearch(current.ys, sectionY) - 1;
        int length = current.ys.length;
        int[] ys = new int[length + 1];
        LevelChunkSection[] sections = new LevelChunkSection[length + 1];
        System.arraycopy(current.ys, 0, ys, 0, slot);
        System.arraycopy(current.sections, 0, sections, 0, slot);
        ys[slot] = sectionY;
        sections[slot] = section;
        System.arraycopy(current.ys, slot, ys, slot + 1, length - slot);
        System.arraycopy(current.sections, slot, sections, slot + 1, length - slot);
        this.snapshot = new Snapshot(ys, sections);
    }

    @FunctionalInterface
    public interface SectionConsumer {
        void accept(int sectionY, LevelChunkSection section);
    }
}
