package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ViewRingsTest {
    @Test
    void theDefaultsGiveOuterTenAndFarFifteenOverTheViewDistance() {
        ViewRings rings = ViewRings.of(6, 10, 15, 6, 32);

        assertEquals(new ViewRings(6, 6, 10, 15), rings);
        assertTrue(rings.hasOuterRing());
        assertTrue(rings.hasFarRing());
    }

    @Test
    void anOuterRadiusBelowTheInnerRingCancelsTheOuterRing() {
        ViewRings rings = ViewRings.of(10, 4, 15, 10, 32);

        assertEquals(new ViewRings(10, 10, 10, 15), rings);
        assertFalse(rings.hasOuterRing(), "an outer radius below the inner ring must cancel the outer ring");
        assertTrue(rings.hasFarRing(), "the far ring still starts at the outer boundary, which is the inner ring");
    }

    @Test
    void aFarRadiusBelowTheOuterRingCancelsTheFarRing() {
        ViewRings rings = ViewRings.of(6, 10, 8, 6, 32);

        assertEquals(new ViewRings(6, 6, 10, 10), rings);
        assertTrue(rings.hasOuterRing());
        assertFalse(rings.hasFarRing(), "a far radius below the outer ring must cancel the far ring");
    }

    @Test
    void theSimulationRadiusNeverPassesTheInnerRing() {
        assertEquals(new ViewRings(6, 6, 10, 15), ViewRings.of(6, 10, 15, 12, 32));
    }

    @Test
    void negativeInputsClampToZero() {
        assertEquals(new ViewRings(0, 0, 0, 0), ViewRings.of(-3, -5, -5, -5, 32));
    }

    @Test
    void sectionsFallIntoTheRingsByChebyshevDistance() {
        ViewRings rings = ViewRings.of(6, 10, 15, 6, 32);

        assertEquals(ViewRings.Ring.INNER, rings.ringOf(0));
        assertEquals(ViewRings.Ring.INNER, rings.ringOf(6));
        assertEquals(ViewRings.Ring.OUTER, rings.ringOf(7));
        assertEquals(ViewRings.Ring.OUTER, rings.ringOf(10));
        assertEquals(ViewRings.Ring.FAR, rings.ringOf(11));
        assertEquals(ViewRings.Ring.FAR, rings.ringOf(15));
        assertEquals(ViewRings.Ring.NONE, rings.ringOf(16));
    }

    @Test
    void theRingsDoNotOverlapAndACancelledRingCoversNothing() {
        // Outer cancelled (4 < 10): sections at 10 belong to the inner ring; far cancelled (8 < 10).
        ViewRings rings = ViewRings.of(10, 4, 8, 10, 32);

        assertEquals(ViewRings.Ring.INNER, rings.ringOf(10));
        assertEquals(ViewRings.Ring.NONE, rings.ringOf(11));
    }

    @Test
    void aServerViewDistanceCutsTheOuterAndFarRingsAndKeepsTheInnerRing() {
        // The outer and far radii beyond the server's view distance are cut to it; the inner ring is smaller.
        assertEquals(new ViewRings(5, 5, 10, 10), ViewRings.of(5, 16, 31, 5, 10));
    }

    @Test
    void aServerViewDistanceBelowTheInnerRingCutsTheInnerRingToo() {
        assertEquals(new ViewRings(8, 8, 8, 8), ViewRings.of(12, 10, 15, 10, 8));
    }

    @Test
    void ringsThatFitTheServerViewDistanceAreNotCut() {
        assertEquals(new ViewRings(6, 6, 10, 15), ViewRings.of(6, 10, 15, 6, 32));
    }

    @Test
    void theRecordRejectsAnyBrokenOrder() {
        assertThrows(IllegalArgumentException.class, () -> new ViewRings(5, 4, 10, 10));
        assertThrows(IllegalArgumentException.class, () -> new ViewRings(0, 11, 10, 10));
        assertThrows(IllegalArgumentException.class, () -> new ViewRings(0, 4, 10, 9));
        assertThrows(IllegalArgumentException.class, () -> new ViewRings(-1, 0, 0, 0));
    }
}
