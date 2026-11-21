package com.maxy.section.generation;

import java.util.Arrays;
import java.util.Objects;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;

/**
 * Immutable run-length profile of the vanilla {@code NOISE}-stage block column for each of the
 * 16x16 block columns of one chunk column.
 *
 * <p>Vanilla {@code SurfaceSystem.buildSurface} walks every block column from the surface down to
 * the build bottom and only ever reads blocks that have not been surfaced yet, i.e. the raw
 * {@code NOISE} result: the stone depth above a block, the water height above it and the bottom of
 * its stone run all derive from that raw column. A section-scoped surface pass therefore needs the
 * raw column outside its own 16 blocks. This profile records it once per column (in the same pass
 * that produces the column heightmaps) as a list of runs, so a section reads it in
 * {@code O(log runs)} instead of re-sampling noise or depending on neighbour sections.</p>
 *
 * <p>Runs are stored top-down per block column: run {@code k} covers {@code tops[k]} down to
 * {@code tops[k + 1] + 1} (the last run continues to {@link #minY()}). Positions above the first
 * run or below {@link #minY()} are {@link #AIR}.</p>
 *
 * <p>{@link #maxY()} is the top of the evaluated range: the noise range, or a
 * {@link com.maxy.api.ColumnNoiseWindow}'s top, above which the profile is air by declaration
 * while sections there still hold real noise.</p>
 */
public final class ColumnNoiseProfile {
    public static final byte AIR = 0;
    /** The generator's default block (stone in the overworld). */
    public static final byte DEFAULT_SOLID = 1;
    /** Any other solid, non-fluid noise block (ore veins, deepslate veins, ...). */
    public static final byte OTHER_SOLID = 2;
    /** A fluid that is not lava (the generator's default fluid / aquifer water). */
    public static final byte WATER = 3;
    public static final byte LAVA = 4;

    private static final int COLUMNS = ColumnMetadata.SURFACE_VALUE_COUNT;

    private final int minY;
    private final int maxY;
    private final int[] offsets;
    private final int[] tops;
    private final byte[] categories;

    public ColumnNoiseProfile(int minY, int maxY, int[] offsets, int[] tops, byte[] categories) {
        Objects.requireNonNull(offsets, "offsets");
        Objects.requireNonNull(tops, "tops");
        Objects.requireNonNull(categories, "categories");
        if (offsets.length != COLUMNS + 1) {
            throw new IllegalArgumentException("Noise profile needs " + (COLUMNS + 1) + " offsets");
        }
        if (tops.length != categories.length || offsets[COLUMNS] != tops.length || offsets[0] != 0) {
            throw new IllegalArgumentException("Noise profile run arrays are inconsistent");
        }
        for (int index = 0; index < COLUMNS; index++) {
            if (offsets[index] > offsets[index + 1]) {
                throw new IllegalArgumentException("Noise profile offsets must be monotonic");
            }
        }
        this.minY = minY;
        this.maxY = maxY;
        this.offsets = offsets.clone();
        this.tops = tops.clone();
        this.categories = categories.clone();
    }

    public int minY() {
        return this.minY;
    }

    /** Top of the evaluated range (see the class comment). */
    public int maxY() {
        return this.maxY;
    }

    public int runCount() {
        return this.tops.length;
    }

    int[] offsetsView() {
        return this.offsets;
    }

    int[] topsView() {
        return this.tops;
    }

    byte[] categoriesView() {
        return this.categories;
    }

    /**
     * The top of the highest non-air run of local block column {@code (x, z)} (inclusive), or
     * {@link Integer#MIN_VALUE} if the column is air throughout its evaluated range.
     */
    public int highestNonAir(int localX, int localZ) {
        int column = column(localX, localZ);
        for (int run = this.offsets[column]; run < this.offsets[column + 1]; run++) {
            if (this.categories[run] != AIR) {
                return this.tops[run];
            }
        }
        return Integer.MIN_VALUE;
    }

    /** Raw {@code NOISE}-stage category at {@code y} for local block column {@code (x, z)}. */
    public byte category(int localX, int localZ, int y) {
        int column = column(localX, localZ);
        int start = this.offsets[column];
        int end = this.offsets[column + 1];
        if (start == end || y < this.minY || y > this.tops[start]) {
            return AIR;
        }

        // tops[start..end) is strictly descending; find the last run whose top is >= y.
        int low = start;
        int high = end - 1;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (this.tops[mid] >= y) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return this.categories[low];
    }

    /**
     * Replays vanilla {@code SurfaceSystem.buildSurface}'s per-column state machine over
     * {@code [toY, fromY]} top-down and returns it packed as {@code (stoneAbove << 32) | waterHeight}:
     * air resets both, a fluid sets the water height to {@code y + 1} if unset, any other block
     * increments the stone depth. Runs are visited whole, so this costs {@code O(runs)}, not
     * {@code O(height)}.
     */
    public long surfaceScanState(int localX, int localZ, int fromY, int toY) {
        int column = column(localX, localZ);
        int start = this.offsets[column];
        int end = this.offsets[column + 1];
        int stoneAbove = 0;
        int waterHeight = Integer.MIN_VALUE;
        for (int run = start; run < end; run++) {
            int hi = Math.min(this.tops[run], fromY);
            int lo = Math.max(run + 1 < end ? this.tops[run + 1] + 1 : this.minY, toY);
            if (hi < lo) {
                if (this.tops[run] < toY) {
                    break;
                }
                continue;
            }
            switch (this.categories[run]) {
                case AIR -> {
                    stoneAbove = 0;
                    waterHeight = Integer.MIN_VALUE;
                }
                case WATER, LAVA -> {
                    if (waterHeight == Integer.MIN_VALUE) {
                        waterHeight = hi + 1;
                    }
                }
                default -> stoneAbove += hi - lo + 1;
            }
        }
        // Everything above the first run (and the vanilla start at surface + 1) is air: a reset,
        // which only matters when fromY is above the first run and no run was visited.
        return ((long) stoneAbove << 32) | (waterHeight & 0xFFFFFFFFL);
    }

    /**
     * Bottom of the solid (non-air, non-fluid) run containing {@code y}: the lowest {@code b} with
     * every block of {@code [b, y]} solid, i.e. vanilla {@code buildSurface}'s stone-run bottom
     * ({@code SurfaceSystem.isStone}). {@code y + 1} when {@code y} itself is not solid. Below
     * {@link #minY()} the column is air, as in vanilla's chunk. Costs {@code O(runs)}.
     */
    public int solidRunBottom(int localX, int localZ, int y) {
        int column = column(localX, localZ);
        int start = this.offsets[column];
        int end = this.offsets[column + 1];
        int bottom = y + 1;
        for (int run = start; run < end; run++) {
            int runBottom = run + 1 < end ? this.tops[run + 1] + 1 : this.minY;
            if (runBottom > y) {
                continue;
            }
            byte category = this.categories[run];
            if (category != DEFAULT_SOLID && category != OTHER_SOLID) {
                break;
            }
            if (run == start && y > this.tops[run]) {
                break;
            }
            bottom = runBottom;
        }
        return bottom;
    }

    private static int column(int localX, int localZ) {
        if (localX < 0 || localX >= ColumnMetadata.COLUMN_WIDTH
                || localZ < 0 || localZ >= ColumnMetadata.COLUMN_WIDTH) {
            throw new IndexOutOfBoundsException("Local column coordinate must be 0..15");
        }
        return localZ * ColumnMetadata.COLUMN_WIDTH + localX;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ColumnNoiseProfile profile)) {
            return false;
        }
        return this.minY == profile.minY
                && this.maxY == profile.maxY
                && Arrays.equals(this.offsets, profile.offsets)
                && Arrays.equals(this.tops, profile.tops)
                && Arrays.equals(this.categories, profile.categories);
    }

    @Override
    public int hashCode() {
        int result = Integer.hashCode(this.minY);
        result = 31 * result + Arrays.hashCode(this.tops);
        result = 31 * result + Arrays.hashCode(this.categories);
        return result;
    }

    /**
     * Collects runs while a sampler walks each block column strictly top-down. Block columns may
     * be interleaved (the noise sampler iterates cell by cell), but within one block column the
     * {@code y} values passed to {@link #accept} must be strictly decreasing.
     */
    public static final class Builder {
        private final int minY;
        private final int maxY;
        private final IntArrayList[] columnTops = new IntArrayList[COLUMNS];
        private final ByteArrayList[] columnCategories = new ByteArrayList[COLUMNS];
        private final byte[] last = new byte[COLUMNS];

        public Builder(int minY) {
            this(minY, Integer.MAX_VALUE);
        }

        public Builder(int minY, int maxY) {
            this.minY = minY;
            this.maxY = maxY;
            for (int index = 0; index < COLUMNS; index++) {
                this.columnTops[index] = new IntArrayList(4);
                this.columnCategories[index] = new ByteArrayList(4);
            }
            Arrays.fill(this.last, AIR);
        }

        public void accept(int localX, int localZ, int y, byte category) {
            int column = column(localX, localZ);
            if (this.last[column] == category) {
                return;
            }
            this.last[column] = category;
            this.columnTops[column].add(y);
            this.columnCategories[column].add(category);
        }

        public ColumnNoiseProfile build() {
            int[] offsets = new int[COLUMNS + 1];
            int total = 0;
            for (int index = 0; index < COLUMNS; index++) {
                offsets[index] = total;
                total += this.columnTops[index].size();
            }
            offsets[COLUMNS] = total;

            int[] tops = new int[total];
            byte[] categories = new byte[total];
            for (int index = 0; index < COLUMNS; index++) {
                int offset = offsets[index];
                IntArrayList columnTop = this.columnTops[index];
                ByteArrayList columnCategory = this.columnCategories[index];
                for (int run = 0; run < columnTop.size(); run++) {
                    tops[offset + run] = columnTop.getInt(run);
                    categories[offset + run] = columnCategory.getByte(run);
                }
            }
            return new ColumnNoiseProfile(this.minY, this.maxY, offsets, tops, categories);
        }
    }
}
