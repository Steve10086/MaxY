package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;


import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;

class AbyssFarSectionsTest {
    private static final int RIM_SECTION = 11;
    /** Chunk x 0 is pit down to the first terrace (y -336), chunk x 1 is rock: the wall face is on their border. */
    private static int deepest(int chunkX, int chunkZ) {
        return chunkX == 0 ? -336 : Integer.MAX_VALUE;
    }

    private static IntSet[] declare(int chunkX) {
        IntSet surface = new IntOpenHashSet(new int[] {RIM_SECTION});
        IntSet air = new SectionRangeSet(RIM_SECTION + 1, 24);
        FarRingSections.declareFaces(chunkX, 0, AbyssFarSectionsTest::deepest, 16, surface, air);
        return new IntSet[] {surface, air};
    }

    @Test
    void rockFacingThePitNextDoorDeclaresItsFace() {
        IntSet[] sets = declare(1);
        // the terrace's section and the margin below it, up to the rim
        for (int y = Math.floorDiv(-336 - 16, 16); y <= RIM_SECTION; y++) {
            assertTrue(sets[0].contains(y), "face section " + y);
            assertFalse(sets[1].contains(y), "face section " + y + " is not air");
        }
        assertFalse(sets[0].contains(Math.floorDiv(-336 - 16, 16) - 1));
    }

    @Test
    void rockAwayFromThePitIsUnchanged() {
        IntSet[] sets = declare(2);
        assertEquals(new IntOpenHashSet(new int[] {RIM_SECTION}), sets[0]);
        assertEquals(12, sets[1].size());
    }
}
