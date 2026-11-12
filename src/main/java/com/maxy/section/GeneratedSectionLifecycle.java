package com.maxy.section;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;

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
    private long fullTransitions;

    /**
     * Starts tracking a generated section at FEATURES. Repeated calls keep the existing stage.
     */
    public synchronized Stage begin(long pos) {
        Entry entry = this.entries.get(pos);
        if (entry == null) {
            entry = new Entry();
            this.entries.put(pos, entry);
        }

        return entry.stage;
    }

    /**
     * Restarts tracking at FEATURES when a different generated section is published for the same
     * position.
     */
    public synchronized Stage restart(long pos) {
        this.entries.put(pos, new Entry());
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

    public synchronized LongArrayList lightWaitingPositions() {
        LongArrayList positions = new LongArrayList();
        LongIterator iterator = this.entries.keySet().iterator();
        while (iterator.hasNext()) {
            long pos = iterator.nextLong();
            if (this.entries.get(pos).stage == Stage.LIGHT) {
                positions.add(pos);
            }
        }

        return positions;
    }

    public synchronized boolean hasLightWaitingSections() {
        for (Entry entry : this.entries.values()) {
            if (entry.stage == Stage.LIGHT) {
                return true;
            }
        }

        return false;
    }

    public synchronized int remove(long pos) {
        return this.entries.remove(pos) == null ? 0 : 1;
    }

    public synchronized int discardColumn(long chunkKey) {
        int removed = 0;
        LongIterator iterator = this.entries.keySet().iterator();
        while (iterator.hasNext()) {
            long pos = iterator.nextLong();
            if (SectionPosKey.chunkKey(pos) == chunkKey) {
                iterator.remove();
                removed++;
            }
        }

        return removed;
    }

    public synchronized void clear() {
        this.entries.clear();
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
