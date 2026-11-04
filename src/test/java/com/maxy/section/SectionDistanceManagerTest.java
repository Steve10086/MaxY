package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class SectionDistanceManagerTest {
    @Test
    void singleSourcePropagatesAcrossTheTwentySixNeighborhood() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);

        manager.addTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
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

        manager.addTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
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

        manager.addTicket(SectionTicketType.FORCED, origin, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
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

        manager.addTicket(SectionTicketType.PLAYER, first, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        manager.addTicket(SectionTicketType.PLAYER, second, 36, UUID.randomUUID());
        manager.runAllUpdates();

        assertEquals(2, manager.size());
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(first));
        assertEquals(36, manager.getLevel(second));
        assertEquals(37, manager.getLevel(key(9, 0, 0)));
        assertEquals(38, manager.getLevel(key(8, 0, 0)));
        assertEquals(38, manager.getLevel(key(5, 0, 0)));
    }

    @Test
    void multipleTicketTypesTakeTheMinimumSourceLevel() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(-3, 4, -9);
        UUID playerKey = UUID.randomUUID();
        UUID forcedKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.FORCED, pos, 35, forcedKey);
        manager.addTicket(SectionTicketType.UNKNOWN, pos, 40, pos);
        manager.addTicket(SectionTicketType.PLAYER, pos, 38, playerKey);
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(1, manager.size());
        assertEquals(35, manager.getSourceLevels().get(pos));
        assertEquals(35, manager.getLevel(pos));
        assertEquals(36, manager.getLevel(key(-2, 4, -9)));
        assertEquals(36, manager.getLevel(key(-3, 5, -8)));
        assertTrue(changed.contains(key(-2, 4, -9)));

        manager.addTicket(SectionTicketType.UNKNOWN, pos, 39, pos);
        assertTrue(manager.runAllUpdates().isEmpty());
        assertEquals(35, manager.getLevel(pos));

        manager.addTicket(SectionTicketType.PLAYER, pos, 33, playerKey);
        changed = manager.runAllUpdates();

        assertEquals(33, manager.getLevel(pos));
        assertEquals(34, manager.getLevel(key(-2, 4, -9)));
        assertTrue(changed.contains(pos));
        assertTrue(changed.contains(key(-2, 4, -9)));
    }

    @Test
    void removingOneTicketTypeKeepsOtherTypes() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(6, -7, 3);
        UUID playerKey = UUID.randomUUID();
        UUID forcedKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, pos, 33, playerKey);
        manager.addTicket(SectionTicketType.FORCED, pos, 40, forcedKey);
        manager.runAllUpdates();

        manager.removeTicket(SectionTicketType.PLAYER, pos, 33, playerKey);
        Set<Long> changed = manager.runAllUpdates();

        assertTrue(changed.contains(pos));
        assertEquals(1, manager.size());
        assertEquals(40, manager.getSourceLevels().get(pos));
        assertEquals(40, manager.getLevel(pos));

        manager.removeTicket(SectionTicketType.UNKNOWN, pos, 33, pos);
        assertTrue(manager.runAllUpdates().isEmpty());
        assertEquals(40, manager.getLevel(pos));

        manager.removeTicket(SectionTicketType.FORCED, pos, 40, forcedKey);
        changed = manager.runAllUpdates();

        assertTrue(changed.contains(pos));
        assertEquals(0, manager.size());
        assertTrue(manager.getSourceLevels().isEmpty());
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
    }

    @Test
    void defaultTicketOverloadsUseTheActiveType() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(0, 0, 0);

        manager.addTicket(pos, SectionLevel.FULL_SECTION_LEVEL);
        manager.runAllUpdates();

        assertTrue(manager.hasTicket(pos, SectionTicketType.ACTIVE));
        assertFalse(manager.hasTicket(pos, SectionTicketType.UNKNOWN));
        assertFalse(manager.hasTicket(pos, SectionTicketType.PLAYER));

        manager.removeTicket(pos);
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(0, manager.size());
        assertTrue(manager.getSourceLevels().isEmpty());
        assertTrue(changed.contains(pos));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
    }

    @Test
    void typedTicketPropagatesAcrossTheTwentySixNeighborhood() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(-11, 7, -13);

        manager.addTicket(SectionTicketType.FORCED, origin, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        Set<Long> changed = manager.runAllUpdates();

        assertTrue(changed.contains(origin));
        assertEquals(34, manager.getLevel(key(-10, 7, -13)));
        assertEquals(34, manager.getLevel(key(-10, 8, -12)));
        assertEquals(34, manager.getLevel(key(-12, 6, -14)));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(key(1, 7, -13)));
    }

    @Test
    void removingATicketFallsBackToTheMaxLevel() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);
        long neighbor = key(1, 0, 0);

        manager.addTicket(SectionTicketType.UNKNOWN, origin, SectionLevel.FULL_SECTION_LEVEL, origin);
        manager.runAllUpdates();
        assertEquals(34, manager.getLevel(neighbor));

        manager.removeTicket(SectionTicketType.UNKNOWN, origin, SectionLevel.FULL_SECTION_LEVEL, origin);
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

        manager.addTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        assertFalse(manager.runAllUpdates().isEmpty());
        assertTrue(manager.runAllUpdates().isEmpty());
        assertTrue(manager.runAllUpdates().isEmpty());

        manager.removeTicket(SectionTicketType.PLAYER, key(3, 3, 3), SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        assertTrue(manager.runAllUpdates().isEmpty());
    }

    @Test
    void loweringASourceLevelUpdatesPropagation() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);

        manager.addTicket(SectionTicketType.UNKNOWN, origin, 40, origin);
        manager.runAllUpdates();
        assertEquals(40, manager.getLevel(origin));
        assertEquals(41, manager.getLevel(key(1, 0, 0)));

        manager.addTicket(SectionTicketType.UNKNOWN, origin, 35, origin);
        Set<Long> changed = manager.runAllUpdates();

        assertTrue(changed.contains(origin));
        assertEquals(35, manager.getLevel(origin));
        assertEquals(36, manager.getLevel(key(1, 0, 0)));

        manager.addTicket(SectionTicketType.UNKNOWN, origin, 38, origin);
        assertTrue(manager.runAllUpdates().isEmpty());
        assertEquals(35, manager.getLevel(origin));
    }

    @Test
    void ticketLevelAtReflectsOnlySourceTickets() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);
        long neighbor = key(1, 0, 0);
        UUID playerKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, playerKey);
        manager.runAllUpdates();

        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getTicketLevelAt(origin));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getTicketLevelAt(neighbor));
        assertEquals(34, manager.getLevel(neighbor));

        manager.removeTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, playerKey);

        assertEquals(SectionLevel.MAX_LEVEL, manager.getTicketLevelAt(origin));
    }

    @Test
    void sourceLevelsAreExposedAsAnImmutableSnapshot() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long origin = key(0, 0, 0);

        manager.addTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        Map<Long, Integer> sourceLevels = manager.getSourceLevels();

        assertEquals(Map.of(origin, SectionLevel.FULL_SECTION_LEVEL), sourceLevels);
        assertThrows(UnsupportedOperationException.class, () -> sourceLevels.put(key(1, 1, 1), 33));
    }

    @Test
    void accessTicketCanBeAddedQueriedAndRemoved() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(2, -1, 7);
        long key = pos;

        assertFalse(manager.hasTicket(pos, SectionTicketType.ACCESS));
        assertFalse(manager.hasTicket(pos, SectionTicketType.PLAYER));

        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, key);
        Set<Long> changed = manager.runAllUpdates();

        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));
        assertFalse(manager.hasTicket(pos, SectionTicketType.PLAYER));
        assertEquals(1, manager.size());
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(pos));
        assertTrue(changed.contains(pos));

        manager.removeTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, key);
        assertFalse(manager.hasTicket(pos, SectionTicketType.ACCESS));
        changed = manager.runAllUpdates();

        assertTrue(changed.contains(pos));
        assertEquals(0, manager.size());
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
    }

    @Test
    void accessTicketCoexistsWithOtherTicketTypes() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(-4, 3, 8);
        UUID forcedKey = UUID.randomUUID();
        UUID playerKey = UUID.randomUUID();
        long accessKey = pos;

        manager.addTicket(SectionTicketType.FORCED, pos, 40, forcedKey);
        manager.addTicket(SectionTicketType.PLAYER, pos, 38, playerKey);
        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, accessKey);
        manager.runAllUpdates();

        assertTrue(manager.hasTicket(pos, SectionTicketType.FORCED));
        assertTrue(manager.hasTicket(pos, SectionTicketType.PLAYER));
        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(pos));

        manager.removeTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, accessKey);
        Set<Long> changed = manager.runAllUpdates();

        assertFalse(manager.hasTicket(pos, SectionTicketType.ACCESS));
        assertTrue(manager.hasTicket(pos, SectionTicketType.FORCED));
        assertTrue(manager.hasTicket(pos, SectionTicketType.PLAYER));
        assertEquals(38, manager.getSourceLevels().get(pos));
        assertEquals(38, manager.getLevel(pos));
        assertTrue(changed.contains(pos));

        manager.removeTicket(SectionTicketType.PLAYER, pos, 38, playerKey);
        manager.removeTicket(SectionTicketType.FORCED, pos, 40, forcedKey);
        manager.runAllUpdates();

        assertFalse(manager.hasTicket(pos, SectionTicketType.FORCED));
        assertFalse(manager.hasTicket(pos, SectionTicketType.PLAYER));
        assertEquals(0, manager.size());
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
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
        manager.runAllUpdates();
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(origin));
    }

    @Test
    void sameTypeDifferentKeysCoexistAndCanBeRemovedIndependently() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(9, -2, 4);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, pos, 33, first);
        manager.addTicket(SectionTicketType.PLAYER, pos, 33, second);
        manager.runAllUpdates();

        assertEquals(1, manager.size());
        assertEquals(33, manager.getSourceLevels().get(pos));

        manager.removeTicket(SectionTicketType.PLAYER, pos, 33, first);
        manager.runAllUpdates();

        assertTrue(manager.hasTicket(pos, SectionTicketType.PLAYER));
        assertEquals(33, manager.getSourceLevels().get(pos));
        assertEquals(33, manager.getLevel(pos));

        manager.removeTicket(SectionTicketType.PLAYER, pos, 33, second);
        Set<Long> changed = manager.runAllUpdates();

        assertFalse(manager.hasTicket(pos, SectionTicketType.PLAYER));
        assertEquals(0, manager.size());
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
        assertTrue(changed.contains(pos));
    }

    @Test
    void duplicateTicketAddIsIdempotent() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(3, 5, -6);
        UUID playerKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, pos, 33, playerKey);
        manager.addTicket(SectionTicketType.PLAYER, pos, 33, playerKey);
        manager.runAllUpdates();

        assertEquals(1, manager.size());
        assertEquals(33, manager.getSourceLevels().get(pos));

        manager.removeTicket(SectionTicketType.PLAYER, pos, 33, playerKey);
        manager.runAllUpdates();

        assertEquals(0, manager.size());
        assertTrue(manager.getSourceLevels().isEmpty());
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
    }

    @Test
    void effectiveLevelIsTheMinimumAcrossAllTickets() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(-8, 1, 12);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID forcedKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, pos, 40, first);
        manager.addTicket(SectionTicketType.PLAYER, pos, 35, second);
        manager.addTicket(SectionTicketType.FORCED, pos, 38, forcedKey);
        manager.runAllUpdates();

        assertEquals(35, manager.getSourceLevels().get(pos));
        assertEquals(35, manager.getLevel(pos));

        manager.removeTicket(SectionTicketType.PLAYER, pos, 35, second);
        manager.runAllUpdates();

        assertEquals(38, manager.getSourceLevels().get(pos));
        assertEquals(38, manager.getLevel(pos));

        manager.removeTicket(SectionTicketType.FORCED, pos, 38, forcedKey);
        manager.runAllUpdates();

        assertEquals(40, manager.getSourceLevels().get(pos));
        assertEquals(40, manager.getLevel(pos));

        manager.removeTicket(SectionTicketType.PLAYER, pos, 40, first);
        manager.runAllUpdates();

        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
    }

    @Test
    void removeTicketOnlyRemovesTheMatchingTypeAndKey() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(15, -4, -2);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID forcedKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, pos, 33, first);
        manager.addTicket(SectionTicketType.PLAYER, pos, 33, second);
        manager.addTicket(SectionTicketType.FORCED, pos, 33, forcedKey);
        manager.runAllUpdates();

        manager.removeTicket(SectionTicketType.PLAYER, pos, 33, first);
        manager.runAllUpdates();

        assertEquals(33, manager.getSourceLevels().get(pos));

        manager.removeTicket(SectionTicketType.PLAYER, pos, 33, second);
        manager.runAllUpdates();

        assertEquals(33, manager.getSourceLevels().get(pos));

        manager.removeTicket(SectionTicketType.FORCED, pos, 33, forcedKey);
        manager.runAllUpdates();

        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
    }

    @Test
    void forceTicksParticipatesInTicketEquality() {
        long pos = key(4, 4, 4);
        SectionTicket<Long> plain = new SectionTicket<>(
                SectionTicketType.ACCESS, SectionLevel.FULL_SECTION_LEVEL, pos, false);
        SectionTicket<Long> forced = new SectionTicket<>(
                SectionTicketType.ACCESS, SectionLevel.FULL_SECTION_LEVEL, pos, true);

        assertEquals(0, plain.compareTo(forced));
        assertNotEquals(plain, forced);
        assertEquals(plain, new SectionTicket<>(
                SectionTicketType.ACCESS, SectionLevel.FULL_SECTION_LEVEL, pos, false));

        SectionDistanceManager manager = new SectionDistanceManager();
        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, pos, true);
        manager.runAllUpdates();

        manager.removeTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, pos, false);
        manager.runAllUpdates();

        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(pos));

        manager.removeTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, pos, true);
        manager.runAllUpdates();

        assertFalse(manager.hasTicket(pos, SectionTicketType.ACCESS));
        assertEquals(0, manager.size());
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
    }

    @Test
    void expiredAccessTicketsArePurgedAndProduceChangedSections() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(-1, 0, 9);
        long accessKey = pos;

        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, accessKey);
        Set<Long> changed = manager.runAllUpdates();

        assertTrue(changed.contains(pos));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(pos));

        manager.purgeExpiredTickets(2);
        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));
        assertTrue(manager.runAllUpdates().isEmpty());

        manager.purgeExpiredTickets(3);
        assertFalse(manager.hasTicket(pos, SectionTicketType.ACCESS));
        changed = manager.runAllUpdates();

        assertTrue(changed.contains(pos));
        assertEquals(0, manager.size());
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
    }

    @Test
    void addingTheSameAccessTicketRefreshesItsTimeout() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(7, -9, 1);
        long accessKey = pos;

        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, accessKey);
        manager.runAllUpdates();

        manager.purgeExpiredTickets(2);
        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));

        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, accessKey);
        manager.purgeExpiredTickets(4);
        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));

        manager.purgeExpiredTickets(5);
        assertFalse(manager.hasTicket(pos, SectionTicketType.ACCESS));

        manager.runAllUpdates();
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
    }

    @Test
    void ticketsWithoutTimeoutSurvivePurging() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(0, 0, 3);

        manager.addTicket(SectionTicketType.FORCED, pos, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        manager.runAllUpdates();
        manager.purgeExpiredTickets(10_000);

        assertTrue(manager.hasTicket(pos, SectionTicketType.FORCED));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(pos));
    }

    @Test
    void activeCompatTicketsNeverExpire() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(1, -1, 5);

        manager.addTicket(pos, SectionLevel.ENTITY_TICKING_LEVEL);
        manager.runAllUpdates();
        manager.purgeExpiredTickets(10_000);

        assertTrue(manager.hasTicket(pos, SectionTicketType.ACTIVE));
        assertEquals(SectionLevel.ENTITY_TICKING_LEVEL, manager.getTicketLevelAt(pos));
        assertEquals(SectionLevel.ENTITY_TICKING_LEVEL, manager.getLevel(pos));

        manager.removeTicket(pos);
        Set<Long> changed = manager.runAllUpdates();

        assertFalse(manager.hasTicket(pos, SectionTicketType.ACTIVE));
        assertEquals(0, manager.size());
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
        assertTrue(changed.contains(pos));
    }

    @Test
    void removeAllTicketsClearsEveryTicketAtSection() {
        SectionDistanceManager manager = new SectionDistanceManager();
        long pos = key(-2, 2, -3);
        UUID playerKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, pos, 33, playerKey);
        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, pos);
        manager.addTicket(pos, SectionLevel.ENTITY_TICKING_LEVEL);
        manager.runAllUpdates();

        assertEquals(1, manager.size());
        assertTrue(manager.hasTicket(pos, SectionTicketType.PLAYER));
        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));
        assertTrue(manager.hasTicket(pos, SectionTicketType.ACTIVE));

        manager.removeAllTickets(pos);
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(0, manager.size());
        assertEquals(SectionLevel.MAX_LEVEL, manager.getLevel(pos));
        assertTrue(changed.contains(pos));
    }

    private static long key(int x, int y, int z) {
        return SectionPosKey.asLong(x, y, z);
    }
}
