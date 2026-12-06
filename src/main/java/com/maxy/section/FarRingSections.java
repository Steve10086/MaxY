package com.maxy.section;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * The sections of the far ring a player holds: in each column of the far ring, only the sections
 * its surface reaches (from the lowest to the highest surface block). A section is in the far ring
 * when its Chebyshev distance from the player's section is in (outer, far]; the inner and outer
 * rings are not part of this set (the view box holds them). A column whose surface is not known yet
 * is counted as pending, so the caller can retry it.
 *
 * <p>Pure logic with no Minecraft dependency: the runtime supplies each column's surface range.</p>
 */
public final class FarRingSections {
    /**
     * A far holder stays while the player is at most this many chunks past the far ring: moving back
     * and forth at the edge then keeps the same holders instead of unloading and reloading them.
     */
    public static final int HYSTERESIS = 1;

    private FarRingSections() {
    }

    /** The surface of a column: its lowest and highest surface block height, or null while unknown. */
    public interface SurfaceSource {
        @Nullable
        int[] surfaceRange(int columnX, int columnZ);
    }

    /** The far-ring sections, and the number of columns whose surface was not known. */
    public record Result(LongOpenHashSet positions, int pendingColumns) {
    }

    /** Without any holders already held: the far ring as it is now. */
    public static Result compute(long center, ViewRings rings, int minSection, int maxSection, SurfaceSource surface) {
        return compute(center, rings, minSection, maxSection, surface, null);
    }

    /**
     * @param center the player's section position (packed {@link SectionPosKey})
     * @param minSection the level's first section Y (inclusive)
     * @param maxSection the level's section Y bound (exclusive)
     * @param previous the far holders already held (for the hysteresis), or null
     */
    public static Result compute(
            long center, ViewRings rings, int minSection, int maxSection, SurfaceSource surface,
            @Nullable LongOpenHashSet previous) {
        return compute(center, rings, minSection, maxSection, surface, previous, 0);
    }

    /**
     * @param shell the surface's thickness in sections: every section within this Chebyshev distance
     *        of a surface section is held too (1: the 27 around it), so the air in front of the surface
     *        and the ground behind it arrive with it instead of showing as gaps
     */
    public static Result compute(
            long center, ViewRings rings, int minSection, int maxSection, SurfaceSource surface,
            @Nullable LongOpenHashSet previous, int shell) {
        LongOpenHashSet positions = new LongOpenHashSet();
        int pending = 0;
        int centerX = SectionPosKey.x(center);
        int centerY = SectionPosKey.y(center);
        int centerZ = SectionPosKey.z(center);
        int reach = rings.far() + HYSTERESIS;
        for (int dz = -reach; dz <= reach; dz++) {
            for (int dx = -reach; dx <= reach; dx++) {
                int columnX = centerX + dx;
                int columnZ = centerZ + dz;
                int[] range = surface.surfaceRange(columnX, columnZ);
                if (range == null) {
                    pending++;
                    continue;
                }
                // A heightmap value is the first air block above the surface: the top block is value - 1.
                int lowest = Math.max(minSection, Math.floorDiv(range[0] - 1, 16));
                int highest = Math.min(maxSection - 1, Math.floorDiv(range[1] - 1, 16));
                for (int y = Math.max(lowest, centerY - reach - shell); y <= Math.min(highest, centerY + reach + shell); y++) {
                    for (int oz = -shell; oz <= shell; oz++) {
                        for (int oy = -shell; oy <= shell; oy++) {
                            for (int ox = -shell; ox <= shell; ox++) {
                                int sy = y + oy;
                                if (sy < minSection || sy >= maxSection) {
                                    continue;
                                }
                                int distance = Math.max(Math.abs(dx + ox), Math.max(Math.abs(sy - centerY), Math.abs(dz + oz)));
                                long pos = SectionPosKey.asLong(columnX + ox, sy, columnZ + oz);
                                boolean far = rings.ringOf(distance) == ViewRings.Ring.FAR;
                                // Held at the ring's inner edge too: a section the player's step brought into the outer ring
                                // that its visibility does not hold (hidden) would otherwise be dropped to be taken again by
                                // the step back.
                                boolean held = previous != null && previous.contains(pos)
                                        && distance > rings.outer() - HYSTERESIS && distance <= reach;
                                if (far || held) {
                                    positions.add(pos);
                                }
                            }
                        }
                    }
                }
            }
        }
        return new Result(positions, pending);
    }
}
