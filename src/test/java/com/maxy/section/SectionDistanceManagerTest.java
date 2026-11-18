package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class SectionDistanceManagerTest {
    @Test
    void singleSourcePropagatesAcrossTheTwentySixNeighborhood() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long origin = key(0, 0, 0);

        manager.addTicket(SectionTicketType.PLAYER, origin, 30, UUID.randomUUID());
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(1, manager.size());
        assertTrue(changed.contains(origin));
        assertEquals(30, manager.getLevel(origin));
        assertNotNull(map.getSection(origin));

        assertEquals(31, manager.getLevel(key(1, 0, 0)));
        assertEquals(31, manager.getLevel(key(-1, 0, 0)));
        assertEquals(31, manager.getLevel(key(0, 1, 0)));
        assertEquals(31, manager.getLevel(key(0, -1, 0)));
        assertEquals(31, manager.getLevel(key(0, 0, 1)));
        assertEquals(31, manager.getLevel(key(0, 0, -1)));

        assertEquals(31, manager.getLevel(key(1, 1, 1)));
        assertEquals(31, manager.getLevel(key(1, 1, -1)));
        assertEquals(31, manager.getLevel(key(1, -1, 1)));
        assertEquals(31, manager.getLevel(key(1, -1, -1)));
        assertEquals(31, manager.getLevel(key(-1, 1, 1)));
        assertEquals(31, manager.getLevel(key(-1, 1, -1)));
        assertEquals(31, manager.getLevel(key(-1, -1, 1)));
        assertEquals(31, manager.getLevel(key(-1, -1, -1)));

        assertEquals(32, manager.getLevel(key(2, 0, 0)));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(key(3, 0, 0)));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(4, 0, 0)));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(12, 0, 0)));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(100, -40, 25)));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(0, 40, 0)));

        assertNull(map.getSection(key(1, 0, 0)));
        assertNull(map.getSection(key(3, 0, 0)));
        assertEquals(1, changed.size());
    }

    @Test
    void propagationStopsAtFullSectionLevelAndOnlySourcesGetHolders() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long origin = key(0, 0, 0);
        long distanceThree = key(3, 0, 0);
        long diagonalDistanceThree = key(3, 3, 3);
        long distanceFour = key(4, 0, 0);

        manager.addTicket(SectionTicketType.PLAYER, origin, 30, UUID.randomUUID());
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(distanceThree));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(diagonalDistanceThree));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(distanceFour));
        assertTrue(changed.contains(origin));
        assertFalse(changed.contains(distanceThree));
        assertNotNull(map.getSection(origin));
        assertNull(map.getSection(distanceThree));
        assertNull(map.getSection(diagonalDistanceThree));
        assertTrue(manager.runAllUpdates().isEmpty());
    }

    @Test
    void propagationHandlesNegativeCoordinates() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long origin = key(-5, -3, -7);

        manager.addTicket(SectionTicketType.FORCED, origin, 30, UUID.randomUUID());
        manager.runAllUpdates();

        assertEquals(30, manager.getLevel(origin));
        assertEquals(31, manager.getLevel(key(-4, -3, -7)));
        assertEquals(31, manager.getLevel(key(-6, -3, -7)));
        assertEquals(31, manager.getLevel(key(-5, -2, -7)));
        assertEquals(31, manager.getLevel(key(-5, -4, -7)));
        assertEquals(31, manager.getLevel(key(-5, -3, -6)));
        assertEquals(31, manager.getLevel(key(-5, -3, -8)));
        assertEquals(31, manager.getLevel(key(-4, -2, -6)));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(key(-2, -3, -7)));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(-1, -3, -7)));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(7, -3, -7)));

        assertNotNull(map.getSection(origin));
        assertNull(map.getSection(key(-4, -3, -7)));
    }

    @Test
    void multipleSourcesTakeTheMinimumLevel() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long first = key(0, 0, 0);
        long second = key(4, 0, 0);
        long overlapping = key(3, 0, 0);

        manager.addTicket(SectionTicketType.PLAYER, first, 30, UUID.randomUUID());
        manager.addTicket(SectionTicketType.PLAYER, second, 30, UUID.randomUUID());
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(2, manager.size());
        assertEquals(30, manager.getLevel(first));
        assertEquals(30, manager.getLevel(second));
        assertEquals(31, manager.getLevel(overlapping));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(key(7, 0, 0)));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(8, 0, 0)));
        assertTrue(changed.contains(first));
        assertTrue(changed.contains(second));
        assertFalse(changed.contains(overlapping));
        assertNotNull(map.getSection(first));
        assertNotNull(map.getSection(second));
        assertNull(map.getSection(overlapping));
    }

    @Test
    void multipleTicketTypesTakeTheMinimumSourceLevel() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(-2, 4, -9)));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(-3, 5, -8)));
        assertTrue(changed.isEmpty());
        assertNull(map.getSection(pos));

        manager.addTicket(SectionTicketType.UNKNOWN, pos, 39, pos);
        assertTrue(manager.runAllUpdates().isEmpty());
        assertEquals(35, manager.getLevel(pos));

        manager.addTicket(SectionTicketType.PLAYER, pos, 33, playerKey);
        changed = manager.runAllUpdates();

        assertEquals(33, manager.getLevel(pos));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(-2, 4, -9)));
        assertTrue(changed.contains(pos));
        assertFalse(changed.contains(key(-2, 4, -9)));
        assertNotNull(map.getSection(pos));
        assertNull(map.getSection(key(-2, 4, -9)));
    }

    @Test
    void removingOneTicketTypeKeepsOtherTypes() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
    }

    @Test
    void defaultTicketOverloadsUseTheActiveType() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
    }

    @Test
    void removingATicketFallsBackToTheMaxLevel() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long origin = key(0, 0, 0);
        long neighbor = key(1, 0, 0);

        manager.addTicket(SectionTicketType.UNKNOWN, origin, SectionLevel.FULL_SECTION_LEVEL, origin);
        manager.runAllUpdates();
        assertNotNull(map.getSection(origin));
        assertNull(map.getSection(neighbor));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(neighbor));

        manager.removeTicket(SectionTicketType.UNKNOWN, origin, SectionLevel.FULL_SECTION_LEVEL, origin);
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(0, manager.size());
        assertTrue(changed.contains(origin));
        assertFalse(changed.contains(neighbor));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(origin));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(neighbor));
        assertTrue(manager.runAllUpdates().isEmpty());
    }

    @Test
    void removingAPropagatedSourceClearsItsPropagatedLevels() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long origin = key(0, 0, 0);
        long neighbor = key(1, 0, 0);
        UUID sourceKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, origin, 31, sourceKey);
        manager.runAllUpdates();
        assertEquals(31, manager.getLevel(origin));
        assertEquals(32, manager.getLevel(neighbor));

        manager.removeTicket(SectionTicketType.PLAYER, origin, 31, sourceKey);
        Set<Long> changed = manager.runAllUpdates();

        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(origin));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(neighbor));
        assertTrue(changed.contains(origin));
        assertFalse(changed.contains(neighbor));
        assertNull(map.getSection(neighbor));
    }

    @Test
    void runAllUpdatesIsIdempotent() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
        long origin = key(0, 0, 0);

        manager.addTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        assertFalse(manager.runAllUpdates().isEmpty());
        assertTrue(manager.runAllUpdates().isEmpty());
        assertTrue(manager.runAllUpdates().isEmpty());

        manager.removeTicket(SectionTicketType.PLAYER, key(3, 3, 3), SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        assertTrue(manager.runAllUpdates().isEmpty());
    }

    @Test
    void loweringASourceLevelUpdatesTheSourceLevel() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long origin = key(0, 0, 0);

        manager.addTicket(SectionTicketType.UNKNOWN, origin, 40, origin);
        manager.runAllUpdates();
        assertEquals(40, manager.getLevel(origin));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(1, 0, 0)));
        assertNull(map.getSection(origin));

        manager.addTicket(SectionTicketType.UNKNOWN, origin, 35, origin);
        Set<Long> changed = manager.runAllUpdates();

        assertFalse(changed.contains(origin));
        assertEquals(35, manager.getLevel(origin));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(key(1, 0, 0)));
        assertNull(map.getSection(origin));

        manager.addTicket(SectionTicketType.UNKNOWN, origin, 38, origin);
        assertTrue(manager.runAllUpdates().isEmpty());
        assertEquals(35, manager.getLevel(origin));
    }

    @Test
    void ticketLevelAtReflectsOnlySourceTickets() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long origin = key(0, 0, 0);
        long neighbor = key(1, 0, 0);
        UUID playerKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, origin, 30, playerKey);
        manager.runAllUpdates();

        assertEquals(30, manager.getTicketLevelAt(origin));
        assertEquals(SectionLevel.MAX_LEVEL, manager.getTicketLevelAt(neighbor));
        assertEquals(31, manager.getLevel(neighbor));
        assertNotNull(map.getSection(origin));
        assertNull(map.getSection(neighbor));

        manager.removeTicket(SectionTicketType.PLAYER, origin, 30, playerKey);

        assertEquals(SectionLevel.MAX_LEVEL, manager.getTicketLevelAt(origin));
    }

    @Test
    void sourceLevelsAreExposedAsAnImmutableSnapshot() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
        long origin = key(0, 0, 0);

        manager.addTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        Map<Long, Integer> sourceLevels = manager.getSourceLevels();

        assertEquals(Map.of(origin, SectionLevel.FULL_SECTION_LEVEL), sourceLevels);
        assertThrows(UnsupportedOperationException.class, () -> sourceLevels.put(key(1, 1, 1), 33));
    }

    @Test
    void accessTicketCanBeAddedQueriedAndRemoved() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
    }

    @Test
    void accessTicketCoexistsWithOtherTicketTypes() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
    }

    @Test
    void duplicateTicketsCollapseToTheLowestLevel() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(origin));
    }

    @Test
    void sameTypeDifferentKeysCoexistAndCanBeRemovedIndependently() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
        assertTrue(changed.contains(pos));
    }

    @Test
    void duplicateTicketAddIsIdempotent() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
    }

    @Test
    void effectiveLevelIsTheMinimumAcrossAllTickets() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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

        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
    }

    @Test
    void removeTicketOnlyRemovesTheMatchingTypeAndKey() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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

        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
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

        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
    }

    @Test
    void accessTimeoutIsOneHundredTicks() {
        assertEquals(100L, SectionTicketType.ACCESS.timeout());
    }

    @Test
    void expiredAccessTicketsArePurgedAndProduceChangedSections() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
        long pos = key(-1, 0, 9);
        long accessKey = pos;

        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, accessKey);
        Set<Long> changed = manager.runAllUpdates();

        assertTrue(changed.contains(pos));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(pos));

        long timeout = SectionTicketType.ACCESS.timeout();
        manager.purgeExpiredTickets(timeout);
        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));
        assertTrue(manager.runAllUpdates().isEmpty());

        manager.purgeExpiredTickets(timeout + 1);
        assertFalse(manager.hasTicket(pos, SectionTicketType.ACCESS));
        changed = manager.runAllUpdates();

        assertTrue(changed.contains(pos));
        assertEquals(0, manager.size());
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
    }

    @Test
    void addingTheSameAccessTicketRefreshesItsTimeout() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
        long pos = key(7, -9, 1);
        long accessKey = pos;

        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, accessKey);
        manager.runAllUpdates();

        long timeout = SectionTicketType.ACCESS.timeout();
        manager.purgeExpiredTickets(timeout);
        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));

        manager.addTicket(SectionTicketType.ACCESS, pos, SectionLevel.FULL_SECTION_LEVEL, accessKey);
        manager.purgeExpiredTickets(timeout * 2L);
        assertTrue(manager.hasTicket(pos, SectionTicketType.ACCESS));

        manager.purgeExpiredTickets(timeout * 2L + 1L);
        assertFalse(manager.hasTicket(pos, SectionTicketType.ACCESS));

        manager.runAllUpdates();
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
    }

    @Test
    void ticketsWithoutTimeoutSurvivePurging() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
        long pos = key(0, 0, 3);

        manager.addTicket(SectionTicketType.FORCED, pos, SectionLevel.FULL_SECTION_LEVEL, UUID.randomUUID());
        manager.runAllUpdates();
        manager.purgeExpiredTickets(10_000);

        assertTrue(manager.hasTicket(pos, SectionTicketType.FORCED));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(pos));
    }

    @Test
    void activeCompatTicketsNeverExpire() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
        assertTrue(changed.contains(pos));
    }

    @Test
    void removeAllTicketsClearsEveryTicketAtSection() {
        SectionDistanceManager manager = new SectionDistanceManager(new SectionMap());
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
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(pos));
        assertTrue(changed.contains(pos));
    }

    @Test
    void runAllUpdatesWritesTheSingleHolderTable() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long origin = key(0, 0, 0);
        long neighbor = key(1, 0, 0);
        long edge = key(3, 0, 0);
        long outside = key(4, 0, 0);

        manager.addTicket(SectionTicketType.PLAYER, origin, 30, UUID.randomUUID());
        assertNull(map.getSection(origin));
        manager.runAllUpdates();

        SectionHolder originHolder = map.getSection(origin);
        assertNotNull(originHolder);
        assertEquals(30, originHolder.getTicketLevel());
        assertEquals(31, manager.getLevel(neighbor));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, manager.getLevel(edge));
        assertNull(map.getSection(neighbor));
        assertNull(map.getSection(edge));
        assertNull(map.getSection(outside));
        assertEquals(SectionLevel.MAX_LEVEL + 1, map.getLevel(neighbor));
        assertEquals(SectionLevel.MAX_LEVEL + 1, map.getLevel(edge));
        assertEquals(SectionLevel.MAX_LEVEL + 1, map.getLevel(outside));
        assertEquals(SectionLevel.MAX_LEVEL + 1, map.getLevel(key(100, -40, 25)));
    }

    @Test
    void levelChangesKeepUsingTheSameHolderRow() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long pos = key(2, -3, 4);
        UUID playerKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, pos, SectionLevel.FULL_SECTION_LEVEL, playerKey);
        manager.runAllUpdates();
        SectionHolder holder = map.getSection(pos);
        assertNotNull(holder);

        manager.addTicket(SectionTicketType.ACTIVE, pos, SectionLevel.ENTITY_TICKING_LEVEL, pos);
        manager.runAllUpdates();

        assertSame(holder, map.getSection(pos));
        assertEquals(SectionLevel.ENTITY_TICKING_LEVEL, holder.getTicketLevel());
        assertEquals(1, map.getAllSections().stream().filter(candidate -> candidate.getPos() == pos).count());

        manager.removeTicket(SectionTicketType.ACTIVE, pos, SectionLevel.ENTITY_TICKING_LEVEL, pos);
        manager.runAllUpdates();

        assertSame(holder, map.getSection(pos));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, holder.getTicketLevel());
    }

    @Test
    void removedCoverageIsMovedAboveMaxAndAwaitingRecycle() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long origin = key(-5, 1, 6);
        long neighbor = key(-4, 1, 6);
        UUID playerKey = UUID.randomUUID();

        manager.addTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, playerKey);
        manager.runAllUpdates();
        SectionHolder originHolder = map.getSection(origin);
        assertNotNull(originHolder);
        assertNull(map.getSection(neighbor));
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(neighbor));

        manager.removeTicket(SectionTicketType.PLAYER, origin, SectionLevel.FULL_SECTION_LEVEL, playerKey);
        Set<Long> changed = manager.runAllUpdates();

        assertTrue(changed.contains(origin));
        assertFalse(changed.contains(neighbor));
        assertSame(originHolder, map.getSection(origin));
        assertEquals(SectionLevel.MAX_LEVEL + 1, originHolder.getTicketLevel());
        assertEquals(SectionLevel.MAX_LEVEL + 1, manager.getLevel(neighbor));
        assertNull(map.getSection(neighbor));

        map.markPendingUnload(origin);
        assertEquals(1, map.processUnloads(1, holder -> {
        }));
        assertNull(map.getSection(origin));
    }

    @Test
    void removesOnlyRequestedTicketTypeFromOneColumn() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        long first = key(2, 0, 3);
        long second = key(2, 4, 3);
        long otherColumn = key(3, 0, 3);
        manager.addTicket(SectionTicketType.ACCESS, first, SectionLevel.FULL_SECTION_LEVEL, first);
        manager.addTicket(SectionTicketType.ACCESS, second, SectionLevel.FULL_SECTION_LEVEL, second);
        manager.addTicket(SectionTicketType.ACCESS, otherColumn, SectionLevel.FULL_SECTION_LEVEL, otherColumn);
        manager.addTicket(SectionTicketType.ACTIVE, first, SectionLevel.FULL_SECTION_LEVEL, first);

        manager.removeTicketsForChunk(SectionPosKey.chunkKey(first), SectionTicketType.ACCESS);

        assertFalse(manager.hasTicket(first, SectionTicketType.ACCESS));
        assertFalse(manager.hasTicket(second, SectionTicketType.ACCESS));
        assertTrue(manager.hasTicket(first, SectionTicketType.ACTIVE));
        assertTrue(manager.hasTicket(otherColumn, SectionTicketType.ACCESS));
    }

    @Test
    void incrementalLevelsMatchBruteForceUnderRandomTicketChurn() {
        SectionMap map = new SectionMap();
        SectionDistanceManager manager = new SectionDistanceManager(map);
        java.util.Random random = new java.util.Random(1234L);
        java.util.Map<Long, Integer> sources = new java.util.HashMap<>();
        for (int step = 0; step < 400; step++) {
            long pos = key(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4);
            if (sources.containsKey(pos) && random.nextBoolean()) {
                manager.removeTicket(pos);
                sources.remove(pos);
            } else if (!sources.containsKey(pos)) {
                int level = 28 + random.nextInt(10);
                manager.addTicket(pos, level);
                sources.put(pos, level);
            }
            if (random.nextInt(4) == 0) {
                manager.runAllUpdates();
                for (int x = -8; x <= 8; x++) {
                    for (int y = -8; y <= 8; y++) {
                        for (int z = -8; z <= 8; z++) {
                            long at = key(x, y, z);
                            int expected = Integer.MAX_VALUE;
                            for (java.util.Map.Entry<Long, Integer> source : sources.entrySet()) {
                                int propagated = source.getValue()
                                        + SectionPosKey.chebyshevDistance(source.getKey(), at);
                                if (propagated <= SectionLevel.FULL_SECTION_LEVEL) {
                                    expected = Math.min(expected, propagated);
                                }
                            }
                            if (expected == Integer.MAX_VALUE) {
                                expected = sources.getOrDefault(at, SectionLevel.MAX_LEVEL + 1);
                            }
                            assertEquals(expected, manager.getLevel(at), "level at " + x + "," + y + "," + z);
                            SectionHolder holder = map.getSection(at);
                            boolean loaded = sources.containsKey(at) && expected <= SectionLevel.FULL_SECTION_LEVEL;
                            assertEquals(loaded, holder != null && holder.getTicketLevel() == expected,
                                    "holder at " + x + "," + y + "," + z);
                        }
                    }
                }
            }
        }
    }

    private static long key(int x, int y, int z) {
        return SectionPosKey.asLong(x, y, z);
    }
}
