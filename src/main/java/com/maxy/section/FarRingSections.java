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

    /**
     * @param center the player's section position (packed {@link SectionPosKey})
     * @param minSection the level's first section Y (inclusive)
     * @param maxSection the level's section Y bound (exclusive)
     */
    public static Result compute(
            long center, ViewRings rings, int minSection, int maxSection, SurfaceSource surface) {
        LongOpenHashSet positions = new LongOpenHashSet();
        int pending = 0;
        int centerX = SectionPosKey.x(center);
        int centerY = SectionPosKey.y(center);
        int centerZ = SectionPosKey.z(center);
        int far = rings.far();
        for (int dz = -far; dz <= far; dz++) {
            for (int dx = -far; dx <= far; dx++) {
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
                for (int y = Math.max(lowest, centerY - far); y <= Math.min(highest, centerY + far); y++) {
                    int distance = Math.max(Math.abs(dx), Math.max(Math.abs(y - centerY), Math.abs(dz)));
                    if (rings.ringOf(distance) == ViewRings.Ring.FAR) {
                        positions.add(SectionPosKey.asLong(columnX, y, columnZ));
                    }
                }
            }
        }
        return new Result(positions, pending);
    }
}
