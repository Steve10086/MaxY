package com.maxy.world;

/**
 * 1.0's coordinate limit: X, Y and Z all lie in [-LIMIT, LIMIT). BlockPos packs three 21/22/21-bit fields into a long
 * once its static initializer is told the horizontal limit is {@link #LIMIT} (X and Z 21 bits, Y the 22 that remain,
 * see BlockPosPackMixin), and every place vanilla bounds a coordinate at 30 million or 20 million is moved to the same
 * number so nothing reaches a value the packing would wrap.
 */
public final class CoordinateLimits {
    public static final int LIMIT = 1_000_000;
    public static final double LIMIT_D = LIMIT;

    private CoordinateLimits() {
    }
}
