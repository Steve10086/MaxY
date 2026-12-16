package com.maxy.section;

import java.util.stream.IntStream;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * The sections of the far ring a player holds: in each column of the far ring, only the sections
 * the column's source names (its surface layer, plus any the generator adds: see
 * {@code com.maxy.api.FarSections}). A section is in the far ring when its Chebyshev distance from
 * the player's section is in (outer, far]; the inner and outer rings are not part of this set (the
 * view box holds them). A column not known yet is counted as pending, so the caller can retry it.
 *
 * <p>Pure logic with no Minecraft dependency: the runtime supplies each column's sections.</p>
 */
public final class FarRingSections {
    /**
     * A far holder stays while the player is at most this many chunks past the far ring: moving back
     * and forth at the edge then keeps the same holders instead of unloading and reloading them.
     */
    public static final int HYSTERESIS = 1;

    private FarRingSections() {
    }

    /** The section Ys the far ring loads in a column, in any order, or null while unknown. */
    public interface ColumnSource {
        @Nullable
        int[] sections(int columnX, int columnZ);
    }

    /** The far-ring sections, and the number of columns that were not known. */
    public record Result(LongOpenHashSet positions, int pendingColumns) {
    }

    /**
     * The sections from the lowest to the highest surface block of a column. A heightmap value is the
     * first air block above the surface: the top block is value - 1.
     */
    public static int[] surfaceLayer(int lowestHeight, int highestHeight, int minSection, int maxSection) {
        int lowest = Math.max(minSection, Math.floorDiv(lowestHeight - 1, 16));
        int highest = Math.min(maxSection - 1, Math.floorDiv(highestHeight - 1, 16));
        return lowest > highest ? new int[0] : IntStream.rangeClosed(lowest, highest).toArray();
    }

    /**
     * A pit's faces (World 2's far sections): when the pit of this column or of a neighbour (whose air may lie right
     * past the border) opens down to {@code deepestOpening(chunkX, chunkZ)} (MAX_VALUE: none), every section from
     * there, less {@code margin} blocks, up to the surface is surface and not air.
     */
    public static void declareFaces(int chunkX, int chunkZ, java.util.function.IntBinaryOperator deepestOpening, int margin,
            it.unimi.dsi.fastutil.ints.IntSet surface, it.unimi.dsi.fastutil.ints.IntSet air) {
        int deepest = Math.min(deepestOpening.applyAsInt(chunkX, chunkZ),
                Math.min(Math.min(deepestOpening.applyAsInt(chunkX - 1, chunkZ), deepestOpening.applyAsInt(chunkX + 1, chunkZ)),
                        Math.min(deepestOpening.applyAsInt(chunkX, chunkZ - 1), deepestOpening.applyAsInt(chunkX, chunkZ + 1))));
        if (deepest == Integer.MAX_VALUE || surface.isEmpty()) {
            return;
        }
        int top = Integer.MIN_VALUE;
        for (it.unimi.dsi.fastutil.ints.IntIterator each = surface.iterator(); each.hasNext();) {
            top = Math.max(top, each.nextInt());
        }
        for (int y = Math.floorDiv(deepest - margin, 16); y < top; y++) {
            surface.add(y);
            air.remove(y);
        }
    }

    /** The sections above the surface layer, up to the level's top: open air. */
    public static int[] airLayer(int highestHeight, int minSection, int maxSection) {
        return airSet(highestHeight, minSection, maxSection).toIntArray();
    }

    /** {@link #airLayer} as a set whose size in memory does not follow the level's height. */
    public static SectionRangeSet airSet(int highestHeight, int minSection, int maxSection) {
        int lowest = Math.max(minSection, Math.floorDiv(highestHeight - 1, 16) + 1);
        return new SectionRangeSet(Math.min(lowest, maxSection), maxSection);
    }

    /**
     * What a column declares to the far ring and the client: the sections it loads, and the sections that
     * are open air (see {@code com.maxy.api.FarSections}). A section in neither is solid when not held.
     */
    public record Column(int[] surface, int[] air) {
    }

    /**
     * A ring releases only sections of its own range or farther. What the far ring no longer names but now
     * lies in the outer ring is added to {@code outer}: the outer ring keeps or releases it at its own next
     * update. (Inside the inner ring the view box holds it.)
     */
    public static void handInward(
            long center, ViewRings rings, LongOpenHashSet previousFar, LongOpenHashSet far, LongOpenHashSet outer) {
        for (long pos : previousFar) {
            if (!far.contains(pos) && rings.ringOf(distance(pos, center)) == ViewRings.Ring.OUTER) {
                outer.add(pos);
            }
        }
    }

    private static int distance(long pos, long center) {
        return Math.max(Math.abs(SectionPosKey.x(pos) - SectionPosKey.x(center)),
                Math.max(Math.abs(SectionPosKey.y(pos) - SectionPosKey.y(center)),
                        Math.abs(SectionPosKey.z(pos) - SectionPosKey.z(center))));
    }

    /** Without any holders already held: the far ring as it is now. */
    public static Result compute(long center, ViewRings rings, int minSection, int maxSection, ColumnSource source) {
        return compute(center, rings, minSection, maxSection, source, null);
    }

    /**
     * @param center the player's section position (packed {@link SectionPosKey})
     * @param minSection the level's first section Y (inclusive)
     * @param maxSection the level's section Y bound (exclusive)
     * @param previous the far holders already held (for the hysteresis), or null
     */
    public static Result compute(
            long center, ViewRings rings, int minSection, int maxSection, ColumnSource source,
            @Nullable LongOpenHashSet previous) {
        return compute(center, rings, minSection, maxSection, source, previous, 0);
    }

    /**
     * @param shell the thickness in sections around each named section: every section within this
     *        Chebyshev distance of one is held too (1: the 27 around it), so the air in front of the
     *        surface and the ground behind it arrive with it instead of showing as gaps
     */
    public static Result compute(
            long center, ViewRings rings, int minSection, int maxSection, ColumnSource source,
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
                int[] sections = source.sections(columnX, columnZ);
                if (sections == null) {
                    pending++;
                    continue;
                }
                for (int y : sections) {
                    // A generator may name sections outside the level: they bring no shell with them.
                    if (y < minSection || y >= maxSection || Math.abs(y - centerY) > reach + shell) {
                        continue;
                    }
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
