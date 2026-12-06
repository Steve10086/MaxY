package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import org.junit.jupiter.api.Test;

class FarRingSectionsTest {
    private static final long CENTER = SectionPosKey.asLong(0, 0, 0);
    private static final ViewRings RINGS = ViewRings.of(2, 3, 4, 2, 32);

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

    /** A shell of 1 holds the 27 sections around each surface section, still only in the far ring. */
    @Test
    void aShellHoldsTheSectionsAroundTheSurface() {
        FarRingSections.Result result = FarRingSections.compute(
                CENTER, RINGS, -4, 20, (x, z) -> x == 4 && z == 0 ? new int[] {8, 8} : null, null, 1);

        assertTrue(result.positions().contains(SectionPosKey.asLong(4, 0, 0)));
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, 1, 0)), "the air above");
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, -1, 1)), "a diagonal neighbour");
        assertTrue(!result.positions().contains(SectionPosKey.asLong(3, 0, 0)), "the outer ring is not a far holder");
        // dx 4 or 5 (both far with hysteresis off: 5 is past far), dy -1..1, dz -1..1: only dx 4 is far.
        assertEquals(9, result.positions().size());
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

    /** Hysteresis: a held far holder one chunk past the far ring stays; two chunks past it goes. */
    @Test
    void aHeldFarHolderSurvivesOneChunkPastTheFarRing() {
        LongOpenHashSet held = new LongOpenHashSet();
        held.add(SectionPosKey.asLong(5, 0, 0));
        held.add(SectionPosKey.asLong(6, 0, 0));
        held.add(SectionPosKey.asLong(3, 0, 0));
        held.add(SectionPosKey.asLong(2, 0, 0));
        FarRingSections.Result result = FarRingSections.compute(
                CENTER, RINGS, -4, 20, (x, z) -> new int[] {8, 8}, held);

        assertTrue(result.positions().contains(SectionPosKey.asLong(5, 0, 0)), "one chunk past the far ring is kept");
        assertTrue(!result.positions().contains(SectionPosKey.asLong(6, 0, 0)), "two chunks past it is released");
        assertTrue(result.positions().contains(SectionPosKey.asLong(3, 0, 0)), "the ring's inner edge keeps a held far holder");
        assertTrue(!result.positions().contains(SectionPosKey.asLong(2, 0, 0)), "deeper in the outer ring is never a far holder");
    }

    @Test
    void withoutHeldHoldersTheHysteresisAddsNothing() {
        FarRingSections.Result result = FarRingSections.compute(CENTER, RINGS, -4, 20, (x, z) -> new int[] {8, 8});

        assertTrue(!result.positions().contains(SectionPosKey.asLong(5, 0, 0)));
    }
}
