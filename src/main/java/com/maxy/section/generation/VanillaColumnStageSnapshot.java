package com.maxy.section.generation;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

public record VanillaColumnStageSnapshot(
        long columnKey,
        int[] surfaceHeights,
        Holder<Biome>[] surfaceBiomes,
        int structureStarts,
        int structureReferences) {
    public VanillaColumnStageSnapshot {
        if (surfaceHeights.length != 256 || surfaceBiomes.length != 256) {
            throw new IllegalArgumentException("Column snapshot requires 16x16 height and biome grids");
        }
        if (structureStarts < 0 || structureReferences < 0) {
            throw new IllegalArgumentException("Structure counts must be non-negative");
        }
        surfaceHeights = surfaceHeights.clone();
        surfaceBiomes = surfaceBiomes.clone();
    }

    @Override
    public int[] surfaceHeights() {
        return this.surfaceHeights.clone();
    }

    @Override
    public Holder<Biome>[] surfaceBiomes() {
        return this.surfaceBiomes.clone();
    }

    public int surfaceHeight(int localX, int localZ) {
        return this.surfaceHeights[index(localX, localZ)];
    }

    public Holder<Biome> surfaceBiome(int localX, int localZ) {
        return this.surfaceBiomes[index(localX, localZ)];
    }

    public int twoDimensionalValueCount() {
        return this.surfaceHeights.length + this.surfaceBiomes.length;
    }

    private static int index(int x, int z) {
        if (x < 0 || x >= 16 || z < 0 || z >= 16) {
            throw new IndexOutOfBoundsException("Local column coordinate must be 0..15");
        }
        return z * 16 + x;
    }
}
