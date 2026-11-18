package com.maxy.section.generation;

import com.maxy.section.SectionStatus;

/**
 * Pin seam used by the scheduler to keep generated sections and dependent columns alive while a
 * scheduled generation task and its dependents are in flight.
 */
public interface SectionGenerationPinListener {
    void pinColumn(long chunkKey);

    void releaseColumn(long chunkKey);

    void pinSection(long sectionPos);

    void releaseSection(long sectionPos);

    /**
     * Called after the scheduler removes a task and all of its dependents because the request was
     * cancelled (including a source/column loss cascade). Implementations may discard generated
     * state that was produced only for the cancelled task chain. Normal completion retirement does
     * not call this hook.
     */
    default void discardSection(long sectionPos) {
    }

    /**
     * Whether a task reaching {@code status} at {@code sectionPos} publishes into a bounded
     * generated-section store. Requests whose closure contains such positions are admitted only
     * after {@link #tryReserveSections(long[])} succeeds. The default (no bounded store) admits
     * every request immediately.
     */
    default boolean occupiesWindowSlot(long sectionPos, SectionStatus status) {
        return false;
    }

    /** Reserves store slots for {@code positions}, all or nothing. */
    default boolean tryReserveSections(long[] positions) {
        return true;
    }

    /** Releases a reservation previously granted by {@link #tryReserveSections(long[])}. */
    default void releaseReservedSections(long[] positions) {
    }

    /** Adds {@code delta} demand for positions a request still waiting for admission needs. */
    default void demandSections(long[] positions, int delta) {
    }

    static SectionGenerationPinListener none() {
        return new SectionGenerationPinListener() {
            @Override
            public void pinColumn(long chunkKey) {
            }

            @Override
            public void releaseColumn(long chunkKey) {
            }

            @Override
            public void pinSection(long sectionPos) {
            }

            @Override
            public void releaseSection(long sectionPos) {
            }
        };
    }
}
