package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class SectionMapLevelRowTest {
    @Test
    void createsTheLevelRowAtTheRequestedStatus() {
        SectionMap map = new SectionMap();
        long pos = key(4, -1, -7);

        SectionHolder holder = map.getOrCreate(pos, SectionLevel.byStatus(FullSectionStatus.FULL));

        assertEquals(pos, holder.getPos());
        assertEquals(SectionLevel.byStatus(FullSectionStatus.FULL), holder.getTicketLevel());
        assertSame(FullSectionStatus.FULL, holder.getFullStatus());
        assertSame(holder, map.getSection(pos));
        assertEquals(1, map.size());
    }

    @Test
    void levelChangesUseTheSameHolderRow() {
        SectionMap map = new SectionMap();
        long pos = key(-6, 1, 5);
        SectionHolder holder = map.getOrCreate(pos, SectionLevel.FULL_SECTION_LEVEL);
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, holder.getTicketLevel());

        assertTrue(map.setLevel(pos, SectionLevel.BLOCK_TICKING_LEVEL));
        assertSame(holder, map.getSection(pos));
        assertEquals(SectionLevel.BLOCK_TICKING_LEVEL, holder.getTicketLevel());
        assertSame(FullSectionStatus.BLOCK_TICKING, holder.getFullStatus());

        assertTrue(map.setLevel(pos, SectionLevel.ENTITY_TICKING_LEVEL));
        assertSame(holder, map.getSection(pos));
        assertEquals(SectionLevel.ENTITY_TICKING_LEVEL, holder.getTicketLevel());
        assertSame(FullSectionStatus.ENTITY_TICKING, holder.getFullStatus());
        assertEquals(1, map.size());
    }

    @Test
    void demotedRowsAboveFullRemainInTheLevelGraphButAreNotDataRows() {
        SectionMap map = new SectionMap();
        long pos = key(1, -2, 3);

        SectionHolder holder = map.getOrCreate(pos, SectionLevel.FULL_SECTION_LEVEL);
        assertTrue(map.setLevel(pos, SectionLevel.FULL_SECTION_LEVEL + 1));
        assertTrue(holder.isInLevelGraph());
        assertFalse(holder.isDataLevel());
        assertSame(FullSectionStatus.INACCESSIBLE, holder.getFullStatus());
        assertSame(holder, map.getSection(pos));

        assertTrue(map.setLevel(pos, SectionLevel.FULL_SECTION_LEVEL));
        assertTrue(holder.isDataLevel());
        assertSame(FullSectionStatus.FULL, holder.getFullStatus());
        assertSame(holder, map.getSection(pos));
    }

    @Test
    void rowsAboveMaxAreOnlyRecycledThroughPendingUnload() {
        SectionMap map = new SectionMap();
        long pos = key(5, 0, -5);
        SectionHolder holder = map.getOrCreate(pos, SectionLevel.MAX_LEVEL);
        assertTrue(map.setLevel(pos, SectionLevel.MAX_LEVEL + 1));
        map.markPendingUnload(pos);

        List<SectionHolder> unloaded = new ArrayList<>();
        assertEquals(1, map.processUnloads(1, unloaded::add));
        assertEquals(List.of(holder), unloaded);
        assertNull(map.getSection(pos));
        assertEquals(SectionLevel.MAX_LEVEL + 1, map.getLevel(pos));
    }

    private static long key(int x, int y, int z) {
        return SectionPosKey.asLong(x, y, z);
    }
}
