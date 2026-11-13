package com.maxy.section;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SectionWindowScalingTest {
    private static final int REQUESTED_RADIUS = 10;

    @Test
    void requestedRadiusProducesTheSameWindowAcrossTallerColumns() {
        long expectedSize = -1L;
        for (int sectionsCount : new int[] {24, 32, 64, 128, 254}) {
            int radiusY = SectionVerticalWindow.radiusY(sectionsCount, REQUESTED_RADIUS);
            SectionTrackingView view = SectionTrackingView.of(
                    SectionPosKey.asLong(0, 0, 0),
                    REQUESTED_RADIUS,
                    radiusY);

            assertEquals(2 * radiusY + 1, 21, "requested radius must not be clamped below 24 sections");
            assertTrue(2 * radiusY + 1 <= sectionsCount - 1, "window must leave at least one section inactive");
            if (expectedSize < 0) {
                expectedSize = view.size();
            } else {
                assertEquals(expectedSize, view.size(), "window size must not depend on configured column height");
            }
        }
    }

    @Test
    void shortColumnsClampTheRequestedRadius() {
        assertEquals(7, SectionVerticalWindow.maxVerticalRadius(16));
        assertEquals(11, SectionVerticalWindow.maxVerticalRadius(24));
        assertEquals(31, SectionVerticalWindow.maxVerticalRadius(64));

        SectionTrackingView shortView = SectionTrackingView.of(
                SectionPosKey.asLong(0, 0, 0),
                REQUESTED_RADIUS,
                SectionVerticalWindow.radiusY(16, REQUESTED_RADIUS));
        SectionTrackingView tallView = SectionTrackingView.of(
                SectionPosKey.asLong(0, 0, 0),
                REQUESTED_RADIUS,
                SectionVerticalWindow.radiusY(64, REQUESTED_RADIUS));

        assertEquals(15, 2 * shortView.getRadiusY() + 1);
        assertEquals(21, 2 * tallView.getRadiusY() + 1);
        assertTrue(shortView.size() < tallView.size());
    }

    @Test
    void windowSizeIsWidthSquaredTimesHeight() {
        SectionTrackingView view = SectionTrackingView.of(
                SectionPosKey.asLong(3, -4, 9),
                4,
                3);

        assertEquals(9L * 9L * 7L, view.size());
        assertEquals(7, 2 * view.getRadiusY() + 1);
    }
}
