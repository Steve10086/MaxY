package com.maxy.client;

import static com.maxy.client.FogGrowth.Sight.ARRIVED;
import static com.maxy.client.FogGrowth.Sight.MISSING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FogGrowthTest {
    private static final int RADIUS = 4;
    private static final int VERTICAL = 2;
    private static final int CENTER_Y = 0;
    private static final int LAYERS = 2 * VERTICAL + 3;
    private static final int Y_BASE = CENTER_Y - VERTICAL - 1;
    private static final int MIN = -100;
    private static final int MAX = 100;

    /** What the camera sees of the section at column offset (dx, dz) and layer y; null = not visible. */
    private interface Seen {
        FogGrowth.Sight at(int dx, int y, int dz);
    }

    private static int ring(int dx, int dz) {
        return FogGrowth.ringOf(dx, dz);
    }

    private static FogGrowth.Shape grow(Seen seen) {
        FogGrowth growth = new FogGrowth(RADIUS, Y_BASE, LAYERS);
        for (int dz = -RADIUS; dz <= RADIUS; dz++) {
            for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                for (int y = Y_BASE; y < Y_BASE + LAYERS; y++) {
                    FogGrowth.Sight sight = seen.at(dx, y, dz);
                    if (sight != null) {
                        growth.add(ring(dx, dz), y, sight);
                    }
                }
            }
        }
        return growth.grow(CENTER_Y, VERTICAL, MIN, MAX);
    }

    @Test
    void ringIsTheCeilingOfTheSquaredDistanceRoot() {
        assertEquals(0, FogGrowth.ringOf(0, 0));
        assertEquals(1, FogGrowth.ringOf(1, 0));
        assertEquals(2, FogGrowth.ringOf(1, 1));
        assertEquals(2, FogGrowth.ringOf(2, 0));
        assertEquals(4, FogGrowth.ringOf(-3, 2));
        assertEquals(5, FogGrowth.ringOf(3, 3));
    }

    @Test
    void aFullyArrivedViewIsOpenOnEveryReachedSide() {
        FogGrowth.Shape shape = grow((dx, y, dz) -> ARRIVED);

        assertEquals(RADIUS, shape.radius());
        assertTrue(shape.openHorizontal());
        assertTrue(shape.openBelow());
        assertTrue(shape.openAbove());
    }

    /** A ring with nothing arrived beyond it: the circle closes inside it. */
    @Test
    void aMissingRingWithNothingLoadedBeyondClosesTheCircle() {
        FogGrowth.Shape shape = grow((dx, y, dz) -> ring(dx, dz) >= 3 ? MISSING : ARRIVED);

        assertEquals(2, shape.radius());
        assertFalse(shape.openHorizontal());
    }

    /** A missing ring with more than the budget of loaded sections beyond it is grown through (GapFog fills it). */
    @Test
    void aMissingRingWithManyLoadedBeyondIsGrownThrough() {
        FogGrowth.Shape shape = grow((dx, y, dz) -> ring(dx, dz) == 3 ? MISSING : ARRIVED);

        assertEquals(RADIUS, shape.radius());
        assertTrue(shape.openHorizontal());
    }

    /** At most the budget of loaded sections beyond a missing ring: closing there hides them. */
    @Test
    void aMissingRingWithinTheBudgetOfLoadedBeyondClosesTheCircle() {
        FogGrowth.Shape shape = grow((dx, y, dz) -> {
            if (ring(dx, dz) < 3) {
                return ARRIVED;
            }
            // Ring 4 has 6 columns at the camera's layer arrived, everything else missing.
            return ring(dx, dz) == 4 && y == CENTER_Y && Math.abs(dz) <= 1 ? ARRIVED : MISSING;
        });

        assertEquals(2, shape.radius());
        assertFalse(shape.openHorizontal());
    }

    @Test
    void aFewMissingSectionsInARingDoNotStopIt() {
        // One of the ring's visible sections, at the camera's layer: far under the threshold.
        FogGrowth.Shape shape = grow((dx, y, dz) -> dx == 1 && dz == 2 && y == CENTER_Y ? MISSING : ARRIVED);

        assertEquals(RADIUS, shape.radius());
        assertTrue(shape.openHorizontal());
    }

    /** Missing sections under an arrived surface (the far ring holds only the surface): the loaded surface beyond keeps the circle growing. */
    @Test
    void missingSectionsUnderAnArrivedSurfaceDoNotStopTheRing() {
        FogGrowth.Shape shape = grow((dx, y, dz) -> ring(dx, dz) >= 3 && y < CENTER_Y ? MISSING : ARRIVED);

        assertEquals(RADIUS, shape.radius());
        assertTrue(shape.openHorizontal());
    }

    /** Sections the camera cannot see are not counted, so a ring of them does not stop the shape. */
    @Test
    void aRingThatIsNotVisibleIsNotCounted() {
        FogGrowth.Shape shape = grow((dx, y, dz) -> ring(dx, dz) == 3 ? null : ARRIVED);

        assertEquals(RADIUS, shape.radius());
    }

    /** A layer nothing arrived in, with nothing loaded beyond it: the plane closes there. */
    @Test
    void aMissingLayerWithNothingLoadedBeyondClosesThePlane() {
        FogGrowth.Shape shape = grow((dx, y, dz) ->
                y == CENTER_Y - 2 ? MISSING : y < CENTER_Y - 2 ? null : ARRIVED);

        assertEquals(CENTER_Y - 1, shape.low());
        assertFalse(shape.openBelow());
        assertEquals(RADIUS, shape.radius());
    }

    /** A missing layer with more than the budget of loaded sections beyond it is grown through (GapFog fills it). */
    @Test
    void aMissingLayerWithManyLoadedBeyondIsGrownThrough() {
        FogGrowth.Shape shape = grow((dx, y, dz) -> y == CENTER_Y - 2 ? MISSING : ARRIVED);

        assertTrue(shape.openBelow(), "the plane passes the missing layer and reaches the view's edge");
        assertEquals(CENTER_Y - 3, shape.low());
    }

    /**
     * A missing layer with loaded sections beyond it outside the disc: past the budget, the plane
     * grows through, since the plane would leave them outside the shape too.
     */
    @Test
    void aPlaneThatWouldIsolateTooManyLoadedSectionsIsGrownThrough() {
        FogGrowth.Shape shape = grow((dx, y, dz) -> {
            if (y == CENTER_Y - 2) {
                return MISSING;
            }
            if (y == CENTER_Y - 3) {
                return ring(dx, dz) == 3 ? ARRIVED : null;
            }
            return y < CENTER_Y - 3 ? null : ARRIVED;
        });

        assertTrue(shape.openBelow());
        assertEquals(RADIUS, shape.radius());
    }
}
