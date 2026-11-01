package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class SectionTrackingViewTest {
    @Test
    void containsHonorsIndependentHorizontalAndVerticalRadii() {
        long center = key(-3, 5, 8);
        SectionTrackingView view = SectionTrackingView.of(center, 2, 1);

        assertTrue(view.contains(center));
        assertTrue(view.contains(key(-1, 5, 8)));
        assertTrue(view.contains(key(-5, 5, 8)));
        assertTrue(view.contains(key(-3, 6, 8)));
        assertTrue(view.contains(key(-3, 4, 8)));
        assertTrue(view.contains(key(-3, 5, 10)));
        assertTrue(view.contains(key(-3, 5, 6)));
        assertTrue(view.contains(key(-1, 6, 6)));

        assertFalse(view.contains(key(0, 5, 8)));
        assertFalse(view.contains(key(-6, 5, 8)));
        assertFalse(view.contains(key(-3, 7, 8)));
        assertFalse(view.contains(key(-3, 3, 8)));
        assertFalse(view.contains(key(-3, 5, 11)));
        assertFalse(view.contains(key(-1, 6, 11)));
    }

    @Test
    void sizeUsesBothRadii() {
        long center = key(4, -2, 9);

        assertEquals(1L, SectionTrackingView.of(center, 0, 0).size());
        assertEquals(25L, SectionTrackingView.of(center, 2, 0).size());
        assertEquals(75L, SectionTrackingView.of(center, 2, 1).size());
        assertEquals(7L, SectionTrackingView.of(center, 0, 3).size());
        assertEquals(405L, SectionTrackingView.of(center, 4, 2).size());
    }

    @Test
    void differenceReportsTheAddedRing() {
        long center = key(0, 0, 0);
        SectionTrackingView oldView = SectionTrackingView.of(center, 0, 0);
        SectionTrackingView newView = SectionTrackingView.of(center, 1, 1);
        Set<Long> added = new LinkedHashSet<>();
        Set<Long> removed = new LinkedHashSet<>();

        newView.difference(oldView, added::add, removed::add);

        assertEquals(26, added.size());
        assertEquals(0, removed.size());
        assertFalse(added.contains(center));
        assertTrue(added.contains(key(1, 0, 0)));
        assertTrue(added.contains(key(1, 1, 1)));
    }

    @Test
    void differenceReportsTheRemovedRing() {
        long center = key(0, 0, 0);
        SectionTrackingView oldView = SectionTrackingView.of(center, 1, 1);
        SectionTrackingView newView = SectionTrackingView.of(center, 0, 0);
        Set<Long> added = new LinkedHashSet<>();
        Set<Long> removed = new LinkedHashSet<>();

        newView.difference(oldView, added::add, removed::add);

        assertEquals(0, added.size());
        assertEquals(26, removed.size());
        assertFalse(removed.contains(center));
        assertTrue(removed.contains(key(1, 0, 0)));
        assertTrue(removed.contains(key(-1, -1, -1)));
    }

    @Test
    void differenceHandlesContainment() {
        long center = key(0, 0, 0);
        SectionTrackingView oldView = SectionTrackingView.of(center, 2, 1);
        SectionTrackingView newView = SectionTrackingView.of(center, 0, 0);
        Set<Long> added = new LinkedHashSet<>();
        Set<Long> removed = new LinkedHashSet<>();

        newView.difference(oldView, added::add, removed::add);

        assertEquals(0, added.size());
        assertEquals(oldView.size() - newView.size(), removed.size());
        assertFalse(removed.contains(center));
    }

    @Test
    void differenceHandlesDisjointViews() {
        long oldCenter = key(-10, -4, 7);
        long newCenter = key(5, 3, -8);
        SectionTrackingView oldView = SectionTrackingView.of(oldCenter, 1, 2);
        SectionTrackingView newView = SectionTrackingView.of(newCenter, 2, 1);
        Set<Long> added = new LinkedHashSet<>();
        Set<Long> removed = new LinkedHashSet<>();

        newView.difference(oldView, added::add, removed::add);

        assertEquals(newView.size(), added.size());
        assertEquals(oldView.size(), removed.size());
        assertEquals(bruteForceDifference(oldView, newView, true), added);
        assertEquals(bruteForceDifference(oldView, newView, false), removed);
    }

    @Test
    void differenceOfDistantViewsOnlyVisitsEachBoxOnce() {
        long oldCenter = key(0, 64, 0);
        long newCenter = key(1000, 64, 0);
        SectionTrackingView oldView = SectionTrackingView.of(oldCenter, 2, 2);
        SectionTrackingView newView = SectionTrackingView.of(newCenter, 2, 2);
        Set<Long> added = new LinkedHashSet<>();
        Set<Long> removed = new LinkedHashSet<>();
        int[] calls = new int[2];

        newView.difference(oldView, pos -> {
            calls[0]++;
            added.add(pos);
        }, pos -> {
            calls[1]++;
            removed.add(pos);
        });

        assertEquals(oldView.size(), calls[1]);
        assertEquals(newView.size(), calls[0]);
        assertEquals(oldView.size() + newView.size(), calls[0] + calls[1]);
        assertEquals(added.size(), calls[0]);
        assertEquals(removed.size(), calls[1]);
        assertTrue(calls[0] + calls[1] < 1000);
        assertEquals(bruteForceDifference(oldView, newView, true), added);
        assertEquals(bruteForceDifference(oldView, newView, false), removed);
    }

    @Test
    void differenceHandlesOverlappingNegativeViews() {
        long oldCenter = key(-2, -3, -4);
        long newCenter = key(-1, -2, -3);
        SectionTrackingView oldView = SectionTrackingView.of(oldCenter, 2, 1);
        SectionTrackingView newView = SectionTrackingView.of(newCenter, 1, 2);
        Set<Long> added = new LinkedHashSet<>();
        Set<Long> removed = new LinkedHashSet<>();

        newView.difference(oldView, added::add, removed::add);

        assertEquals(bruteForceDifference(oldView, newView, true), added);
        assertEquals(bruteForceDifference(oldView, newView, false), removed);
        assertFalse(added.isEmpty());
        assertFalse(removed.isEmpty());
    }

    @Test
    void differenceRemovesOldPositionsBeforeAddingNewOnes() {
        SectionTrackingView oldView = SectionTrackingView.of(key(0, -8, 0), 0, 1);
        SectionTrackingView newView = SectionTrackingView.of(key(0, 8, 0), 0, 1);
        List<String> events = new ArrayList<>();

        newView.difference(oldView, pos -> events.add("add"), pos -> events.add("remove"));

        assertEquals(oldView.size() + newView.size(), events.size());
        for (int index = 0; index < oldView.size(); index++) {
            assertEquals("remove", events.get(index));
        }
        for (int index = (int) oldView.size(); index < events.size(); index++) {
            assertEquals("add", events.get(index));
        }
    }

    @Test
    void differenceWithNullOldViewAddsEveryPosition() {
        SectionTrackingView view = SectionTrackingView.of(key(-1, 2, -3), 1, 1);
        Set<Long> added = new LinkedHashSet<>();
        Set<Long> removed = new LinkedHashSet<>();

        view.difference(null, added::add, removed::add);

        assertEquals(view.size(), added.size());
        assertTrue(removed.isEmpty());
    }

    @Test
    void identicalViewsProduceNoDifference() {
        SectionTrackingView view = SectionTrackingView.of(key(-1, 2, -3), 1, 2);
        Set<Long> added = new HashSet<>();
        Set<Long> removed = new HashSet<>();

        view.difference(view, added::add, removed::add);

        assertTrue(added.isEmpty());
        assertTrue(removed.isEmpty());
        assertEquals(view, SectionTrackingView.of(key(-1, 2, -3), 1, 2));
        assertNotEquals(view, SectionTrackingView.of(key(-1, 2, -3), 2, 2));
    }

    @Test
    void negativeRadiiAreRejected() {
        long center = key(0, 0, 0);

        assertThrows(IllegalArgumentException.class, () -> SectionTrackingView.of(center, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> SectionTrackingView.of(center, 0, -1));
    }

    private static Set<Long> bruteForceDifference(
            SectionTrackingView oldView, SectionTrackingView newView, boolean added) {
        Set<Long> result = new HashSet<>();
        int oldX = SectionPosKey.x(oldView.getCenter());
        int oldY = SectionPosKey.y(oldView.getCenter());
        int oldZ = SectionPosKey.z(oldView.getCenter());
        int newX = SectionPosKey.x(newView.getCenter());
        int newY = SectionPosKey.y(newView.getCenter());
        int newZ = SectionPosKey.z(newView.getCenter());
        int minX = Math.min(oldX - oldView.getRadiusXZ(), newX - newView.getRadiusXZ());
        int maxX = Math.max(oldX + oldView.getRadiusXZ(), newX + newView.getRadiusXZ());
        int minY = Math.min(oldY - oldView.getRadiusY(), newY - newView.getRadiusY());
        int maxY = Math.max(oldY + oldView.getRadiusY(), newY + newView.getRadiusY());
        int minZ = Math.min(oldZ - oldView.getRadiusXZ(), newZ - newView.getRadiusXZ());
        int maxZ = Math.max(oldZ + oldView.getRadiusXZ(), newZ + newView.getRadiusXZ());

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    long pos = key(x, y, z);
                    boolean inOld = oldView.contains(pos);
                    boolean inNew = newView.contains(pos);
                    if (added ? inNew && !inOld : inOld && !inNew) {
                        result.add(pos);
                    }
                }
            }
        }

        return result;
    }

    private static long key(int x, int y, int z) {
        return SectionPosKey.asLong(x, y, z);
    }
}
