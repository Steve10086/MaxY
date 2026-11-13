package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class ColumnSectionIndexTest {
    @Test
    void tracksPresenceAndMaterializationSeparately() {
        ColumnSectionIndex index = new ColumnSectionIndex();
        long first = SectionPosKey.asLong(1, 2, 3);
        long second = SectionPosKey.asLong(1, 7, 3);

        index.add(first);
        index.markMaterialized(second);

        assertTrue(index.contains(first));
        assertFalse(index.isMaterialized(first));
        assertTrue(index.contains(second));
        assertTrue(index.isMaterialized(second));
        assertEquals(2, index.presentSize());
        assertEquals(1, index.materializedSize());
    }

    @Test
    void forEachPresentNeverExposesAColumnRange() {
        ColumnSectionIndex index = new ColumnSectionIndex();
        long low = SectionPosKey.asLong(0, -4, 0);
        long high = SectionPosKey.asLong(0, 20, 0);
        index.add(low);
        index.add(high);

        List<Long> seen = new ArrayList<>();
        index.forEachPresent(seen::add);

        assertEquals(2, seen.size());
        assertTrue(seen.contains(low));
        assertTrue(seen.contains(high));
    }

    @Test
    void removingMaterializationKeepsPresenceForStoredSections() {
        ColumnSectionIndex index = new ColumnSectionIndex();
        long pos = SectionPosKey.asLong(-2, 5, 9);
        index.markMaterialized(pos);

        index.clearMaterialized(pos);
        assertTrue(index.contains(pos));
        assertFalse(index.isMaterialized(pos));

        index.remove(pos);
        assertFalse(index.contains(pos));
        assertEquals(0, index.presentSize());
    }
}
