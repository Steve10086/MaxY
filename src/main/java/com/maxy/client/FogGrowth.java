package com.maxy.client;

/**
 * How far the outer fog's shape grows from the camera's section (FrontierFog). Pure logic: the caller
 * counts the visible sections by ring and layer, and what each one is ({@link Sight}).
 *
 * <p>Ring {@code k} holds the columns whose distance from the camera's column is in ({@code k-1}, {@code k}]
 * (ring 0 is the camera's own column). The shape is a circle: vanilla chunk tracking is one, so the client has
 * no chunks beyond it. Vertically it is two planes.</p>
 *
 * <p>Every side follows one rule, a budget: a side closes only at a generation front, and only if
 * the arrived terrain sections the closed sides leave outside the shape stay within {@link #BUDGET}
 * in all. The circle's front is a ring with a missing terrain section in the shape's layers; a
 * plane's front is a layer none of whose terrain sections in the disc has arrived. Otherwise the side
 * grows past the front: missing sections inside the shape are GapFog's. Terrain is what arrived with
 * blocks and what is missing; air does not count. The camera's neighbours never close the shape.</p>
 */
final class FogGrowth {
    /** Arrived visible terrain sections the closed sides may leave outside the shape, in all. */
    static final int BUDGET = 10;

    /**
     * What the camera sees of a section: terrain that arrived, air (arrived or known to be air: nothing
     * to hide), or missing terrain.
     */
    enum Sight {
        ARRIVED, AIR, MISSING
    }

    /**
     * The shape: its radius in columns, its lowest and highest layer (absolute section y), and which
     * sides are open (the view distance, the level's edge, or one layer past the vertical view).
     */
    record Shape(int radius, int low, int high, boolean openHorizontal, boolean openBelow, boolean openAbove) {
    }

    private final int maxRing;
    private final int yBase;
    private final int layers;
    private final int[][] missing;
    private final int[][] arrived;

    /**
     * @param maxRing the view's radius in columns; rings beyond it are not counted
     * @param yBase the lowest absolute layer counted
     * @param layers how many layers are counted, from {@code yBase} up
     */
    FogGrowth(int maxRing, int yBase, int layers) {
        this.maxRing = maxRing;
        this.yBase = yBase;
        this.layers = layers;
        this.missing = new int[maxRing + 1][layers];
        this.arrived = new int[maxRing + 1][layers];
    }

    /** Ring of the column at offset (dx, dz) from the camera's column: the ceiling of its distance (ring 0: the camera's column). */
    static int ringOf(int dx, int dz) {
        long squared = (long) dx * dx + (long) dz * dz;
        return squared == 0 ? 0 : (int) Math.ceil(Math.sqrt(squared));
    }

    /** Counts one visible section: its ring, its absolute layer and what it is (air is not counted). */
    void add(int ring, int y, Sight sight) {
        int layer = y - this.yBase;
        if (ring > this.maxRing || layer < 0 || layer >= this.layers || sight == Sight.AIR) {
            return;
        }
        if (sight == Sight.MISSING) {
            this.missing[ring][layer]++;
        } else {
            this.arrived[ring][layer]++;
        }
    }

    /** Grows the shape from the camera's layer {@code centerY}; {@code verticalRadius} is the view's, in sections. */
    Shape grow(int centerY, int verticalRadius, int minSection, int maxSection) {
        int radius = 0;
        int low = centerY;
        int high = centerY;
        boolean[] stopped = new boolean[3];
        boolean[] opened = new boolean[3];
        boolean growing = true;
        while (growing) {
            growing = false;
            for (int side = 0; side < 3; side++) {
                if (stopped[side]) {
                    continue;
                }
                boolean below = stopped[1] && !opened[1];
                boolean above = stopped[2] && !opened[2];
                if (side == 0) {
                    int next = radius + 1;
                    if (next > this.maxRing) {
                        stopped[0] = opened[0] = true;
                        continue;
                    }
                    if (next > 1 && ringHasMissing(next, low, high)
                            && isolated(radius, low, high, true, below, above) <= BUDGET) {
                        stopped[0] = true;
                        continue;
                    }
                    radius = next;
                } else {
                    int next = side == 1 ? low - 1 : high + 1;
                    int distance = Math.abs(next - centerY);
                    if (next < minSection || next > maxSection || distance > verticalRadius + 1) {
                        stopped[side] = opened[side] = true;
                        continue;
                    }
                    boolean horizontal = stopped[0] && !opened[0];
                    if (distance > 1 && allMissing(next, radius)
                            && isolated(radius, low, high, horizontal, below || side == 1, above || side == 2) <= BUDGET) {
                        stopped[side] = true;
                        continue;
                    }
                    if (side == 1) {
                        low = next;
                    } else {
                        high = next;
                    }
                }
                growing = true;
            }
        }
        return new Shape(radius, low, high, opened[0], opened[1], opened[2]);
    }

    /**
     * Arrived visible terrain sections outside the shape of radius {@code radius} and layers
     * low..high, on its closed sides: beyond the circle if {@code horizontal}, below or above the
     * planes if {@code below} or {@code above}.
     */
    private int isolated(int radius, int low, int high, boolean horizontal, boolean below, boolean above) {
        int count = 0;
        for (int ring = 0; ring <= this.maxRing; ring++) {
            for (int layer = 0; layer < this.layers; layer++) {
                int y = layer + this.yBase;
                if (horizontal && ring > radius || below && y < low || above && y > high) {
                    count += this.arrived[ring][layer];
                }
            }
        }
        return count;
    }

    /** Whether ring {@code ring}, over layers low..high, has a visible missing terrain section. */
    private boolean ringHasMissing(int ring, int low, int high) {
        for (int y = low; y <= high; y++) {
            if (this.missing[ring][y - this.yBase] > 0) {
                return true;
            }
        }
        return false;
    }

    /** Whether layer {@code y}, in the disc of radius {@code radius}, has visible terrain and none of it arrived. */
    private boolean allMissing(int y, int radius) {
        int missingCount = 0;
        for (int ring = 0; ring <= radius; ring++) {
            if (this.arrived[ring][y - this.yBase] > 0) {
                return false;
            }
            missingCount += this.missing[ring][y - this.yBase];
        }
        return missingCount > 0;
    }
}
