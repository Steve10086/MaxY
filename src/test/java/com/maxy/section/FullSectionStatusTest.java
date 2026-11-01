package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FullSectionStatusTest {
    @Test
    void ranksAreExplicitAndOrdered() {
        assertEquals(0, FullSectionStatus.INACCESSIBLE.getRank());
        assertEquals(1, FullSectionStatus.FULL.getRank());
        assertEquals(2, FullSectionStatus.BLOCK_TICKING.getRank());
        assertEquals(3, FullSectionStatus.ENTITY_TICKING.getRank());

        FullSectionStatus[] statuses = FullSectionStatus.values();
        for (int i = 1; i < statuses.length; i++) {
            assertTrue(statuses[i].getRank() > statuses[i - 1].getRank());
        }
    }

    @Test
    void isOrAfterUsesRankNotOrdinal() {
        for (FullSectionStatus first : FullSectionStatus.values()) {
            for (FullSectionStatus second : FullSectionStatus.values()) {
                assertEquals(first.getRank() >= second.getRank(), first.isOrAfter(second));
            }
        }

        assertTrue(FullSectionStatus.FULL.isOrAfter(FullSectionStatus.INACCESSIBLE));
        assertTrue(FullSectionStatus.ENTITY_TICKING.isOrAfter(FullSectionStatus.BLOCK_TICKING));
        assertFalse(FullSectionStatus.FULL.isOrAfter(FullSectionStatus.BLOCK_TICKING));
        assertFalse(FullSectionStatus.INACCESSIBLE.isOrAfter(FullSectionStatus.FULL));
    }

    @Test
    void isLoadedOnlyForFullAndAbove() {
        assertFalse(FullSectionStatus.INACCESSIBLE.isLoaded());
        assertTrue(FullSectionStatus.FULL.isLoaded());
        assertTrue(FullSectionStatus.BLOCK_TICKING.isLoaded());
        assertTrue(FullSectionStatus.ENTITY_TICKING.isLoaded());
    }

    @Test
    void isBlockTickingOnlyForBlockTickingAndAbove() {
        assertFalse(FullSectionStatus.INACCESSIBLE.isBlockTicking());
        assertFalse(FullSectionStatus.FULL.isBlockTicking());
        assertTrue(FullSectionStatus.BLOCK_TICKING.isBlockTicking());
        assertTrue(FullSectionStatus.ENTITY_TICKING.isBlockTicking());
    }

    @Test
    void isEntityTickingOnlyForEntityTicking() {
        assertFalse(FullSectionStatus.INACCESSIBLE.isEntityTicking());
        assertFalse(FullSectionStatus.FULL.isEntityTicking());
        assertFalse(FullSectionStatus.BLOCK_TICKING.isEntityTicking());
        assertTrue(FullSectionStatus.ENTITY_TICKING.isEntityTicking());
    }
}
