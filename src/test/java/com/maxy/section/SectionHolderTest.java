package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

class SectionHolderTest {
    private static final long POS = SectionPosKey.asLong(3, -2, 7);

    @Test
    void initialStateIsUnloaded() {
        SectionHolder holder = new SectionHolder(POS);

        assertEquals(POS, holder.getPos());
        assertEquals(SectionLevel.MAX_LEVEL + 1, holder.getTicketLevel());
        assertEquals(SectionLevel.MAX_LEVEL + 1, holder.getQueueLevel());
        assertSame(SectionStatus.EMPTY, holder.getPersistedStatus());
        assertSame(FullSectionStatus.INACCESSIBLE, holder.getFullStatus());
        assertEquals(0, holder.getReferenceCount());
        assertFalse(holder.isLoaded());
        assertFalse(holder.isInLevelGraph());
        assertFalse(holder.isDataLevel());
        assertFalse(holder.hasGenerationFuture());
        assertNull(holder.getSectionIfPresent());
        assertNull(holder.getFuture(SectionStatus.FULL));
    }

    @Test
    void levelRowPredicatesFollowTheGraphAndDataBoundaries() {
        SectionHolder dataHolder = new SectionHolder(POS, SectionLevel.FULL_SECTION_LEVEL);
        assertTrue(dataHolder.isInLevelGraph());
        assertTrue(dataHolder.isDataLevel());

        SectionHolder shellHolder = new SectionHolder(POS, SectionLevel.FULL_SECTION_LEVEL + 1);
        assertTrue(shellHolder.isInLevelGraph());
        assertFalse(shellHolder.isDataLevel());

        SectionHolder maxHolder = new SectionHolder(POS, SectionLevel.MAX_LEVEL);
        assertTrue(maxHolder.isInLevelGraph());
        assertFalse(maxHolder.isDataLevel());

        SectionHolder recycledHolder = new SectionHolder(POS, SectionLevel.MAX_LEVEL + 1);
        assertFalse(recycledHolder.isInLevelGraph());
        assertFalse(recycledHolder.isDataLevel());
    }

    @Test
    void ticketLevelDrivesFullStatusAndLoadState() {
        SectionHolder holder = new SectionHolder(POS, SectionLevel.FULL_SECTION_LEVEL);

        assertSame(FullSectionStatus.FULL, holder.getFullStatus());
        assertTrue(holder.isLoaded());

        holder.setTicketLevel(SectionLevel.BLOCK_TICKING_LEVEL);
        assertSame(FullSectionStatus.BLOCK_TICKING, holder.getFullStatus());

        holder.setTicketLevel(SectionLevel.ENTITY_TICKING_LEVEL);
        assertSame(FullSectionStatus.ENTITY_TICKING, holder.getFullStatus());

        holder.setTicketLevel(SectionLevel.MAX_LEVEL + 1);
        assertSame(FullSectionStatus.INACCESSIBLE, holder.getFullStatus());
        assertFalse(holder.isLoaded());

        holder.setQueueLevel(SectionLevel.BLOCK_TICKING_LEVEL);
        assertEquals(SectionLevel.BLOCK_TICKING_LEVEL, holder.getQueueLevel());
    }

    @Test
    void ticketLevelBoundariesMapToFullStatus() {
        assertSame(FullSectionStatus.ENTITY_TICKING, new SectionHolder(POS, 0).getFullStatus());
        assertSame(FullSectionStatus.ENTITY_TICKING,
                new SectionHolder(POS, SectionLevel.ENTITY_TICKING_LEVEL).getFullStatus());
        assertSame(FullSectionStatus.BLOCK_TICKING,
                new SectionHolder(POS, SectionLevel.ENTITY_TICKING_LEVEL + 1).getFullStatus());
        assertSame(FullSectionStatus.BLOCK_TICKING,
                new SectionHolder(POS, SectionLevel.BLOCK_TICKING_LEVEL).getFullStatus());
        assertSame(FullSectionStatus.FULL,
                new SectionHolder(POS, SectionLevel.BLOCK_TICKING_LEVEL + 1).getFullStatus());
        assertSame(FullSectionStatus.FULL,
                new SectionHolder(POS, SectionLevel.FULL_SECTION_LEVEL).getFullStatus());
        assertSame(FullSectionStatus.INACCESSIBLE,
                new SectionHolder(POS, SectionLevel.FULL_SECTION_LEVEL + 1).getFullStatus());
        assertSame(FullSectionStatus.INACCESSIBLE,
                new SectionHolder(POS, SectionLevel.MAX_LEVEL).getFullStatus());
        assertSame(FullSectionStatus.INACCESSIBLE,
                new SectionHolder(POS, SectionLevel.MAX_LEVEL + 1).getFullStatus());
    }

    @Test
    void isFullStatusAtLeastComparesRanks() {
        SectionHolder full = new SectionHolder(POS, SectionLevel.FULL_SECTION_LEVEL);
        assertTrue(full.isFullStatusAtLeast(FullSectionStatus.INACCESSIBLE));
        assertTrue(full.isFullStatusAtLeast(FullSectionStatus.FULL));
        assertFalse(full.isFullStatusAtLeast(FullSectionStatus.BLOCK_TICKING));
        assertFalse(full.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING));

        SectionHolder block = new SectionHolder(POS, SectionLevel.BLOCK_TICKING_LEVEL);
        assertTrue(block.isFullStatusAtLeast(FullSectionStatus.FULL));
        assertTrue(block.isFullStatusAtLeast(FullSectionStatus.BLOCK_TICKING));
        assertFalse(block.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING));

        SectionHolder entity = new SectionHolder(POS, SectionLevel.ENTITY_TICKING_LEVEL);
        assertTrue(entity.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING));

        SectionHolder inaccessible = new SectionHolder(POS, SectionLevel.MAX_LEVEL + 1);
        assertTrue(inaccessible.isFullStatusAtLeast(FullSectionStatus.INACCESSIBLE));
        assertFalse(inaccessible.isFullStatusAtLeast(FullSectionStatus.FULL));

        assertThrows(NullPointerException.class, () -> full.isFullStatusAtLeast(null));
    }

    @Test
    void persistedStatusStartsEmptyAndCanAdvance() {
        SectionHolder holder = new SectionHolder(POS);

        holder.setPersistedStatus(SectionStatus.BIOMES);
        assertSame(SectionStatus.BIOMES, holder.getPersistedStatus());

        holder.setPersistedStatus(SectionStatus.FULL);
        assertSame(SectionStatus.FULL, holder.getPersistedStatus());
        assertThrows(NullPointerException.class, () -> holder.setPersistedStatus(null));
    }

    @Test
    void futuresAreAllocatedLazilyOnFirstWrite() {
        SectionHolder holder = new SectionHolder(POS);

        assertNull(holder.getFuture(SectionStatus.EMPTY));
        assertNull(holder.getFuture(SectionStatus.FULL));
        assertFalse(holder.hasGenerationFuture());

        holder.setFuture(
                SectionStatus.FULL,
                CompletableFuture.completedFuture(SectionResult.error("not generated")));

        assertTrue(holder.hasGenerationFuture());
        assertNull(holder.getFuture(SectionStatus.EMPTY));

        holder.setFuture(SectionStatus.FULL, null);

        assertFalse(holder.hasGenerationFuture());
        assertNull(holder.getFuture(SectionStatus.FULL));
    }

    @Test
    void completedFuturesExposeTheHighestAccessibleSection() {
        SectionHolder holder = new SectionHolder(POS);
        TestAccess featuresAccess = new TestAccess(POS, SectionStatus.FEATURES, false);
        TestAccess fullAccess = new TestAccess(POS, SectionStatus.FULL, false);
        CompletableFuture<SectionResult<SectionAccess>> featuresFuture =
                CompletableFuture.completedFuture(SectionResult.of(featuresAccess));
        CompletableFuture<SectionResult<SectionAccess>> fullFuture =
                CompletableFuture.completedFuture(SectionResult.of(fullAccess));

        holder.setFuture(SectionStatus.FEATURES, featuresFuture);
        assertSame(featuresFuture, holder.getFuture(SectionStatus.FEATURES));
        assertSame(featuresAccess, holder.getSectionIfPresent());

        holder.setFuture(SectionStatus.FULL, fullFuture);
        assertSame(fullAccess, holder.getSectionIfPresent());

        holder.setFuture(SectionStatus.FULL, new CompletableFuture<>());
        assertSame(featuresAccess, holder.getSectionIfPresent());
    }

    @Test
    void failedAndExceptionalFuturesFallBackToLowerStatuses() {
        SectionHolder holder = new SectionHolder(POS);
        TestAccess featuresAccess = new TestAccess(POS, SectionStatus.FEATURES, false);
        CompletableFuture<SectionResult<SectionAccess>> featuresFuture =
                CompletableFuture.completedFuture(SectionResult.of(featuresAccess));
        CompletableFuture<SectionResult<SectionAccess>> failedFuture =
                CompletableFuture.completedFuture(SectionResult.error("generation failed"));
        CompletableFuture<SectionResult<SectionAccess>> exceptionalFuture = new CompletableFuture<>();

        exceptionalFuture.completeExceptionally(new IllegalStateException("boom"));
        holder.setFuture(SectionStatus.FEATURES, featuresFuture);
        holder.setFuture(SectionStatus.FULL, failedFuture);

        assertSame(featuresAccess, holder.getSectionIfPresent());

        holder.setFuture(SectionStatus.FULL, exceptionalFuture);
        assertSame(featuresAccess, holder.getSectionIfPresent());
    }

    @Test
    void referencesAreCountedAndOverReleaseFails() {
        SectionHolder holder = new SectionHolder(POS);

        assertEquals(1, holder.acquireReference());
        assertEquals(2, holder.acquireReference());
        assertEquals(2, holder.getReferenceCount());
        assertEquals(1, holder.releaseReference());
        assertEquals(0, holder.releaseReference());
        assertEquals(0, holder.getReferenceCount());

        assertThrows(IllegalStateException.class, holder::releaseReference);
        assertEquals(0, holder.getReferenceCount());
    }

    private static final class TestAccess implements SectionAccess {
        private final long pos;
        private final SectionStatus status;
        private final boolean empty;

        private TestAccess(long pos, SectionStatus status, boolean empty) {
            this.pos = pos;
            this.status = status;
            this.empty = empty;
        }

        @Override
        public long getPos() {
            return this.pos;
        }

        @Override
        public SectionStatus getStatus() {
            return this.status;
        }

        @Override
        public boolean isEmpty() {
            return this.empty;
        }
    }
}
