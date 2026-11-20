package com.maxy.section.generation;

import java.util.function.Supplier;

import javax.annotation.Nullable;

/**
 * Heightmaps restricted to the blocks below a Y ("height band"), for worlds that stack terrains
 * in one column (tiered world types). While a band is active on this thread, column heightmap
 * queries answer for the column below the band's top instead of the whole column.
 */
public final class HeightBand {
    private static final ThreadLocal<Integer> TOP = new ThreadLocal<>();

    private HeightBand() {
    }

    /** Top (exclusive) of the active band, or null for whole-column heightmaps. */
    @Nullable
    public static Integer current() {
        return TOP.get();
    }

    public static <T> T within(@Nullable Integer top, Supplier<T> action) {
        if (top == null) {
            return action.get();
        }
        Integer outer = TOP.get();
        TOP.set(top);
        try {
            return action.get();
        } finally {
            if (outer == null) {
                TOP.remove();
            } else {
                TOP.set(outer);
            }
        }
    }
}
