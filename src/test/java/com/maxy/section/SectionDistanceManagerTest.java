package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class SectionDistanceManagerTest {
    @Test
    void singleSourcePropagatesAcrossTheTwentySixNeighborhood() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);

        manager.addTicket(origin, SectionLevel.FULL_SECTION_LEVEL);
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(1, manager.size());
        assertTrue(changed.contains(origin));
        assertTrue(changed.contains(key(1, 0, 0)));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(origin));

        assertEquals(34, manager.getLevel(key(1, 0, 0)));
        assertEquals(34, manager.getLevel(key(-1, 0, 0)));
        assertEquals(34, manager.getLevel(key(0, 1, 0)));
        assertEquals(34, manager.getLevel(key(0, -1, 0)));
        assertEquals(34, manager.getLevel(key(0, 0, 1)));
        assertEquals(34, manager.getLevel(key(0, 0, -1)));

        assertEquals(34, manager.getLevel(key(1, 1, 1)));
        assertEquals(34, manager.getLevel(key(1, 1, -1)));
        assertEquals(34, manager.getLevel(key(1, -1, 1)));
        assertEquals(34, manager.getLevel(key(1, -1, -1)));
        assertEquals(34, manager.getLevel(key(-1, 1, 1)));
        assertEquals(34, manager.getLevel(key(-1, 1, -1)));
        assertEquals(34, manager.getLevel(key(-1, -1, 1)));
        assertEquals(34, manager.getLevel(key(-1, -1, -1)));

        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(key(12, 0, 0)));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(key(100, -40, 25)));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(key(0, 40, 0)));
    }

    @Test
    void levelEqualToMaxLevelIsRecordedAsLoaded() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);
        long distanceEleven = key(11, 0, 0);
        long diagonalDistanceEleven = key(11, 11, 11);
        long distanceTwelve = key(12, 0, 0);

        manager.addTicket(origin, SectionLevel.FULL_SECTION_LEVEL);
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(distanceEleven));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(diagonalDistanceEleven));
        assertTrue(changed.contains(distanceEleven));
        assertTrue(changed.contains(diagonalDistanceEleven));

        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(distanceTwelve));
        assertFalse(changed.contains(distanceTwelve));
        assertTrue(manager.runAllUpdates().isEmpty());
    }

    @Test
    void propagationHandlesNegativeCoordinates() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(-5, -3, -7);

        manager.addTicket(origin, SectionLevel.FULL_SECTION_LEVEL);
        manager.runAllUpdates();

        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(origin));
        assertEquals(34, manager.getLevel(key(-4, -3, -7)));
        assertEquals(34, manager.getLevel(key(-6, -3, -7)));
        assertEquals(34, manager.getLevel(key(-5, -2, -7)));
        assertEquals(34, manager.getLevel(key(-5, -4, -7)));
        assertEquals(34, manager.getLevel(key(-5, -3, -6)));
        assertEquals(34, manager.getLevel(key(-5, -3, -8)));
        assertEquals(34, manager.getLevel(key(-4, -2, -6)));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(key(7, -3, -7)));
    }

    @Test
    void multipleSourcesTakeTheMinimumLevel() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long first = key(0, 0, 0);
        long second = key(10, 0, 0);

        manager.addTicket(first, SectionLevel.FULL_SECTION_LEVEL);
        manager.addTicket(second, 36);
        manager.runAllUpdates();

        assertEquals(2, manager.size());
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(first));
        assertEquals(36, manager.getLevel(second));
        assertEquals(37, manager.getLevel(key(9, 0, 0)));
        assertEquals(38, manager.getLevel(key(8, 0, 0)));
        assertEquals(38, manager.getLevel(key(5, 0, 0)));
    }

    @Test
    void removingATicketFallsBackToTheMaxLevel() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);
        long neighbor = key(1, 0, 0);

        manager.addTicket(origin, SectionLevel.FULL_SECTION_LEVEL);
        manager.runAllUpdates();
        assertEquals(34, manager.getLevel(neighbor));

        manager.removeTicket(origin);
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(0, manager.size());
        assertTrue(changed.contains(origin));
        assertTrue(changed.contains(neighbor));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(origin));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(neighbor));
        assertTrue(manager.runAllUpdates().isEmpty());
    }

    @Test
    void runAllUpdatesIsIdempotent() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);

        manager.addTicket(origin, SectionLevel.FULL_SECTION_LEVEL);
        assertFalse(manager.runAllUpdates().isEmpty());
        assertTrue(manager.runAllUpdates().isEmpty());
        assertTrue(manager.runAllUpdates().isEmpty());

        manager.removeTicket(key(3, 3, 3));
        assertTrue(manager.runAllUpdates().isEmpty());
    }

    @Test
    void loweringASourceLevelUpdatesPropagation() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);

        manager.addTicket(origin, 40);
        manager.runAllUpdates();
        assertEquals(40, manager.getLevel(origin));
        assertEquals(41, manager.getLevel(key(1, 0, 0)));

        manager.addTicket(origin, 35);
        Set<Long> changed = manager.runAllUpdates();

        assertTrue(changed.contains(origin));
        assertEquals(35, manager.getLevel(origin));
        assertEquals(36, manager.getLevel(key(1, 0, 0)));

        manager.addTicket(origin, 38);
        assertTrue(manager.runAllUpdates().isEmpty());
        assertEquals(35, manager.getLevel(origin));
    }

    @Test
    void sourceLevelsAreExposedAsAnImmutableSnapshot() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);

        manager.addTicket(origin, SectionLevel.FULL_SECTION_LEVEL);
        Map<Long, Integer> sourceLevels = manager.getSourceLevels();

        assertEquals(Map.of(origin, SectionLevel.FULL_SECTION_LEVEL), sourceLevels);
        assertThrows(UnsupportedOperationException.class, () -> sourceLevels.put(key(1, 1, 1), 33));
    }

    @Test
    void duplicateTicketsCollapseToTheLowestLevel() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);
        long other = key(1, 2, 3);

        manager.addTicket(origin, 40);
        manager.addTicket(origin, 35);
        assertEquals(1, manager.size());
        assertEquals(35, manager.getSourceLevels().get(origin));

        manager.addTicket(other, 42);
        assertEquals(2, manager.size());
        manager.removeTicket(origin);
        assertEquals(1, manager.size());
    }

    private static long key(int x, int y, int z) {
        return SectionPosKey.asLong(x, y, z);
    }
}
