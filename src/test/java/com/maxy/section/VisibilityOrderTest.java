package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;

import org.junit.jupiter.api.Test;

/**
 * {@link VisibilityOrder#depths} against the plain flood fill it replaced: every section's open faces are looked up
 * when it is dequeued. The optimised version looks them up once, when the section is entered; the depths must match.
 */
class VisibilityOrderTest {
    @Test
    void depthsMatchTheReferenceFloodFillOnRandomWorlds() {
        int checked = 0;
        for (int seed = 0; seed < 300; seed++) {
            long mixed = mix(seed);
            int cx = (int) (mixed & 7) - 3;
            int cy = (int) ((mixed >>> 3) & 7) - 3;
            int cz = (int) ((mixed >>> 6) & 7) - 3;
            long center = SectionPosKey.asLong(cx, cy, cz);
            int radiusXZ = (int) ((mixed >>> 9) & 7);
            int radiusY = (int) ((mixed >>> 12) & 5);
            VisibilityOrder.World world = new RandomWorld(seed);

            Long2IntOpenHashMap expected = referenceDepths(center, radiusXZ, radiusY, world);
            Long2IntOpenHashMap actual = VisibilityOrder.depths(center, radiusXZ, radiusY, world);
            assertEquals(expected, actual, "seed " + seed);
            checked += expected.size();
        }
        assertTrue(checked > 300 * 27, "the random worlds must reach beyond the player's neighbourhood");
    }

    /** The flood fill as it was before the faces were carried in the queue. */
    private static Long2IntOpenHashMap referenceDepths(long center, int radiusXZ, int radiusY, VisibilityOrder.World world) {
        int centerX = SectionPosKey.x(center);
        int centerY = SectionPosKey.y(center);
        int centerZ = SectionPosKey.z(center);
        Long2IntOpenHashMap depths = new Long2IntOpenHashMap();
        depths.defaultReturnValue(-1);
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    long pos = SectionPosKey.asLong(centerX + dx, centerY + dy, centerZ + dz);
                    depths.put(pos, 0);
                    if (pos == center || !world.unknown(pos)) {
                        queue.enqueue(pos);
                    }
                }
            }
        }
        int[][] steps = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};
        while (!queue.isEmpty()) {
            long pos = queue.dequeueLong();
            int depth = depths.get(pos);
            int faces = pos == center ? VisibilityOrder.ALL_FACES : world.openFaces(pos);
            for (int face = 0; face < steps.length; face++) {
                if ((faces & 1 << face) == 0) {
                    continue;
                }
                long next = SectionPosKey.offset(pos, steps[face][0], steps[face][1], steps[face][2]);
                int x = SectionPosKey.x(next);
                int y = SectionPosKey.y(next);
                int z = SectionPosKey.z(next);
                if (Math.abs(x - centerX) > radiusXZ || Math.abs(z - centerZ) > radiusXZ || Math.abs(y - centerY) > radiusY
                        || depths.containsKey(next)) {
                    continue;
                }
                depths.put(next, depth + 1);
                if (!world.unknown(next) && (world.openFaces(next) & 1 << (face ^ 1)) != 0) {
                    queue.enqueue(next);
                }
            }
        }
        return depths;
    }

    /** A pure world: each section is unknown for about a third of the seeds, with pseudo-random open faces. */
    private static final class RandomWorld implements VisibilityOrder.World {
        private final long seed;

        RandomWorld(long seed) {
            this.seed = seed;
        }

        @Override
        public boolean unknown(long pos) {
            return (mix(pos ^ this.seed) & 3) == 0;
        }

        @Override
        public int openFaces(long pos) {
            return (int) (mix(pos * 31 + this.seed) & VisibilityOrder.ALL_FACES);
        }
    }

    private static long mix(long value) {
        long x = value;
        x ^= x >>> 33;
        x *= 0xff51afd7ed558ccdL;
        x ^= x >>> 33;
        x *= 0xc4ceb9fe1a85ec53L;
        x ^= x >>> 33;
        return x;
    }
}
