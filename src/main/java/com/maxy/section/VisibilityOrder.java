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

    /** The step to the neighbour through each face, in face-bit order (down, up, north, south, west, east). */
    private static final int[][] STEPS = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};

    public interface World {
        /** Whether the section is not generated yet (its content is unknown). */
        boolean unknown(long pos);

        /** Faces of a generated section that let sight through, one bit per face (see {@link #ALL_FACES}). */
        int openFaces(long pos);
    }

    private VisibilityOrder() {
    }

    /**
     * Flood-fill depths from section {@code center} within {@code radiusXZ} / {@code radiusY}
     * sections: positions not in the map are not visible from it.
     */
    public static Long2IntOpenHashMap depths(long center, int radiusXZ, int radiusY, World world) {
        int centerX = SectionPosKey.x(center);
        int centerY = SectionPosKey.y(center);
        int centerZ = SectionPosKey.z(center);
        Long2IntOpenHashMap depths = new Long2IntOpenHashMap();
        depths.defaultReturnValue(-1);
        // Each queued section carries its open faces (the faces are looked up once, when it is entered).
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
            for (int face = 0; face < STEPS.length; face++) {
                if ((faces & 1 << face) == 0) {
                    continue;
                }
                long next = SectionPosKey.offset(pos, STEPS[face][0], STEPS[face][1], STEPS[face][2]);
                int x = SectionPosKey.x(next);
                int y = SectionPosKey.y(next);
                int z = SectionPosKey.z(next);
                if (Math.abs(x - centerX) > radiusXZ || Math.abs(z - centerZ) > radiusXZ || Math.abs(y - centerY) > radiusY
                        || depths.containsKey(next)) {
                    continue;
                }
                depths.put(next, depth + 1);
                // Entered through this face, so the neighbour's opposite face must let sight through.
                if (!world.unknown(next)) {
                    int nextFaces = world.openFaces(next);
                    if ((nextFaces & 1 << (face ^ 1)) != 0) {
                        queue.enqueue(next);
                        queuedFaces.enqueue((byte) nextFaces);
                    }
                }
            }
        }
        return depths;
    }
}
