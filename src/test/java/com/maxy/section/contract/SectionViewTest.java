package com.maxy.section.contract;

import java.util.concurrent.atomic.AtomicInteger;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionStatus;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SectionViewTest {
    private static final long LOADED = SectionPosKey.asLong(1, 2, 3);
    private static final long UNLOADED = SectionPosKey.asLong(4, 5, 6);

    @Test
    void returnsAccessForLoadedSectionOnly() {
        AtomicInteger calls = new AtomicInteger();
        SectionAccess access = new FakeAccess(LOADED);
        SectionView view = new SectionView(LoadedSectionSet.of(LOADED), pos -> {
            calls.incrementAndGet();
            return access;
        });

        assertSame(access, view.get(LOADED));
        assertEquals(1, calls.get());
    }

    @Test
    void unloadedSectionThrowsWithoutCallingAccessor() {
        AtomicInteger calls = new AtomicInteger();
        SectionView view = new SectionView(LoadedSectionSet.of(LOADED), pos -> {
            calls.incrementAndGet();
            return new FakeAccess(pos);
        });

        assertThrows(SectionContractViolationException.class, () -> view.get(UNLOADED));
        assertEquals(0, calls.get());
    }

    @Test
    void accessorReturningWrongPositionIsRejected() {
        SectionView view = new SectionView(LoadedSectionSet.of(LOADED), pos -> new FakeAccess(UNLOADED));
        assertThrows(SectionContractViolationException.class, () -> view.get(LOADED));
    }

    private record FakeAccess(long pos) implements SectionAccess {
        @Override
        public long getPos() {
            return this.pos;
        }

        @Override
        public SectionStatus getStatus() {
            return SectionStatus.FULL;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }
    }
}
