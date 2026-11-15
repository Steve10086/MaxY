package com.maxy.section.generation;

import java.util.Objects;

import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;

/**
 * The generator families P3 can drive through section-bounded stages.
 *
 * <p>Only the exact vanilla flat/debug classes are accepted. A subclass of either is a custom
 * generator and is fail-closed until P3-B defines an explicit capability contract. Noise-based
 * generators are accepted through their inheritance because the stage invoker calls the
 * overridable {@code fillFromNoise}/{@code buildSurface}/{@code applyCarvers} methods.</p>
 */
public enum VanillaSectionGeneratorKind {
    NOISE,
    FLAT,
    DEBUG,
    UNSUPPORTED;

    public static VanillaSectionGeneratorKind of(ChunkGenerator generator) {
        Objects.requireNonNull(generator, "generator");
        if (generator instanceof NoiseBasedChunkGenerator) {
            return NOISE;
        }
        if (generator.getClass() == FlatLevelSource.class) {
            return FLAT;
        }
        if (generator.getClass() == DebugLevelSource.class) {
            return DEBUG;
        }
        return UNSUPPORTED;
    }

    public boolean supported() {
        return this != UNSUPPORTED;
    }
}
