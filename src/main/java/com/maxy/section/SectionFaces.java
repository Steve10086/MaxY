package com.maxy.section;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * The faces of a section that sight passes through ({@link VisibilityOrder.World#openFaces}): a face
 * is open when any block on it does not occlude. Shared by the server's visibility search and the
 * client's fog (see com.maxy.client.SectionFaceCache), which also asks which faces have any block
 * on them ({@link #scan}).
 */
public final class SectionFaces {
    private SectionFaces() {
    }

    /** The open faces of a section, one bit per {@link Direction#get3DDataValue}; every face for an all-air section. */
    public static int of(LevelChunkSection section) {
        return scan(section) & VisibilityOrder.ALL_FACES;
    }

    /**
     * The open faces (bits 0..5, as {@link #of}) and the faces with any non-air block on them (bits
     * 6..11, the same order), from one pass over the six faces.
     */
    public static int scan(LevelChunkSection section) {
        if (section.hasOnlyAir()) {
            return VisibilityOrder.ALL_FACES;
        }
        int open = 0;
        int blocks = 0;
        int all = VisibilityOrder.ALL_FACES;
        for (int a = 0; a < 16; a++) {
            for (int b = 0; b < 16; b++) {
                BlockState down = section.getBlockState(a, 0, b);
                BlockState up = section.getBlockState(a, 15, b);
                BlockState north = section.getBlockState(a, b, 0);
                BlockState south = section.getBlockState(a, b, 15);
                BlockState west = section.getBlockState(0, a, b);
                BlockState east = section.getBlockState(15, a, b);
                open |= (down.canOcclude() ? 0 : DOWN) | (up.canOcclude() ? 0 : UP)
                        | (north.canOcclude() ? 0 : NORTH) | (south.canOcclude() ? 0 : SOUTH)
                        | (west.canOcclude() ? 0 : WEST) | (east.canOcclude() ? 0 : EAST);
                blocks |= (down.isAir() ? 0 : DOWN) | (up.isAir() ? 0 : UP)
                        | (north.isAir() ? 0 : NORTH) | (south.isAir() ? 0 : SOUTH)
                        | (west.isAir() ? 0 : WEST) | (east.isAir() ? 0 : EAST);
                if (open == all && blocks == all) {
                    return open | blocks << 6;
                }
            }
        }
        return open | blocks << 6;
    }

    private static final int DOWN = 1 << Direction.DOWN.get3DDataValue();
    private static final int UP = 1 << Direction.UP.get3DDataValue();
    private static final int NORTH = 1 << Direction.NORTH.get3DDataValue();
    private static final int SOUTH = 1 << Direction.SOUTH.get3DDataValue();
    private static final int WEST = 1 << Direction.WEST.get3DDataValue();
    private static final int EAST = 1 << Direction.EAST.get3DDataValue();
}
