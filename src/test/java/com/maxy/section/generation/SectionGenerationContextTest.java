package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.maxy.section.SectionAccess;

class SectionGenerationContextTest {
    @Test
    void columnDataIsComputedOnceAndCachedByColumnKey() {
        ColumnGenerationContext column = new ColumnGenerationContext(7L);
        AtomicInteger calls = new AtomicInteger();

        String first = column.computeIfAbsent(11L, () -> "biome-" + calls.incrementAndGet());
        String second = column.computeIfAbsent(11L, () -> "biome-" + calls.incrementAndGet());

        assertEquals("biome-1", first);
        assertSame(first, second);
        assertEquals(1, calls.get());
        assertEquals(1, column.cachedEntryCount());
    }

    @Test
    void deferredDataIsNotComputedUntilRequested() {
        AtomicInteger calls = new AtomicInteger();
        TestContext context = new TestContext();

        assertEquals(0, calls.get());
        assertEquals("cave", context.deferred(3L, () -> {
            calls.incrementAndGet();
            return "cave";
        }));
        assertEquals(1, calls.get());
        assertEquals("cave", context.deferred(3L, () -> {
            calls.incrementAndGet();
            return "other";
        }));
        assertEquals(1, calls.get());
    }

    @Test
    void defaultContextCachesDeferredValuesPerKey() {
        ColumnGenerationContext column = new ColumnGenerationContext(1L);
        DefaultSectionGenerationContext context = new DefaultSectionGenerationContext(2L, null, column);

        assertEquals("a", context.deferred(1L, () -> "a"));
        assertEquals("a", context.deferred(1L, () -> "b"));
        assertEquals(1, context.deferredEntryCount());
        assertEquals(1L, context.column().columnKey());
    }

    private static final class TestContext implements SectionGenerationContext {
        private final ColumnGenerationContext column = new ColumnGenerationContext(1L);
        private final Map<Long, Object> deferred = new HashMap<>();

        @Override
        public long sectionPos() {
            return 1L;
        }

        @Override
        public SectionAccess access() {
            return null;
        }

        @Override
        public ColumnGenerationContext column() {
            return this.column;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T deferred(long key, Supplier<T> supplier) {
            Object existing = this.deferred.get(key);
            if (existing != null) {
                return (T) existing;
            }

            T value = supplier.get();
            this.deferred.put(key, value);
            return value;
        }
    }
}
