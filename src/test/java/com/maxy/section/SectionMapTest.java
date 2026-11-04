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

class SectionMapTest {
    @Test
    void putGetAndRemoveOnlyTouchUpdatingView() {
        SectionMap map = new SectionMap();
        long pos = key(1, 0, 1);
        SectionHolder holder = new SectionHolder(pos);

        assertNull(map.getUpdatingSection(pos));
        assertNull(map.getVisibleSection(pos));
        assertNull(map.putUpdatingSection(pos, holder));
        assertSame(holder, map.getUpdatingSection(pos));
        assertNull(map.getVisibleSection(pos));
        assertEquals(1, map.size());
        assertEquals(0, map.visibleSize());

        SectionHolder replacement = new SectionHolder(pos);
        assertSame(holder, map.putUpdatingSection(pos, replacement));
        assertSame(replacement, map.getUpdatingSection(pos));

        assertSame(replacement, map.removeUpdatingSection(pos));
        assertNull(map.getUpdatingSection(pos));
        assertEquals(0, map.size());
        assertNull(map.removeUpdatingSection(pos));
    }

    @Test
    void getSectionFindsUpdatingVisibleAndPendingHolders() {
        SectionMap map = new SectionMap();
        long updatingPos = key(0, 0, 0);
        long visiblePos = key(1, 0, 0);
        long pendingPos = key(2, 0, 0);
        SectionHolder updatingHolder = new SectionHolder(updatingPos);
        SectionHolder visibleHolder = new SectionHolder(visiblePos);
        SectionHolder pendingHolder = new SectionHolder(pendingPos);

        assertNull(map.getSection(updatingPos));

        map.putUpdatingSection(updatingPos, updatingHolder);
        assertSame(updatingHolder, map.getSection(updatingPos));

        map.putUpdatingSection(visiblePos, visibleHolder);
        map.promote();
        map.removeUpdatingSection(visiblePos);
        assertNull(map.getUpdatingSection(visiblePos));
        assertSame(visibleHolder, map.getVisibleSection(visiblePos));
        assertSame(visibleHolder, map.getSection(visiblePos));

        map.putUpdatingSection(pendingPos, pendingHolder);
        map.scheduleUnload(pendingPos, pendingHolder);
        assertNull(map.getUpdatingSection(pendingPos));
        assertNull(map.getVisibleSection(pendingPos));
        assertSame(pendingHolder, map.getSection(pendingPos));
    }

    @Test
    void getSectionPrefersUpdatingThenVisibleOverPending() {
        SectionMap map = new SectionMap();
        long pos = key(3, -1, 2);
        SectionHolder visibleHolder = new SectionHolder(pos);
        SectionHolder updatingHolder = new SectionHolder(pos);

        map.putUpdatingSection(pos, visibleHolder);
        map.promote();
        map.putUpdatingSection(pos, updatingHolder);

        assertSame(updatingHolder, map.getSection(pos));
        assertSame(visibleHolder, map.getVisibleSection(pos));

        SectionHolder pendingHolder = new SectionHolder(pos);
        map.removeUpdatingSection(pos);
        map.scheduleUnload(pos, pendingHolder);

        assertSame(visibleHolder, map.getSection(pos));
        assertSame(pendingHolder, map.getPendingUnloadSections().get(0));
    }

    @Test
    void promoteCopiesUpdatingIntoVisibleAsSnapshot() {
        SectionMap map = new SectionMap();
        long first = key(0, 0, 0);
        long second = key(2, 1, -3);
        SectionHolder firstHolder = new SectionHolder(first);
        SectionHolder secondHolder = new SectionHolder(second);

        map.putUpdatingSection(first, firstHolder);
        assertTrue(map.promote());
        assertSame(firstHolder, map.getVisibleSection(first));
        assertEquals(1, map.visibleSize());
        assertFalse(map.promote());

        map.putUpdatingSection(second, secondHolder);
        map.removeUpdatingSection(first);

        assertSame(firstHolder, map.getVisibleSection(first));
        assertNull(map.getVisibleSection(second));
        assertEquals(1, map.size());
        assertEquals(1, map.visibleSize());

        assertTrue(map.promote());
        assertNull(map.getVisibleSection(first));
        assertSame(secondHolder, map.getVisibleSection(second));
        assertEquals(1, map.visibleSize());
    }

    @Test
    void visibleSectionsAreAnImmutableSnapshot() {
        SectionMap map = new SectionMap();
        long first = key(0, 0, 0);
        long second = key(0, 1, 0);
        SectionHolder firstHolder = new SectionHolder(first);
        SectionHolder secondHolder = new SectionHolder(second);

        map.putUpdatingSection(first, firstHolder);
        map.promote();
        List<SectionHolder> snapshot = map.getVisibleSections();

        assertEquals(1, snapshot.size());
        assertSame(firstHolder, snapshot.get(0));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(secondHolder));
        assertThrows(UnsupportedOperationException.class, snapshot::clear);

        map.putUpdatingSection(second, secondHolder);
        map.promote();

        assertEquals(1, snapshot.size());
        assertEquals(2, map.getVisibleSections().size());
    }

    @Test
    void processUnloadsRespectsTheBudget() {
        SectionMap map = new SectionMap();
        List<SectionHolder> unloaded = new ArrayList<>();
        long first = key(0, 0, 0);
        long second = key(1, 0, 0);
        long third = key(2, 0, 0);
        SectionHolder firstHolder = new SectionHolder(first);
        SectionHolder secondHolder = new SectionHolder(second);
        SectionHolder thirdHolder = new SectionHolder(third);

        map.putUpdatingSection(first, firstHolder);
        map.scheduleUnload(first, firstHolder);
        map.putUpdatingSection(second, secondHolder);
        map.scheduleUnload(second, secondHolder);
        map.putUpdatingSection(third, thirdHolder);
        map.scheduleUnload(third, thirdHolder);

        assertEquals(3, map.pendingUnloadCount());
        assertTrue(map.hasWork());

        assertEquals(2, map.processUnloads(2, unloaded::add));
        assertEquals(List.of(firstHolder, secondHolder), unloaded);
        assertEquals(1, map.pendingUnloadCount());

        assertEquals(1, map.processUnloads(5, unloaded::add));
        assertEquals(List.of(firstHolder, secondHolder, thirdHolder), unloaded);
        assertEquals(0, map.pendingUnloadCount());

        assertFalse(map.promote());
        assertFalse(map.hasWork());
    }

    @Test
    void toDropIsForcedEvenWithoutBudget() {
        SectionMap map = new SectionMap();
        long pendingPos = key(0, 0, 0);
        long forcedPos = key(1, 0, 0);
        SectionHolder pendingHolder = new SectionHolder(pendingPos);
        SectionHolder forcedHolder = new SectionHolder(forcedPos);

        map.putUpdatingSection(pendingPos, pendingHolder);
        map.scheduleUnload(pendingPos, pendingHolder);
        map.putUpdatingSection(forcedPos, forcedHolder);
        map.promote();
        map.markToDrop(forcedPos);

        assertTrue(map.getToDrop().contains(forcedPos));

        List<SectionHolder> unloaded = new ArrayList<>();
        assertEquals(1, map.processUnloads(0, unloaded::add));
        assertEquals(List.of(forcedHolder), unloaded);
        assertNull(map.getUpdatingSection(forcedPos));
        assertNull(map.getVisibleSection(forcedPos));
        assertEquals(1, map.pendingUnloadCount());
        assertTrue(map.getToDrop().isEmpty());
        assertTrue(map.hasWork());

        assertEquals(1, map.processUnloads(1, unloaded::add));
        assertEquals(List.of(forcedHolder, pendingHolder), unloaded);
        assertEquals(0, map.pendingUnloadCount());
        assertFalse(map.hasWork());
    }

    @Test
    void modifiedTracksPendingPromotion() {
        SectionMap map = new SectionMap();
        long pos = key(0, 0, 0);
        SectionHolder holder = new SectionHolder(pos);

        assertFalse(map.isModified());
        assertFalse(map.hasWork());

        map.markModified();
        assertTrue(map.isModified());
        assertTrue(map.hasWork());

        map.promote();
        assertFalse(map.isModified());
        assertFalse(map.hasWork());

        map.putUpdatingSection(pos, holder);
        assertTrue(map.isModified());
        assertTrue(map.hasWork());

        map.promote();
        assertFalse(map.isModified());
        assertFalse(map.hasWork());

        map.removeUpdatingSection(pos);
        assertTrue(map.isModified());
        assertTrue(map.hasWork());

        assertTrue(map.promote());
        assertFalse(map.isModified());
        assertFalse(map.hasWork());
    }

    private static long key(int x, int y, int z) {
        return SectionPosKey.asLong(x, y, z);
    }
}
