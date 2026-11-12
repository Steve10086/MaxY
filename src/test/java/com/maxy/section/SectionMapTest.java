package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

class SectionMapTest {
    @Test
    void getOrCreateCreatesExactlyOneRowPerPosition() {
        SectionMap map = new SectionMap();
        long pos = key(1, 0, 1);

        assertNull(map.getSection(pos));
        assertEquals(SectionLevel.MAX_LEVEL + 1, map.getLevel(pos));

        SectionHolder holder = map.getOrCreate(pos, SectionLevel.FULL_SECTION_LEVEL);

        assertSame(holder, map.getSection(pos));
        assertSame(holder, map.getOrCreate(pos, SectionLevel.BLOCK_TICKING_LEVEL));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, holder.getTicketLevel());
        assertEquals(1, map.size());
        assertTrue(map.getChanged().contains(pos));
    }

    @Test
    void setLevelUpdatesTheExistingRowInPlace() {
        SectionMap map = new SectionMap();
        long pos = key(3, -1, 2);
        SectionHolder holder = map.getOrCreate(pos, SectionLevel.MAX_LEVEL);

        assertTrue(map.setLevel(pos, SectionLevel.FULL_SECTION_LEVEL));
        assertSame(holder, map.getSection(pos));
        assertEquals(SectionLevel.FULL_SECTION_LEVEL, holder.getTicketLevel());
        assertTrue(map.getChanged().contains(pos));

        map.clearChanged();
        assertFalse(map.setLevel(pos, SectionLevel.FULL_SECTION_LEVEL));
        assertFalse(map.getChanged().contains(pos));
        assertEquals(1, map.size());
    }

    @Test
    void setLevelWithoutARowDoesNotCreateOne() {
        SectionMap map = new SectionMap();
        long pos = key(4, 4, 4);

        assertFalse(map.setLevel(pos, SectionLevel.FULL_SECTION_LEVEL));
        assertNull(map.getSection(pos));
        assertEquals(0, map.size());
        assertEquals(SectionLevel.MAX_LEVEL + 1, map.getLevel(pos));
    }

    @Test
    void levelsAboveFullRemainRowsWithoutBeingDataRows() {
        SectionMap map = new SectionMap();
        long dataPos = key(0, 0, 0);
        long shellPos = key(1, 0, 0);
        SectionHolder dataHolder = map.getOrCreate(dataPos, SectionLevel.FULL_SECTION_LEVEL);
        SectionHolder shellHolder = map.getOrCreate(shellPos, SectionLevel.FULL_SECTION_LEVEL + 1);

        assertTrue(dataHolder.isInLevelGraph());
        assertTrue(dataHolder.isDataLevel());
        assertTrue(shellHolder.isInLevelGraph());
        assertFalse(shellHolder.isDataLevel());
        assertEquals(2, map.size());
    }

    @Test
    void removeDeletesTheOnlyRowForThePosition() {
        SectionMap map = new SectionMap();
        long pos = key(-2, 3, 7);
        map.getOrCreate(pos, SectionLevel.FULL_SECTION_LEVEL);
        map.markPendingUnload(pos);

        assertTrue(map.remove(pos));
        assertFalse(map.remove(pos));
        assertNull(map.getSection(pos));
        assertFalse(map.isPendingUnload(pos));
        assertEquals(0, map.size());
        assertEquals(0, map.pendingUnloadCount());
        assertEquals(SectionLevel.MAX_LEVEL + 1, map.getLevel(pos));
    }

    @Test
    void pendingUnloadsRecycleOnlyUnreferencedRowsWithoutFutures() {
        SectionMap map = new SectionMap();
        long plainPos = key(0, 0, 0);
        long referencedPos = key(1, 0, 0);
        long futurePos = key(2, 0, 0);
        SectionHolder plain = map.getOrCreate(plainPos, SectionLevel.MAX_LEVEL + 1);
        SectionHolder referenced = map.getOrCreate(referencedPos, SectionLevel.MAX_LEVEL + 1);
        SectionHolder withFuture = map.getOrCreate(futurePos, SectionLevel.MAX_LEVEL + 1);
        referenced.acquireReference();
        withFuture.setFuture(SectionStatus.FULL, new CompletableFuture<>());
        map.markPendingUnload(plainPos);
        map.markPendingUnload(referencedPos);
        map.markPendingUnload(futurePos);

        List<SectionHolder> unloaded = new ArrayList<>();
        assertEquals(1, map.processUnloads(5, unloaded::add));
        assertEquals(List.of(plain), unloaded);
        assertNull(map.getSection(plainPos));
        assertSame(referenced, map.getSection(referencedPos));
        assertSame(withFuture, map.getSection(futurePos));
        assertEquals(2, map.pendingUnloadCount());
        assertTrue(map.isPendingUnload(referencedPos));
        assertTrue(map.isPendingUnload(futurePos));

        referenced.releaseReference();
        withFuture.setFuture(SectionStatus.FULL, null);

        MapUnloadResult result = unloadRemaining(map, 10);
        assertEquals(2, result.processed());
        assertEquals(List.of(referenced, withFuture), result.unloaded());
        assertEquals(0, map.size());
        assertEquals(0, map.pendingUnloadCount());
    }

    @Test
    void pendingUnloadsRespectTheBudget() {
        SectionMap map = new SectionMap();
        List<SectionHolder> unloaded = new ArrayList<>();
        long first = key(0, 0, 0);
        long second = key(1, 0, 0);
        long third = key(2, 0, 0);
        SectionHolder firstHolder = map.getOrCreate(first, SectionLevel.MAX_LEVEL + 1);
        SectionHolder secondHolder = map.getOrCreate(second, SectionLevel.MAX_LEVEL + 1);
        SectionHolder thirdHolder = map.getOrCreate(third, SectionLevel.MAX_LEVEL + 1);
        map.markPendingUnload(first);
        map.markPendingUnload(second);
        map.markPendingUnload(third);

        assertEquals(3, map.pendingUnloadCount());
        assertEquals(2, map.processUnloads(2, unloaded::add));
        assertEquals(List.of(firstHolder, secondHolder), unloaded);
        assertEquals(1, map.pendingUnloadCount());

        assertEquals(1, map.processUnloads(5, unloaded::add));
        assertEquals(List.of(firstHolder, secondHolder, thirdHolder), unloaded);
        assertEquals(0, map.pendingUnloadCount());
        assertFalse(map.hasWork());
    }

    @Test
    void returningToTheLevelGraphWakesTheRow() {
        SectionMap map = new SectionMap();
        long pos = key(6, -2, 1);
        SectionHolder holder = map.getOrCreate(pos, SectionLevel.MAX_LEVEL + 1);
        map.markPendingUnload(pos);
        assertTrue(map.isPendingUnload(pos));

        assertTrue(map.setLevel(pos, SectionLevel.MAX_LEVEL));
        assertSame(holder, map.getSection(pos));
        assertFalse(map.isPendingUnload(pos));

        List<SectionHolder> unloaded = new ArrayList<>();
        assertEquals(0, map.processUnloads(5, unloaded::add));
        assertTrue(unloaded.isEmpty());
        assertEquals(SectionLevel.MAX_LEVEL, map.getLevel(pos));
    }

    @Test
    void markPendingUnloadIgnoresMissingRows() {
        SectionMap map = new SectionMap();
        long pos = key(9, 9, 9);

        map.markPendingUnload(pos);
        assertEquals(0, map.pendingUnloadCount());
        assertFalse(map.hasWork());
    }

    @Test
    void changedSetTracksEveryRowMutationAndCanBeCleared() {
        SectionMap map = new SectionMap();
        long pos = key(1, 2, 3);

        assertFalse(map.hasWork());
        map.getOrCreate(pos, SectionLevel.MAX_LEVEL);
        assertTrue(map.getChanged().contains(pos));
        assertTrue(map.hasWork());

        map.clearChanged();
        assertFalse(map.getChanged().contains(pos));
        assertFalse(map.hasWork());

        map.setLevel(pos, SectionLevel.FULL_SECTION_LEVEL);
        assertTrue(map.getChanged().contains(pos));

        map.clearChanged();
        map.remove(pos);
        assertFalse(map.getChanged().contains(pos));
        assertFalse(map.hasWork());
    }

    @Test
    void drainChangedKeepsReentrantChangesForTheNextTick() {
        SectionMap map = new SectionMap();
        long first = key(0, 0, 0);
        long reentrant = key(1, 0, 0);
        map.getOrCreate(first, SectionLevel.MAX_LEVEL);

        Set<Long> drained = map.drainChanged();
        assertTrue(drained.contains(first));
        assertTrue(map.getChanged().isEmpty());

        map.getOrCreate(reentrant, SectionLevel.MAX_LEVEL);

        assertTrue(map.getChanged().contains(reentrant));
        assertFalse(map.getChanged().contains(first));
        Set<Long> nextTick = map.drainChanged();
        assertEquals(Set.of(reentrant), nextTick);
        assertTrue(map.getChanged().isEmpty());
    }

    @Test
    void getAllSectionsIsAnImmutableSnapshotOfTheSingleTable() {
        SectionMap map = new SectionMap();
        long first = key(0, 0, 0);
        long second = key(0, 1, 0);
        SectionHolder firstHolder = map.getOrCreate(first, SectionLevel.FULL_SECTION_LEVEL);
        SectionHolder secondHolder = map.getOrCreate(second, SectionLevel.BLOCK_TICKING_LEVEL);

        List<SectionHolder> snapshot = map.getAllSections();
        assertEquals(2, snapshot.size());
        assertTrue(snapshot.contains(firstHolder));
        assertTrue(snapshot.contains(secondHolder));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(firstHolder));
        assertThrows(UnsupportedOperationException.class, snapshot::clear);

        map.remove(second);
        assertEquals(2, snapshot.size());
        assertEquals(1, map.getAllSections().size());
        assertNotNull(map.getSection(first));
    }

    @Test
    void byChunkIndexTracksOnlyHoldersInThatColumn() {
        SectionMap map = new SectionMap();
        long lower = key(2, -1, 3);
        long upper = key(2, 5, 3);
        long otherColumn = key(3, -1, 3);
        SectionHolder lowerHolder = map.getOrCreate(lower, SectionLevel.FULL_SECTION_LEVEL);
        SectionHolder upperHolder = map.getOrCreate(upper, SectionLevel.BLOCK_TICKING_LEVEL);
        map.getOrCreate(otherColumn, SectionLevel.FULL_SECTION_LEVEL);

        long chunkKey = SectionPosKey.chunkKey(lower);
        assertEquals(2, map.chunkSize(chunkKey));
        List<SectionHolder> holders = map.getByChunk(chunkKey);
        assertEquals(2, holders.size());
        assertEquals(List.of(lowerHolder, upperHolder), holders);
        assertTrue(holders.contains(lowerHolder));
        assertTrue(holders.contains(upperHolder));
        assertThrows(UnsupportedOperationException.class, () -> holders.add(lowerHolder));

        assertTrue(map.remove(lower));
        assertEquals(1, map.chunkSize(chunkKey));
        assertEquals(List.of(upperHolder), map.getByChunk(chunkKey));
    }

    @Test
    void byChunkIndexFollowsPendingUnloadRemoval() {
        SectionMap map = new SectionMap();
        long pos = key(-4, 2, 7);
        map.getOrCreate(pos, SectionLevel.MAX_LEVEL + 1);
        map.markPendingUnload(pos);
        long chunkKey = SectionPosKey.chunkKey(pos);
        assertEquals(1, map.chunkSize(chunkKey));

        List<SectionHolder> unloaded = new ArrayList<>();
        assertEquals(1, map.processUnloads(1, unloaded::add));
        assertEquals(0, map.chunkSize(chunkKey));
        assertTrue(map.getByChunk(chunkKey).isEmpty());
    }

    private static MapUnloadResult unloadRemaining(SectionMap map, int budget) {
        List<SectionHolder> unloaded = new ArrayList<>();
        int processed = map.processUnloads(budget, unloaded::add);
        return new MapUnloadResult(processed, unloaded);
    }

    private static long key(int x, int y, int z) {
        return SectionPosKey.asLong(x, y, z);
    }

    private record MapUnloadResult(int processed, List<SectionHolder> unloaded) {
    }
}
