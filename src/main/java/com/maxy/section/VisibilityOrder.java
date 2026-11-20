package com.maxy.section;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;

/**
 * Which sections a player can see first, server side: a flood fill from the player's section
 * through open section faces, like the client's occlusion culling. A generated section passes on
 * through each face that has any block not occluding ({@link World#openFaces}); a section not
 * generated yet ends the fill (its depth is recorded: it is the next thing to generate there). The
 * player's own 3x3x3 neighbourhood is always depth 0.
 */
public final class VisibilityOrder {
    /** Every face open. */
    public static final int ALL_FACES = 0b111111;

    public interface World {
        /** Whether the section is not generated yet (its content is unknown). */
        boolean unknown(long pos);

        /** Faces of a generated section that let sight through, one bit per {@link Direction#get3DDataValue}. */
        int openFaces(long pos);
    }

    private VisibilityOrder() {
    }

    /**
     * Flood-fill depths from section {@code center} within {@code radiusXZ} / {@code radiusY}
     * sections: positions not in the map are not visible from it.
     */
    public static Long2IntOpenHashMap depths(long center, int radiusXZ, int radiusY, World world) {
        int centerX = SectionPos.x(center);
        int centerY = SectionPos.y(center);
        int centerZ = SectionPos.z(center);
        Long2IntOpenHashMap depths = new Long2IntOpenHashMap();
        depths.defaultReturnValue(-1);
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    long pos = SectionPos.asLong(centerX + dx, centerY + dy, centerZ + dz);
                    depths.put(pos, 0);
                    if (pos == center || !world.unknown(pos)) {
                        queue.enqueue(pos);
                    }
                }
            }
        }

        Direction[] directions = Direction.values();
        while (!queue.isEmpty()) {
            long pos = queue.dequeueLong();
            int depth = depths.get(pos);
            int faces = pos == center ? ALL_FACES : world.openFaces(pos);
            for (Direction direction : directions) {
                if ((faces & 1 << direction.get3DDataValue()) == 0) {
                    continue;
                }
                long next = SectionPos.offset(pos, direction);
                int x = SectionPos.x(next);
                int y = SectionPos.y(next);
                int z = SectionPos.z(next);
                if (Math.abs(x - centerX) > radiusXZ || Math.abs(z - centerZ) > radiusXZ || Math.abs(y - centerY) > radiusY
                        || depths.containsKey(next)) {
                    continue;
                }
                depths.put(next, depth + 1);
                if (!world.unknown(next)
                        && (world.openFaces(next) & 1 << direction.getOpposite().get3DDataValue()) != 0) {
                    queue.enqueue(next);
                }
            }
        }
        return depths;
    }
}
