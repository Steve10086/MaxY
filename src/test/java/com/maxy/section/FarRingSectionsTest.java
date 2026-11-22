package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FarRingSectionsTest {
    private static final long CENTER = SectionPosKey.asLong(0, 0, 0);
    private static final ViewRings RINGS = ViewRings.of(2, 3, 4, 2);

    /** Every column has its surface at block y 8 (section 0): only the far ring's own ring of columns. */
    @Test
    void aFlatSurfaceGivesOnlyTheFarRingsColumnsAtItsSection() {
        FarRingSections.Result result = FarRingSections.compute(CENTER, RINGS, -4, 20, (x, z) -> new int[] {8, 8});

        // Chebyshev 4 in XZ with dy 0: a 9x9 square minus the 7x7 square inside it.
        assertEquals(9 * 9 - 7 * 7, result.positions().size());
        assertEquals(0, result.pendingColumns());
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, 0, 0)));
        assertTrue(!result.positions().contains(SectionPosKey.asLong(3, 0, 0)), "the outer ring is not a far holder");
    }

    @Test
    void onlySectionsTheSurfaceRangeReachesAreHeld() {
        // A column at dx = 4 with its surface between blocks 40 and 70: sections 2..4 (y 32..79).
        FarRingSections.Result result = FarRingSections.compute(
                CENTER, RINGS, -4, 20, (x, z) -> x == 4 && z == 0 ? new int[] {40, 70} : null);

        assertEquals(3, result.positions().size());
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, 2, 0)));
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, 4, 0)));
        assertTrue(!result.positions().contains(SectionPosKey.asLong(4, 5, 0)));
    }

    @Test
    void aHoleHoldsNothing() {
        // A hole's heightmap is the level minimum (-4 * 16 = -64): its top block is below the level.
        FarRingSections.Result result = FarRingSections.compute(
                CENTER, RINGS, -4, 20, (x, z) -> new int[] {-64, -64});

        assertTrue(result.positions().isEmpty());
    }

    @Test
    void columnsWithoutMetadataAreCountedAsPending() {
        FarRingSections.Result result = FarRingSections.compute(
                CENTER, RINGS, -4, 20, (x, z) -> x == 4 && z == 4 ? null : new int[] {8, 8});

        assertEquals(1, result.pendingColumns());
        assertTrue(!result.positions().contains(SectionPosKey.asLong(4, 0, 4)));
    }
}
