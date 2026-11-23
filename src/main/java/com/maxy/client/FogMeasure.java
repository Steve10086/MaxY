package com.maxy.client;

import com.maxy.section.SectionPosKey;
import com.maxy.section.VisibilityOrder;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;

/**
 * The outer fog's shape from what the camera can see (FrontierFog's measure, without the game): a
 * flood fill from the camera's section through open faces (VisibilityOrder), the sections it reaches
 * counted by ring and layer (FogGrowth). Pure logic, so the view's rules can be tested with a model
 * of the sections (see FogTieredTest).
 */
final class FogMeasure {
    /** What the client knows of the sections, by position (inside the level only). */
    interface View {
        /** What the camera sees of the section: arrived, air that needs no arrival, or missing. */
        FogGrowth.Sight sight(int x, int y, int z);

        /** Open faces of a section that is arrived or air (VisibilityOrder's bits; all faces for air). */
        int openFaces(int x, int y, int z);

        /** Faces of an arrived section with any block on them (VisibilityOrder's bits); 0 when not arrived. */
        default int blockFaces(int x, int y, int z) {
            return sight(x, y, z) == FogGrowth.Sight.ARRIVED ? com.maxy.section.VisibilityOrder.ALL_FACES : 0;
        }
    }

    /** The shape, and the visible sections that have not arrived (SectionPosKey packed), for GapFog. */
    record Result(FogGrowth.Shape shape, LongArrayList gaps) {
    }

    /** Blocks above the column's highest surface before a section counts as air: 0, since the heightmap is exact. */
    static final int AIR_MARGIN = 0;

    private FogMeasure() {
    }

    /**
     * Whether a section starting at block height {@code sectionBase} lies above a column whose
     * surface is at {@code top} (the heightmap's first air block): such a section is air.
     */
    static boolean airAbove(int sectionBase, int top, int margin) {
        return sectionBase >= top + margin;
    }

    static Result measure(View view, int centerX, int centerY, int centerZ, int viewRadius, int verticalRadius,
            int minSection, int maxSection) {
        VisibilityOrder.World world = new VisibilityOrder.World() {
            @Override
            public boolean unknown(long pos) {
                return inLevel(SectionPosKey.y(pos), minSection, maxSection)
                        && view.sight(SectionPosKey.x(pos), SectionPosKey.y(pos), SectionPosKey.z(pos))
                                == FogGrowth.Sight.MISSING;
            }

            @Override
            public int openFaces(long pos) {
                int y = SectionPosKey.y(pos);
                return inLevel(y, minSection, maxSection)
                        ? view.openFaces(SectionPosKey.x(pos), y, SectionPosKey.z(pos))
                        : 0;
            }
        };
        // One layer past the vertical view: the shape's last layer can reach that far.
        Long2IntOpenHashMap depths = VisibilityOrder.depths(
                SectionPosKey.asLong(centerX, centerY, centerZ), viewRadius, verticalRadius + 1, world);
        FogGrowth growth = new FogGrowth(viewRadius, centerY - verticalRadius - 1, 2 * verticalRadius + 3);
        LongArrayList gaps = new LongArrayList();
        for (long pos : depths.keySet()) {
            int x = SectionPosKey.x(pos);
            int y = SectionPosKey.y(pos);
            int z = SectionPosKey.z(pos);
            int dx = x - centerX;
            int dz = z - centerZ;
            int ring = FogGrowth.ringOf(dx, dz);
            if (ring > viewRadius) {
                continue;
            }
            FogGrowth.Sight sight = inLevel(y, minSection, maxSection)
                    ? view.sight(x, y, z)
                    : FogGrowth.Sight.AIR;
            growth.add(ring, y, sight);
            if (sight == FogGrowth.Sight.MISSING) {
                gaps.add(pos);
            }
        }
        return new Result(growth.grow(centerY, verticalRadius, minSection, maxSection), gaps);
    }

    private static boolean inLevel(int y, int minSection, int maxSection) {
        return y >= minSection && y <= maxSection;
    }
}
