package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStore;

class SectionStoreTest {
    @Test
    void storeStartsEmptyAndStaysSparse() {
        SectionStore store = new SectionStore();

        assertEquals(0, store.size());
        assertNull(store.get(key(0, 0, 0)));

        store.getOrCreate(key(-100, -17, 200), SectionStatus.EMPTY);
        store.getOrCreate(key(100, 17, -200), SectionStatus.FULL);

        assertEquals(2, store.size());
        SectionData existing = store.getOrCreate(key(-100, -17, 200), SectionStatus.FULL);
        assertEquals(SectionStatus.EMPTY, existing.getStatus());
    }

    @Test
    void getOrCreateReturnsTheExistingEntry() {
        SectionStore store = new SectionStore();
        long pos = key(3, -4, 5);

        SectionData first = store.getOrCreate(pos, SectionStatus.BIOMES);
        SectionData second = store.getOrCreate(pos, SectionStatus.FULL);

        assertSame(first, second);
        assertEquals(pos, first.getPos());
        assertEquals(SectionStatus.BIOMES, first.getStatus());
        assertEquals(1, store.size());
        assertFalse(first.isDirty());
    }

    @Test
    void putReplacesTheEntryAtTheSamePosition() {
        SectionStore store = new SectionStore();
        long pos = key(1, 2, 3);
        SectionData first = new SectionData(pos, SectionStatus.EMPTY);
        SectionData second = new SectionData(pos, SectionStatus.FULL);

        assertNull(store.put(first));
        assertSame(first, store.get(pos));
        assertSame(first, store.put(second));
        assertSame(second, store.get(pos));
        assertEquals(1, store.size());
    }

    @Test
    void dirtyCountOnlyIncludesStoredDirtySections() {
        SectionStore store = new SectionStore();
        long first = key(0, 0, 0);
        long second = key(0, 1, 0);
        long missing = key(9, 9, 9);

        store.getOrCreate(first, SectionStatus.EMPTY);
        store.getOrCreate(second, SectionStatus.EMPTY);
        assertEquals(0, store.dirtyCount());

        store.markDirty(first);
        assertEquals(1, store.dirtyCount());
        assertTrue(store.get(first).isDirty());

        store.markDirty(missing);
        assertEquals(1, store.dirtyCount());

        store.get(first).clearDirty();
        assertEquals(0, store.dirtyCount());

        store.get(second).markDirty();
        assertEquals(1, store.dirtyCount());

        store.remove(first);
        assertEquals(1, store.size());
        assertEquals(1, store.dirtyCount());

        store.remove(second);
        assertEquals(0, store.size());
        assertEquals(0, store.dirtyCount());
    }

    @Test
    void getDirtySectionsReturnsAnImmutableSnapshot() {
        SectionStore store = new SectionStore();
        long first = key(-1, 0, -1);
        long second = key(1, 0, 1);

        store.getOrCreate(first, SectionStatus.EMPTY);
        store.markDirty(first);
        List<SectionData> snapshot = store.getDirtySections();

        assertEquals(1, snapshot.size());
        assertSame(store.get(first), snapshot.get(0));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(null));
        assertThrows(UnsupportedOperationException.class, snapshot::clear);

        store.getOrCreate(second, SectionStatus.EMPTY);
        store.markDirty(second);

        assertEquals(1, snapshot.size());
        assertEquals(2, store.getDirtySections().size());
    }

    @Test
    void getByChunkGroupsSectionsOfTheSameColumn() {
        SectionStore store = new SectionStore();
        long first = key(3, -4, 5);
        long second = key(3, 0, 5);
        long third = key(3, 7, 5);

        store.getOrCreate(first, SectionStatus.EMPTY);
        store.getOrCreate(second, SectionStatus.FULL);
        store.getOrCreate(third, SectionStatus.EMPTY);

        List<SectionData> sections = store.getByChunk(SectionPosKey.chunkKey(first));
        assertEquals(3, sections.size());
        assertSame(store.get(first), sections.get(0));
        assertSame(store.get(second), sections.get(1));
        assertSame(store.get(third), sections.get(2));
        assertEquals(1, store.chunkCount());
    }

    @Test
    void getByChunkKeepsColumnsIsolated() {
        SectionStore store = new SectionStore();
        long first = key(0, 0, 0);
        long sameXOtherZ = key(0, 0, 1);
        long otherXSameZ = key(1, 0, 0);

        store.getOrCreate(first, SectionStatus.EMPTY);
        store.getOrCreate(sameXOtherZ, SectionStatus.EMPTY);
        store.getOrCreate(otherXSameZ, SectionStatus.EMPTY);

        assertEquals(1, store.getByChunk(SectionPosKey.chunkKey(first)).size());
        assertEquals(1, store.getByChunk(SectionPosKey.chunkKey(sameXOtherZ)).size());
        assertEquals(1, store.getByChunk(SectionPosKey.chunkKey(otherXSameZ)).size());
        assertEquals(3, store.chunkCount());
        assertEquals(List.of(), store.getByChunk(SectionPosKey.chunkKey(key(9, 0, 9))));
    }

    @Test
    void removeUpdatesTheChunkIndex() {
        SectionStore store = new SectionStore();
        long first = key(-2, 0, 4);
        long second = key(-2, 1, 4);
        long chunkKey = SectionPosKey.chunkKey(first);

        store.getOrCreate(first, SectionStatus.EMPTY);
        store.getOrCreate(second, SectionStatus.FULL);

        assertSame(store.get(first), store.remove(first));
        assertEquals(1, store.getByChunk(chunkKey).size());
        assertSame(store.get(second), store.getByChunk(chunkKey).get(0));

        store.remove(second);
        assertEquals(List.of(), store.getByChunk(chunkKey));
        assertEquals(0, store.chunkCount());

        assertNull(store.remove(key(8, 8, 8)));
        assertEquals(0, store.chunkCount());
    }

    @Test
    void getByChunkReturnsAnImmutableSnapshot() {
        SectionStore store = new SectionStore();
        long first = key(4, 0, -4);
        long chunkKey = SectionPosKey.chunkKey(first);

        store.getOrCreate(first, SectionStatus.EMPTY);
        List<SectionData> snapshot = store.getByChunk(chunkKey);

        assertEquals(1, snapshot.size());
        assertSame(store.get(first), snapshot.get(0));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(null));
        assertThrows(UnsupportedOperationException.class, snapshot::clear);

        store.getOrCreate(key(4, 1, -4), SectionStatus.EMPTY);
        assertEquals(1, snapshot.size());
        assertEquals(2, store.getByChunk(chunkKey).size());
    }

    @Test
    void dataTracksStatusAccessTickAndEmptiness() {
        long pos = key(2, -5, 8);
        SectionData data = new SectionData(pos, SectionStatus.SURFACE);

        assertEquals(pos, data.getPos());
        assertEquals(SectionStatus.SURFACE, data.getStatus());
        assertNull(data.getAccess());
        assertTrue(data.isEmpty());
        assertEquals(0, data.getLastAccessTick());

        data.setStatus(SectionStatus.FULL);
        assertEquals(SectionStatus.FULL, data.getStatus());

        data.touch(120L);
        assertEquals(120L, data.getLastAccessTick());
        data.setLastAccessTick(240L);
        assertEquals(240L, data.getLastAccessTick());

        data.setDirty(true);
        assertTrue(data.isDirty());
        data.clearDirty();
        assertFalse(data.isDirty());
        data.markDirty();
        assertTrue(data.isDirty());

        data.setAccess(new TestAccess(pos, SectionStatus.FULL, true));
        assertTrue(data.isEmpty());
        data.setAccess(new TestAccess(pos, SectionStatus.FULL, false));
        assertFalse(data.isEmpty());
        data.setAccess(null);
        assertTrue(data.isEmpty());
    }

    @Test
    void forEachVisitsOnlyStoredSectionsAndClearRemovesAll() {
        SectionStore store = new SectionStore();
        long first = key(0, 0, 0);
        long second = key(0, 0, 1);
        store.getOrCreate(first, SectionStatus.EMPTY);
        store.getOrCreate(second, SectionStatus.FULL);
        List<Long> visited = new ArrayList<>();

        store.forEach((pos, data) -> {
            assertEquals(pos, data.getPos());
            visited.add(pos);
        });

        assertEquals(List.of(first, second), visited);

        store.clear();
        assertEquals(0, store.size());
        assertNull(store.get(first));
        assertEquals(0, store.dirtyCount());
    }

    private static long key(int x, int y, int z) {
        return SectionPosKey.asLong(x, y, z);
    }

    private static final class TestAccess implements SectionAccess {
        private final long pos;
        private final SectionStatus status;
        private final boolean empty;

        private TestAccess(long pos, SectionStatus status, boolean empty) {
            this.pos = pos;
            this.status = status;
            this.empty = empty;
        }

        @Override
        public long getPos() {
            return this.pos;
        }

        @Override
        public SectionStatus getStatus() {
            return this.status;
        }

        @Override
        public boolean isEmpty() {
            return this.empty;
        }
    }
}
