package com.maxy.section;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * Explicit post-FEATURES exposure lifecycle for generated sections.
 *
 * <p>A generated section that has reached FEATURES is not exposed as FULL immediately. It advances
 * through {@code FEATURES -> INITIALIZE_LIGHT -> LIGHT -> SPAWN -> FULL}. The LIGHT stage is the
 * only stage that can remain pending across ticks: section terrain may already be installed in the
 * owning {@code LevelChunk}, but the holder/data status stays below FULL and network delivery waits
 * until light work is ready. SPAWN is an explicit no-op barrier because section materialization has
 * no section-level mob-spawn work; original-mob spawning remains a column/vanilla stage. FULL is the
 * only stage that makes the section READY, marks holder/data FULL, and queues network delivery.</p>
 *
 * <p>Entries are kept in insertion order so multi-section light progress is deterministic. Entries
 * are removed on dematerialization, column unload, and level close. The tracker has no static state
 * and no Minecraft dependency.</p>
 */
public final class GeneratedSectionLifecycle {
    public enum Stage {
        FEATURES(SectionStatus.FEATURES),
        INITIALIZE_LIGHT(SectionStatus.INITIALIZE_LIGHT),
        LIGHT(SectionStatus.LIGHT),
        SPAWN(SectionStatus.SPAWN),
        FULL(SectionStatus.FULL);

        private final SectionStatus status;

        Stage(SectionStatus status) {
            this.status = status;
        }

        public SectionStatus status() {
            return this.status;
        }

        @Nullable
        public Stage next() {
            return switch (this) {
                case FEATURES -> INITIALIZE_LIGHT;
                case INITIALIZE_LIGHT -> LIGHT;
                case LIGHT -> SPAWN;
                case SPAWN -> FULL;
                case FULL -> null;
            };
        }
    }

    public record Metrics(
            int trackedSections,
            int fullSections,
            int lightWaitingSections,
            long fullTransitions) {
    }

    private final Long2ObjectLinkedOpenHashMap<Entry> entries = new Long2ObjectLinkedOpenHashMap<>();
    // Indexes so per-tick light polling and column unload do not walk every generated section.
    private final LongLinkedOpenHashSet lightWaiting = new LongLinkedOpenHashSet();
    private final Long2ObjectOpenHashMap<LongOpenHashSet> byColumn = new Long2ObjectOpenHashMap<>();
    private long fullTransitions;

    private void track(long pos, Entry entry) {
        if (this.entries.put(pos, entry) == null) {
            this.byColumn.computeIfAbsent(SectionPosKey.chunkKey(pos), ignored -> new LongOpenHashSet()).add(pos);
        }
        this.lightWaiting.remove(pos);
    }

    /**
     * Starts tracking a generated section at FEATURES. Repeated calls keep the existing stage.
     */
    public synchronized Stage begin(long pos) {
        Entry entry = this.entries.get(pos);
        if (entry == null) {
            entry = new Entry();
            this.track(pos, entry);
        }

        return entry.stage;
    }

    /**
     * Restarts tracking at FEATURES when a different generated section is published for the same
     * position.
     */
    public synchronized Stage restart(long pos) {
        this.track(pos, new Entry());
        return Stage.FEATURES;
    }

    @Nullable
    public synchronized Stage stage(long pos) {
        Entry entry = this.entries.get(pos);
        return entry == null ? null : entry.stage;
    }

    public synchronized boolean isFull(long pos) {
        Entry entry = this.entries.get(pos);
        return entry != null && entry.stage == Stage.FULL;
    }

    public synchronized boolean isLightWaiting(long pos) {
        Entry entry = this.entries.get(pos);
        return entry != null && entry.stage == Stage.LIGHT;
    }

    /**
     * Completes the expected current stage and advances to its successor.
     *
     * @throws IllegalStateException when the section is not tracked or the expected stage is not
     *         the current stage
     */
    public synchronized Stage complete(long pos, Stage expected) {
        Objects.requireNonNull(expected, "expected");
        Entry entry = this.entries.get(pos);
        if (entry == null) {
            throw new IllegalStateException("No generated section lifecycle at " + pos);
        }

        if (entry.stage != expected) {
            throw new IllegalStateException(
                    "Expected generated section stage " + expected + " at " + pos
                            + " but was " + entry.stage);
        }

        Stage next = expected.next();
        if (next == null) {
            throw new IllegalStateException("FULL is the terminal generated section stage at " + pos);
        }

        entry.stage = next;
        entry.trace.add(next);
        if (next == Stage.LIGHT) {
            this.lightWaiting.add(pos);
        } else if (expected == Stage.LIGHT) {
            this.lightWaiting.remove(pos);
        }
        if (next == Stage.FULL) {
            this.fullTransitions++;
        }

        return next;
    }

    /**
     * The recorded stage order for a section, including FEATURES and every completed transition.
     */
    public synchronized List<Stage> trace(long pos) {
        Entry entry = this.entries.get(pos);
        return entry == null ? List.of() : List.copyOf(entry.trace);
    }

    /** Sections waiting at LIGHT, in the order they reached it. */
    public synchronized LongArrayList lightWaitingPositions() {
        return new LongArrayList(this.lightWaiting);
    }

    public synchronized boolean hasLightWaitingSections() {
        return !this.lightWaiting.isEmpty();
    }

    public synchronized int remove(long pos) {
        if (this.entries.remove(pos) == null) {
            return 0;
        }
        this.lightWaiting.remove(pos);
        long chunkKey = SectionPosKey.chunkKey(pos);
        LongOpenHashSet column = this.byColumn.get(chunkKey);
        if (column != null && column.remove(pos) && column.isEmpty()) {
            this.byColumn.remove(chunkKey);
        }
        return 1;
    }

    public synchronized int discardColumn(long chunkKey) {
        LongOpenHashSet column = this.byColumn.remove(chunkKey);
        if (column == null) {
            return 0;
        }
        for (LongIterator iterator = column.iterator(); iterator.hasNext();) {
            long pos = iterator.nextLong();
            this.entries.remove(pos);
            this.lightWaiting.remove(pos);
        }
        return column.size();
    }

    public synchronized void clear() {
        this.entries.clear();
        this.lightWaiting.clear();
        this.byColumn.clear();
        this.fullTransitions = 0L;
    }

    public synchronized int size() {
        return this.entries.size();
    }

    public synchronized Metrics metrics() {
        int full = 0;
        int lightWaiting = 0;
        for (Entry entry : this.entries.values()) {
            if (entry.stage == Stage.FULL) {
                full++;
            } else if (entry.stage == Stage.LIGHT) {
                lightWaiting++;
            }
        }

        return new Metrics(this.entries.size(), full, lightWaiting, this.fullTransitions);
    }

    private static final class Entry {
        private Stage stage = Stage.FEATURES;
        private final List<Stage> trace = new ArrayList<>(List.of(Stage.FEATURES));
    }
}
