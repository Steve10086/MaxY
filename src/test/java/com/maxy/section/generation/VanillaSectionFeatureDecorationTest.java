package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class VanillaSectionFeatureDecorationTest {
    @Test
    void decorationBiomeSamplingCoversFullColumnsOfThreeByThreeChunks() {
        int chunkX = 3;
        int chunkZ = -5;
        int minSection = -4;
        int maxSection = 20;
        Set<Quart> positions = new HashSet<>();

        VanillaFeatureBiomeSampling.forEachQuart(
                chunkX,
                chunkZ,
                minSection,
                maxSection,
                (quartX, quartY, quartZ) -> assertTrue(
                        positions.add(new Quart(quartX, quartY, quartZ)),
                        "Decoration sampling produced duplicate quart positions"));

        int quartYCount = (maxSection - minSection) * 4;
        assertEquals(3 * 3 * 4 * 4 * quartYCount, positions.size());

        int targetMinQuartX = chunkX * 4;
        int targetMinQuartZ = chunkZ * 4;
        assertTrue(
                positions.contains(new Quart(targetMinQuartX, minSection * 4, targetMinQuartZ)),
                "Expected sampling to start at the target column's minimum quart Y");
        assertTrue(
                positions.contains(new Quart(targetMinQuartX, maxSection * 4 - 1, targetMinQuartZ)),
                "Expected sampling to reach the target column's maximum quart Y");

        int neighbourMinQuartX = (chunkX + 1) * 4;
        int neighbourMinQuartZ = (chunkZ - 1) * 4;
        assertTrue(
                positions.contains(new Quart(neighbourMinQuartX, minSection * 4, neighbourMinQuartZ)),
                "Expected the full column of a north-east neighbour chunk");
        assertTrue(
                positions.contains(new Quart(neighbourMinQuartX, maxSection * 4 - 1, neighbourMinQuartZ)),
                "Expected the neighbour column to reach the same maximum quart Y");
    }

    private record Quart(int x, int y, int z) {
    }
}
