package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ViewRingsTest {
    @Test
    void defaultsKeepTheInnerAndFarRingsAtTheOuterRadius() {
        ViewRings rings = ViewRings.of(10, -1, -1, 10);

        assertEquals(new ViewRings(10, 10, 10, 10), rings);
        assertFalse(rings.hasFarRing(), "a far ring equal to the outer ring is off");
    }

    @Test
    void requestsAreClampedIntoTheInvariant() {
        // The inner ring cannot pass the outer ring, the far ring cannot fall inside it, and the
        // simulation radius cannot exceed the inner ring.
        ViewRings rings = ViewRings.of(10, 16, 4, 12);

        assertEquals(new ViewRings(10, 10, 10, 10), rings);
    }

    @Test
    void aFarRingBeyondTheOuterRingIsOn() {
        ViewRings rings = ViewRings.of(10, 4, 32, 4);

        assertEquals(new ViewRings(4, 4, 10, 32), rings);
        assertTrue(rings.hasFarRing());
    }

    @Test
    void negativeSimulationAndOuterAreClampedToZero() {
        assertEquals(new ViewRings(0, 0, 0, 0), ViewRings.of(-3, -1, -1, -5));
    }

    @Test
    void theRecordRejectsAnyBrokenOrder() {
        assertThrows(IllegalArgumentException.class, () -> new ViewRings(5, 4, 10, 10));
        assertThrows(IllegalArgumentException.class, () -> new ViewRings(0, 11, 10, 10));
        assertThrows(IllegalArgumentException.class, () -> new ViewRings(0, 4, 10, 9));
        assertThrows(IllegalArgumentException.class, () -> new ViewRings(-1, 0, 0, 0));
    }
}
