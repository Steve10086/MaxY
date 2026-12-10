package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import org.junit.jupiter.api.Test;

class FarRingSectionsTest {
    private static final long CENTER = SectionPosKey.asLong(0, 0, 0);
    private static final ViewRings RINGS = ViewRings.of(2, 3, 4, 2, 32);

    /** Every column names section 0: only the far ring's own ring of columns. */
    @Test
    void aFlatSurfaceGivesOnlyTheFarRingsColumnsAtItsSection() {
        FarRingSections.Result result = FarRingSections.compute(CENTER, RINGS, -4, 20, (x, z) -> new int[] {0});

        // Chebyshev 4 in XZ with dy 0: a 9x9 square minus the 7x7 square inside it.
        assertEquals(9 * 9 - 7 * 7, result.positions().size());
        assertEquals(0, result.pendingColumns());
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, 0, 0)));
        assertTrue(!result.positions().contains(SectionPosKey.asLong(3, 0, 0)), "the outer ring is not a far holder");
    }

    /** A shell of 1 holds the 27 sections around each named section, still only in the far ring. */
    @Test
    void aShellHoldsTheSectionsAroundTheSurface() {
        FarRingSections.Result result = FarRingSections.compute(
                CENTER, RINGS, -4, 20, (x, z) -> x == 4 && z == 0 ? new int[] {0} : null, null, 1);

        assertTrue(result.positions().contains(SectionPosKey.asLong(4, 0, 0)));
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, 1, 0)), "the air above");
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, -1, 1)), "a diagonal neighbour");
        assertTrue(!result.positions().contains(SectionPosKey.asLong(3, 0, 0)), "the outer ring is not a far holder");
        // dx 4 or 5 (both far with hysteresis off: 5 is past far), dy -1..1, dz -1..1: only dx 4 is far.
        assertEquals(9, result.positions().size());
    }

    @Test
    void theSurfaceLayerRunsFromTheLowestToTheHighestSurfaceBlock() {
        // Surface between blocks 40 and 70: sections 2..4 (y 32..79).
        assertArrayEquals(new int[] {2, 3, 4}, FarRingSections.surfaceLayer(40, 70, -4, 20));
        // A hole's heightmap is the level minimum (-4 * 16 = -64): its top block is below the level.
        assertArrayEquals(new int[0], FarRingSections.surfaceLayer(-64, -64, -4, 20));
    }

    @Test
    void theAirLayerRunsFromAboveTheSurfaceLayerToTheTop() {
        // Highest surface block 79 (section 4): air from section 5. At 80 it is in section 5.
        assertArrayEquals(new int[] {5, 6}, FarRingSections.airLayer(80, -4, 7));
        assertArrayEquals(new int[] {6}, FarRingSections.airLayer(81, -4, 7));
        // A hole: everything in the level is air.
        assertArrayEquals(new int[] {-4, -3}, FarRingSections.airLayer(-64, -4, -2));
    }

    /** Sections apart from each other (a surface and a recess under it) are held, with nothing between them. */
    @Test
    void namedSectionsNeedNotBeContiguous() {
        FarRingSections.Result result = FarRingSections.compute(
                CENTER, RINGS, -4, 20, (x, z) -> x == 4 && z == 0 ? new int[] {3, -2, -5, 20} : null);

        assertEquals(2, result.positions().size(), "sections outside the level are ignored");
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, 3, 0)));
        assertTrue(result.positions().contains(SectionPosKey.asLong(4, -2, 0)));
    }

    @Test
    void columnsWithoutMetadataAreCountedAsPending() {
        FarRingSections.Result result = FarRingSections.compute(
                CENTER, RINGS, -4, 20, (x, z) -> x == 4 && z == 4 ? null : new int[] {0});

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
                CENTER, RINGS, -4, 20, (x, z) -> new int[] {0}, held);

        assertTrue(result.positions().contains(SectionPosKey.asLong(5, 0, 0)), "one chunk past the far ring is kept");
        assertTrue(!result.positions().contains(SectionPosKey.asLong(6, 0, 0)), "two chunks past it is released");
        assertTrue(result.positions().contains(SectionPosKey.asLong(3, 0, 0)), "the ring's inner edge keeps a held far holder");
        assertTrue(!result.positions().contains(SectionPosKey.asLong(2, 0, 0)), "deeper in the outer ring is never a far holder");
    }

    /** What the far ring gives up inside the outer ring goes to the outer ring; nothing else does. */
    @Test
    void theFarRingHandsWhatMovedInwardToTheOuterRing() {
        LongOpenHashSet previousFar = new LongOpenHashSet();
        long outerSection = SectionPosKey.asLong(0, -3, 0);
        long innerSection = SectionPosKey.asLong(0, -2, 0);
        long stillFar = SectionPosKey.asLong(4, 0, 0);
        long beyond = SectionPosKey.asLong(0, -9, 0);
        for (long pos : new long[] {outerSection, innerSection, stillFar, beyond}) {
            previousFar.add(pos);
        }
        LongOpenHashSet far = new LongOpenHashSet();
        far.add(stillFar);
        LongOpenHashSet outer = new LongOpenHashSet();
        FarRingSections.handInward(CENTER, RINGS, previousFar, far, outer);

        assertEquals(1, outer.size());
        assertTrue(outer.contains(outerSection), "inside the outer ring (distance 3)");
    }

    @Test
    void withoutHeldHoldersTheHysteresisAddsNothing() {
        FarRingSections.Result result = FarRingSections.compute(CENTER, RINGS, -4, 20, (x, z) -> new int[] {0});

        assertTrue(!result.positions().contains(SectionPosKey.asLong(5, 0, 0)));
    }
}
