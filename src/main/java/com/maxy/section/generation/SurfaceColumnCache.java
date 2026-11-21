package com.maxy.section.generation;

import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.IntSupplier;

import net.minecraft.core.SectionPos;

/**
 * Per-column values of {@code SurfaceSystem.getSurfaceDepth} and {@code getSurfaceSecondary}:
 * both are noise in (x, z) only, which vanilla evaluates once per chunk and every section SURFACE
 * pass used to evaluate again for all 256 block columns (a third of the stage). The sections of a
 * column share one cache in the column's generation context; SurfaceSystemMixin reads it while a
 * section pass runs ({@link #within}). Racing sections store the same value.
 */
public final class SurfaceColumnCache {
    static final long CACHE_KEY = Long.MIN_VALUE + 9L;
    private static final int MISSING_DEPTH = Integer.MIN_VALUE;
    private static final long MISSING_SECONDARY = Double.doubleToRawLongBits(Double.NaN) ^ 1L;
    private static final ThreadLocal<SurfaceColumnCache> CURRENT = new ThreadLocal<>();

    private final int chunkX;
    private final int chunkZ;
    private final AtomicIntegerArray depth = new AtomicIntegerArray(256);
    private final AtomicLongArray secondary = new AtomicLongArray(256);

    private SurfaceColumnCache(int chunkX, int chunkZ) {
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        for (int i = 0; i < 256; i++) {
            this.depth.set(i, MISSING_DEPTH);
            this.secondary.set(i, MISSING_SECONDARY);
        }
    }

    static SurfaceColumnCache of(ColumnGenerationContext column, int chunkX, int chunkZ) {
        return column.computeIfAbsent(CACHE_KEY, () -> new SurfaceColumnCache(chunkX, chunkZ));
    }

    static void within(SurfaceColumnCache cache, Runnable action) {
        SurfaceColumnCache outer = CURRENT.get();
        CURRENT.set(cache);
        try {
            action.run();
        } finally {
            if (outer == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(outer);
            }
        }
    }

    /** The active section pass's cache if (x, z) is in its column, else null. */
    @javax.annotation.Nullable
    public static SurfaceColumnCache current(int x, int z) {
        SurfaceColumnCache cache = CURRENT.get();
        return cache != null && SectionPos.blockToSectionCoord(x) == cache.chunkX
                && SectionPos.blockToSectionCoord(z) == cache.chunkZ ? cache : null;
    }

    public int depth(int x, int z, IntSupplier compute) {
        int index = (z & 15) << 4 | (x & 15);
        int value = this.depth.get(index);
        if (value == MISSING_DEPTH) {
            value = compute.getAsInt();
            this.depth.set(index, value);
        }
        return value;
    }

    public double secondary(int x, int z, java.util.function.DoubleSupplier compute) {
        int index = (z & 15) << 4 | (x & 15);
        long bits = this.secondary.get(index);
        if (bits == MISSING_SECONDARY) {
            double value = compute.getAsDouble();
            this.secondary.set(index, Double.doubleToRawLongBits(value));
            return value;
        }
        return Double.longBitsToDouble(bits);
    }
}
