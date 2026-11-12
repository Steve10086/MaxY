package com.maxy.section.generation;

final class VanillaFeatureBiomeSampling {
    static final int CHUNK_RADIUS = 1;

    private VanillaFeatureBiomeSampling() {
    }

    static void forEachQuart(
            int chunkX,
            int chunkZ,
            int minSection,
            int maxSection,
            QuartVisitor visitor) {
        int minQuartY = Math.min(minSection, maxSection) * 4;
        int maxQuartY = Math.max(minSection, maxSection) * 4;
        for (int offsetX = -CHUNK_RADIUS; offsetX <= CHUNK_RADIUS; offsetX++) {
            for (int offsetZ = -CHUNK_RADIUS; offsetZ <= CHUNK_RADIUS; offsetZ++) {
                int minQuartX = (chunkX + offsetX) * 4;
                int minQuartZ = (chunkZ + offsetZ) * 4;
                for (int quartX = minQuartX; quartX < minQuartX + 4; quartX++) {
                    for (int quartZ = minQuartZ; quartZ < minQuartZ + 4; quartZ++) {
                        for (int quartY = minQuartY; quartY < maxQuartY; quartY++) {
                            visitor.visit(quartX, quartY, quartZ);
                        }
                    }
                }
            }
        }
    }

    @FunctionalInterface
    interface QuartVisitor {
        void visit(int quartX, int quartY, int quartZ);
    }
}
