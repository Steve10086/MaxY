package com.maxy.section;

import it.unimi.dsi.fastutil.bytes.ByteArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;

/**
 * Which sections a player can see first, server side: a flood fill from the player's section
 * through open section faces, like the client's occlusion culling. A generated section passes on
 * through each face that has any block not occluding ({@link World#openFaces}); a section not
 * generated yet ends the fill (its depth is recorded: it is the next thing to generate there). The
 * player's own 3x3x3 neighbourhood is always depth 0.
 *
 * <p>Pure logic (no Minecraft dependency): the faces use the vanilla {@code Direction} order, down,
 * up, north, south, west, east, which is also the order of {@link #ALL_FACES}' bits.</p>
 */
public final class VisibilityOrder {
    /** Every face open. */
    public static final int ALL_FACES = 0b111111;

    /** Maximum dense grid volume before falling back to sparse maps (covers radius up to 31). */
    private static final int MAX_DENSE_VOLUME = 262_144;

    /** The step to the neighbour through each face, in face-bit order (down, up, north, south, west, east). */
    private static final int[] STEP_X = {0, 0, 0, 0, -1, 1};
    private static final int[] STEP_Y = {-1, 1, 0, 0, 0, 0};
    private static final int[] STEP_Z = {0, 0, -1, 1, 0, 0};

    public interface World {
        /** Whether the section is not generated yet (its content is unknown). */
        boolean unknown(long pos);

        /** Faces of a generated section that let sight through, one bit per face (see {@link #ALL_FACES}). */
        int openFaces(long pos);

        /**
         * Single-probe combined query: returns {@code -1} if {@code pos} is unknown, otherwise its
         * open-faces bitmask ({@code 0..ALL_FACES}). Avoids duplicate lookups per visited section.
         */
        default int probeFaces(long pos) {
            return this.unknown(pos) ? -1 : this.openFaces(pos);
        }
    }

    /**
     * Reusable single-threaded scratch buffers for dense BFS, eliminating per-search hash probes and
     * intermediate queue/array allocations.
     */
    public static final class Scratch {
        private int[] visitedStamp = new int[0];
        private int stamp;
        private int[] queueDx = new int[0];
        private int[] queueDy = new int[0];
        private int[] queueDz = new int[0];
        private int[] queueDepth = new int[0];
        private byte[] queueFaces = new byte[0];
        private long[] visitedPos = new long[0];
        private int[] visitedDepth = new int[0];

        private void ensureCapacity(int volume) {
            if (this.visitedStamp.length < volume) {
                this.visitedStamp = new int[volume];
                this.stamp = 0;
                this.queueDx = new int[volume];
                this.queueDy = new int[volume];
                this.queueDz = new int[volume];
                this.queueDepth = new int[volume];
                this.queueFaces = new byte[volume];
                this.visitedPos = new long[volume];
                this.visitedDepth = new int[volume];
            }
            if (++this.stamp == Integer.MAX_VALUE) {
                java.util.Arrays.fill(this.visitedStamp, 0);
                this.stamp = 1;
            }
        }
    }

    private VisibilityOrder() {
    }

    /**
     * Flood-fill depths from section {@code center} within {@code radiusXZ} / {@code radiusY}
     * sections: positions not in the map are not visible from it.
     */
    public static Long2IntOpenHashMap depths(long center, int radiusXZ, int radiusY, World world) {
        return depths(center, radiusXZ, radiusY, world, null);
    }

    /**
     * Flood-fill depths using optional reusable {@code scratch} buffers for the dense local grid.
     */
    public static Long2IntOpenHashMap depths(
            long center,
            int radiusXZ,
            int radiusY,
            World world,
            Scratch scratch) {
        int gridXZ = Math.max(1, radiusXZ);
        int gridY = Math.max(1, radiusY);
        long sizeXZ = 2L * gridXZ + 1L;
        long sizeY = 2L * gridY + 1L;
        long volumeLong = sizeXZ * sizeXZ * sizeY;
        if (volumeLong <= MAX_DENSE_VOLUME) {
            return depthsDense(
                    center,
                    radiusXZ,
                    radiusY,
                    gridXZ,
                    gridY,
                    (int) sizeXZ,
                    (int) sizeY,
                    (int) volumeLong,
                    world,
                    scratch != null ? scratch : new Scratch());
        }
        return depthsSparse(center, radiusXZ, radiusY, world);
    }

    private static Long2IntOpenHashMap depthsDense(
            long center,
            int radiusXZ,
            int radiusY,
            int gridXZ,
            int gridY,
            int sizeXZ,
            int sizeY,
            int volume,
            World world,
            Scratch scratch) {
        scratch.ensureCapacity(volume);
        int[] visitedStamp = scratch.visitedStamp;
        int stamp = scratch.stamp;
        int[] qDx = scratch.queueDx;
        int[] qDy = scratch.queueDy;
        int[] qDz = scratch.queueDz;
        int[] qDepth = scratch.queueDepth;
        byte[] qFaces = scratch.queueFaces;
        long[] outPos = scratch.visitedPos;
        int[] outDepth = scratch.visitedDepth;

        int centerX = SectionPosKey.x(center);
        int centerY = SectionPosKey.y(center);
        int centerZ = SectionPosKey.z(center);
        int strideY = sizeXZ;
        int strideX = sizeXZ * sizeY;

        int head = 0;
        int tail = 0;
        int visitedCount = 0;

        for (int dx = -1; dx <= 1; dx++) {
            int xOff = (dx + gridXZ) * strideX;
            for (int dy = -1; dy <= 1; dy++) {
                int xyOff = xOff + (dy + gridY) * strideY;
                for (int dz = -1; dz <= 1; dz++) {
                    int idx = xyOff + (dz + gridXZ);
                    long pos = SectionPosKey.asLong(centerX + dx, centerY + dy, centerZ + dz);
                    visitedStamp[idx] = stamp;
                    outPos[visitedCount] = pos;
                    outDepth[visitedCount] = 0;
                    visitedCount++;
                    if (dx == 0 && dy == 0 && dz == 0) {
                        qDx[tail] = 0;
                        qDy[tail] = 0;
                        qDz[tail] = 0;
                        qDepth[tail] = 0;
                        qFaces[tail] = (byte) ALL_FACES;
                        tail++;
                    } else {
                        int faces = world.probeFaces(pos);
                        if (faces >= 0) {
                            qDx[tail] = dx;
                            qDy[tail] = dy;
                            qDz[tail] = dz;
                            qDepth[tail] = 0;
                            qFaces[tail] = (byte) faces;
                            tail++;
                        }
                    }
                }
            }
        }

        while (head < tail) {
            int dx = qDx[head];
            int dy = qDy[head];
            int dz = qDz[head];
            int depth = qDepth[head];
            int faces = qFaces[head];
            head++;
            int nextDepth = depth + 1;
            for (int face = 0; face < 6; face++) {
                if ((faces & (1 << face)) == 0) {
                    continue;
                }
                int ndx = dx + STEP_X[face];
                int ndy = dy + STEP_Y[face];
                int ndz = dz + STEP_Z[face];
                if (ndx < -radiusXZ || ndx > radiusXZ || ndz < -radiusXZ || ndz > radiusXZ
                        || ndy < -radiusY || ndy > radiusY) {
                    continue;
                }
                int nIdx = (ndx + gridXZ) * strideX + (ndy + gridY) * strideY + (ndz + gridXZ);
                if (visitedStamp[nIdx] == stamp) {
                    continue;
                }
                visitedStamp[nIdx] = stamp;
                long next = SectionPosKey.asLong(centerX + ndx, centerY + ndy, centerZ + ndz);
                outPos[visitedCount] = next;
                outDepth[visitedCount] = nextDepth;
                visitedCount++;
                // Entered through this face, so the neighbour's opposite face must let sight through.
                int nextFaces = world.probeFaces(next);
                if (nextFaces >= 0 && (nextFaces & (1 << (face ^ 1))) != 0) {
                    qDx[tail] = ndx;
                    qDy[tail] = ndy;
                    qDz[tail] = ndz;
                    qDepth[tail] = nextDepth;
                    qFaces[tail] = (byte) nextFaces;
                    tail++;
                }
            }
        }

        Long2IntOpenHashMap depths = new Long2IntOpenHashMap(visitedCount);
        depths.defaultReturnValue(-1);
        for (int i = 0; i < visitedCount; i++) {
            depths.put(outPos[i], outDepth[i]);
        }
        return depths;
    }

    private static Long2IntOpenHashMap depthsSparse(long center, int radiusXZ, int radiusY, World world) {
        int centerX = SectionPosKey.x(center);
        int centerY = SectionPosKey.y(center);
        int centerZ = SectionPosKey.z(center);
        Long2IntOpenHashMap depths = new Long2IntOpenHashMap();
        depths.defaultReturnValue(-1);
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        ByteArrayFIFOQueue queuedFaces = new ByteArrayFIFOQueue();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    long pos = SectionPosKey.asLong(centerX + dx, centerY + dy, centerZ + dz);
                    depths.put(pos, 0);
                    if (pos == center) {
                        queue.enqueue(pos);
                        queuedFaces.enqueue((byte) ALL_FACES);
                    } else if (!world.unknown(pos)) {
                        queue.enqueue(pos);
                        queuedFaces.enqueue((byte) world.openFaces(pos));
                    }
                }
            }
        }

        while (!queue.isEmpty()) {
            long pos = queue.dequeueLong();
            int faces = queuedFaces.dequeueByte();
            int depth = depths.get(pos);
            for (int face = 0; face < 6; face++) {
                if ((faces & (1 << face)) == 0) {
                    continue;
                }
                long next = SectionPosKey.offset(pos, STEP_X[face], STEP_Y[face], STEP_Z[face]);
                int x = SectionPosKey.x(next);
                int y = SectionPosKey.y(next);
                int z = SectionPosKey.z(next);
                if (Math.abs(x - centerX) > radiusXZ || Math.abs(z - centerZ) > radiusXZ || Math.abs(y - centerY) > radiusY
                        || depths.containsKey(next)) {
                    continue;
                }
                depths.put(next, depth + 1);
                if (!world.unknown(next)) {
                    int nextFaces = world.openFaces(next);
                    if ((nextFaces & (1 << (face ^ 1))) != 0) {
                        queue.enqueue(next);
                        queuedFaces.enqueue((byte) nextFaces);
                    }
                }
            }
        }
        return depths;
    }
}
