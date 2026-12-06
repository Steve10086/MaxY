package com.maxy.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class GapFieldTest {
    /** A view where only the listed sections arrived with blocks; everything else is missing. */
    private static FogMeasure.View arrivedAt(int... xyz) {
        return new FogMeasure.View() {
            @Override
            public FogGrowth.Sight sight(int x, int y, int z) {
                for (int i = 0; i < xyz.length; i += 3) {
                    if (xyz[i] == x && xyz[i + 1] == y && xyz[i + 2] == z) {
                        return FogGrowth.Sight.ARRIVED;
                    }
                }
                return FogGrowth.Sight.MISSING;
            }

            @Override
            public int openFaces(int x, int y, int z) {
                return 0;
            }
        };
    }

    @Test
    void chamferGivesSectionCentreDistances() {
        int n = 7;
        float[] distance = new float[n * n * n];
        Arrays.fill(distance, 1000.0F);
        distance[3 + n * (3 + n * 3)] = 0.0F;
        GapField.chamfer(distance, n, n, n);

        assertEquals(0.0F, distance[3 + n * (3 + n * 3)], 1.0e-3);
        assertEquals(16.0F, distance[4 + n * (3 + n * 3)], 1.0e-3);
        assertEquals(32.0F, distance[3 + n * (5 + n * 3)], 1.0e-3);
        assertEquals((float) (16.0 * Math.sqrt(3.0)), distance[2 + n * (2 + n * 2)], 1.0e-3);
    }

    @Test
    void aSeedFadingInCountsAsFarther() {
        float[] distance = {50.0F, 1000.0F, 1000.0F};
        GapField.chamfer(distance, 3, 1, 1);

        assertEquals(66.0F, distance[1], 1.0e-3);
        assertEquals(82.0F, distance[2], 1.0e-3);
    }

    @Test
    void encodingMeasuresToTheGapsBoxAndStopsAtTheCap() {
        assertEquals(0, GapField.encode(0.0F));
        assertEquals(0, GapField.encode(8.0F));
        assertEquals(Math.round(8.0F / GapField.CAP * 255.0F), GapField.encode(16.0F) & 255);
        assertEquals(255, GapField.encode(1000.0F) & 255);
    }

    @Test
    void aGapCountsOnlyNextToArrivedBlocks() {
        assertTrue(GapField.nextToTerrain(arrivedAt(2, 1, 0), 2, 0, 0));
        // Arrived blocks one section away diagonally: the gap is in open unloaded air (an abyss).
        assertFalse(GapField.nextToTerrain(arrivedAt(3, 1, 0), 2, 0, 0));
    }

    /** Only blocks on the face a neighbour shares with the gap count. */
    @Test
    void aNeighbourCountsOnlyWithBlocksOnTheSharedFace() {
        // The section above the gap (2, 0, 0) has blocks on its top face only (bit 1), then on its bottom face (bit 0).
        assertFalse(GapField.nextToTerrain(blockFacesAbove(1 << 1), 2, 0, 0));
        assertTrue(GapField.nextToTerrain(blockFacesAbove(1 << 0), 2, 0, 0));
    }

    private static FogMeasure.View blockFacesAbove(int faces) {
        return new FogMeasure.View() {
            @Override
            public FogGrowth.Sight sight(int x, int y, int z) {
                return x == 2 && y == 1 && z == 0 ? FogGrowth.Sight.ARRIVED : FogGrowth.Sight.MISSING;
            }

            @Override
            public int openFaces(int x, int y, int z) {
                return 0;
            }

            @Override
            public int blockFaces(int x, int y, int z) {
                return x == 2 && y == 1 && z == 0 ? faces : 0;
            }
        };
    }

    @Test
    void terrainBehindTheGapIsFoundAlongTheLineOfSight() {
        // Camera in section (0, 0, 0), gap at (2, 0, 0); arrived terrain at (5, 0, 0) behind it.
        FogMeasure.View view = arrivedAt(5, 0, 0);
        assertTrue(GapField.terrainBehind(view, 8.0, 8.0, 8.0, 2, 0, 0, 256.0, -4, 4));
    }

    @Test
    void onlyMissingSectionsBehindTheGapMeanNoTerrain() {
        // Terrain beside the line of sight and in front of the gap does not count.
        FogMeasure.View view = arrivedAt(1, 0, 0, 5, 1, 0);
        assertFalse(GapField.terrainBehind(view, 8.0, 8.0, 8.0, 2, 0, 0, 256.0, -4, 4));
    }

    /** The fade runs from no fog (level 0) to a full halo (level 1), steadily in between. */
    @Test
    void theFadeSeedRunsFromNothingToFullFog() {
        for (boolean body : new boolean[] {true, false}) {
            assertEquals(0.0F, GapField.seed(1.0F, body), 1.0e-4F);
            assertEquals(GapField.NONE, GapField.seed(0.0F, body), 0.1F);
            float last = Float.MAX_VALUE;
            for (int step = 0; step <= 100; step++) {
                float seed = GapField.seed(step / 100.0F, body);
                assertTrue(seed <= last + 1.0e-3F, "the seed only falls as the level rises: " + step);
                last = seed;
            }
        }
    }

    /** A fog that fades out while the one that replaces it fades in: together never much less or more than one fog. */
    @Test
    void anOldAndANewFogCrossFade() {
        for (boolean body : new boolean[] {true, false}) {
            for (int step = 0; step <= 100; step++) {
                float level = step / 100.0F;
                float total = GapField.opacity(GapField.seed(level, body), body)
                        + GapField.opacity(GapField.seed(1.0F - level, body), body);
                assertTrue(total > 0.8F && total < 1.3F, "body " + body + " level " + level + " total " + total);
            }
        }
    }

    /** The scale of the fade and the distances it stands for are each other's inverse. */
    @Test
    void theFadeScaleRoundTrips() {
        for (boolean body : new boolean[] {true, false}) {
            for (float seed : new float[] {0.0F, 8.0F, 16.0F, 22.6F, 27.7F, 32.0F, 40.0F, 64.0F, 104.0F}) {
                assertEquals(seed, GapField.seedOf(GapField.virtualOf(seed, body), body), 1.5F, "seed " + seed + " body " + body);
            }
        }
    }
}
