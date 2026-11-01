package com.maxy.section;

/**
 * Access/ticking state of a section, analogous to {@code FullChunkStatus}.
 *
 * <p>Semantics are defined by an explicit {@link #getRank() rank}, not by enum ordinal.
 * The ordering is {@code INACCESSIBLE < FULL < BLOCK_TICKING < ENTITY_TICKING}.</p>
 */
public enum FullSectionStatus {
    INACCESSIBLE(0),
    FULL(1),
    BLOCK_TICKING(2),
    ENTITY_TICKING(3);

    private final int rank;

    FullSectionStatus(int rank) {
        this.rank = rank;
    }

    public int getRank() {
        return this.rank;
    }

    public boolean isOrAfter(FullSectionStatus status) {
        return this.rank >= status.rank;
    }

    public boolean isLoaded() {
        return this.rank >= FULL.rank;
    }

    public boolean isBlockTicking() {
        return this.rank >= BLOCK_TICKING.rank;
    }

    public boolean isEntityTicking() {
        return this.rank >= ENTITY_TICKING.rank;
    }
}
