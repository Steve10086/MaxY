package com.maxy.section.generation;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import javax.annotation.Nullable;

/**
 * Heightmaps restricted to the blocks below a Y ("height band"), for worlds that stack terrains
 * in one column (tiered world types). While a band is active on this thread, column heightmap
 * queries answer for the column below the band's top instead of the whole column.
 */
public final class HeightBand {
    private static final ThreadLocal<Integer> TOP = new ThreadLocal<>();
    /** Fast global guard: zero when no thread has an active height band, avoiding ThreadLocalMap misses on hot paths. */
    private static final AtomicInteger ACTIVE_DEPTH = new AtomicInteger();

    private HeightBand() {
    }

    /** Top (exclusive) of the active band, or null for whole-column heightmaps. */
    @Nullable
    public static Integer current() {
        if (ACTIVE_DEPTH.get() == 0) {
            return null;
        }
        return TOP.get();
    }

    public static <T> T within(@Nullable Integer top, Supplier<T> action) {
        if (top == null) {
            return action.get();
        }
        Integer outer = TOP.get();
        ACTIVE_DEPTH.incrementAndGet();
        TOP.set(top);
        try {
            return action.get();
        } finally {
            // Keep the slot in ThreadLocalMap (setting null rather than remove()) so subsequent
            // reads on pooled worker/server threads do not fall into ThreadLocalMap.getEntryAfterMiss.
            TOP.set(outer);
            ACTIVE_DEPTH.decrementAndGet();
        }
    }
}
