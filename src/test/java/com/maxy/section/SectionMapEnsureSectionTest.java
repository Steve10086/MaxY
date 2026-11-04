package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SectionMapEnsureSectionTest {
    @Test
    void createsHolderInTheUpdatingMapAtTheRequestedStatus() {
        SectionMap map = new SectionMap();
        long pos = key(4, -1, -7);

        SectionHolder holder = map.ensureSection(pos, FullSectionStatus.FULL);

        assertEquals(pos, holder.getPos());
        assertEquals(SectionLevel.byStatus(FullSectionStatus.FULL), holder.getTicketLevel());
        assertSame(FullSectionStatus.FULL, holder.getFullStatus());
        assertSame(holder, map.getUpdatingSection(pos));
        assertNull(map.getVisibleSection(pos));
        assertEquals(1, map.size());
        assertEquals(0, map.visibleSize());
    }

    @Test
    void repeatedEnsureIsIdempotent() {
        SectionMap map = new SectionMap();
        long pos = key(0, 0, 0);

        SectionHolder first = map.ensureSection(pos, FullSectionStatus.BLOCK_TICKING);
        map.promote();
        assertFalse(map.isModified());

        SectionHolder second = map.ensureSection(pos, FullSectionStatus.BLOCK_TICKING);

        assertSame(first, second);
        assertEquals(SectionLevel.byStatus(FullSectionStatus.BLOCK_TICKING), second.getTicketLevel());
        assertEquals(1, map.size());
        assertSame(second, map.getUpdatingSection(pos));
        assertFalse(map.isModified());
        assertFalse(map.hasWork());
    }

    @Test
    void existingHolderIsNotDowngraded() {
        SectionMap map = new SectionMap();
        long pos = key(2, 3, -4);

        SectionHolder holder = map.ensureSection(pos, FullSectionStatus.ENTITY_TICKING);

        assertSame(holder, map.ensureSection(pos, FullSectionStatus.BLOCK_TICKING));
        assertSame(holder, map.ensureSection(pos, FullSectionStatus.FULL));
        assertEquals(SectionLevel.byStatus(FullSectionStatus.ENTITY_TICKING), holder.getTicketLevel());
        assertSame(FullSectionStatus.ENTITY_TICKING, holder.getFullStatus());
    }

    @Test
    void higherStatusRequestPromotesTheExistingHolder() {
        SectionMap map = new SectionMap();
        long pos = key(-6, 1, 5);

        SectionHolder holder = map.ensureSection(pos, FullSectionStatus.FULL);
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, holder.getTicketLevel());

        assertSame(holder, map.ensureSection(pos, FullSectionStatus.BLOCK_TICKING));
        assertEquals(SectionLevel.BLOCK_TICKING_LEVEL, holder.getTicketLevel());
        assertSame(FullSectionStatus.BLOCK_TICKING, holder.getFullStatus());

        assertSame(holder, map.ensureSection(pos, FullSectionStatus.ENTITY_TICKING));
        assertEquals(SectionLevel.ENTITY_TICKING_LEVEL, holder.getTicketLevel());
        assertSame(FullSectionStatus.ENTITY_TICKING, holder.getFullStatus());
    }

    @Test
    void ensureOnlyEntersTheUpdatingMapUntilPromotion() {
        SectionMap map = new SectionMap();
        long pos = key(1, -2, 3);

        SectionHolder holder = map.ensureSection(pos, FullSectionStatus.FULL);
        assertSame(holder, map.getUpdatingSection(pos));
        assertNull(map.getVisibleSection(pos));

        assertTrue(map.promote());
        assertSame(holder, map.getUpdatingSection(pos));
        assertSame(holder, map.getVisibleSection(pos));
    }

    @Test
    void ensureRestoresAVisibleHolderIntoTheUpdatingMap() {
        SectionMap map = new SectionMap();
        long pos = key(-8, 0, 9);

        SectionHolder holder = map.ensureSection(pos, FullSectionStatus.FULL);
        map.promote();
        map.removeUpdatingSection(pos);

        assertNull(map.getUpdatingSection(pos));
        assertSame(holder, map.getVisibleSection(pos));

        SectionHolder restored = map.ensureSection(pos, FullSectionStatus.BLOCK_TICKING);

        assertSame(holder, restored);
        assertSame(holder, map.getUpdatingSection(pos));
        assertSame(holder, map.getVisibleSection(pos));
        assertEquals(SectionLevel.BLOCK_TICKING_LEVEL, holder.getTicketLevel());
    }

    @Test
    void ensureCancelsAPendingUnload() {
        SectionMap map = new SectionMap();
        long pos = key(5, 0, -5);

        SectionHolder holder = map.ensureSection(pos, FullSectionStatus.FULL);
        map.scheduleUnload(pos, holder);

        assertNull(map.getUpdatingSection(pos));
        assertEquals(1, map.pendingUnloadCount());

        SectionHolder restored = map.ensureSection(pos, FullSectionStatus.FULL);

        assertSame(holder, restored);
        assertSame(holder, map.getUpdatingSection(pos));
        assertEquals(0, map.pendingUnloadCount());
    }

    @Test
    void rejectsInaccessibleWithoutCreatingAHolder() {
        SectionMap map = new SectionMap();
        long pos = key(3, 3, 3);

        assertThrows(IllegalArgumentException.class, () -> map.ensureSection(pos, FullSectionStatus.INACCESSIBLE));

        assertNull(map.getUpdatingSection(pos));
        assertNull(map.getVisibleSection(pos));
        assertEquals(0, map.size());
        assertEquals(0, map.visibleSize());
        assertEquals(0, map.pendingUnloadCount());
        assertFalse(map.isModified());
    }

    private static long key(int x, int y, int z) {
        return SectionPosKey.asLong(x, y, z);
    }
}
