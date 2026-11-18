package com.maxy.section.generation;

import java.util.Objects;
import java.util.function.Consumer;

import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.NoiseChunk;

/**
 * Noise-only facade for one target section.
 *
 * <p>It shares the target section and read-only column reader with
 * {@link VanillaSectionTargetChunkAccess}, but presents the section's own build height to
 * {@link NoiseChunk#forChunk}. That keeps noise density sampling in the target section's Y range
 * without changing the surface/feature facade, which still uses world height arithmetic.</p>
 */
public final class NoiseSectionTargetChunkAccess extends VanillaSectionTargetChunkAccess {
    private final int minBuildHeight;
    private final int maxBuildHeight;

    public NoiseSectionTargetChunkAccess(
            VanillaSectionColumnReader reader,
            Registry<Biome> biomes,
            LevelHeightAccessor boundedAccessor,
            LevelChunkSection targetSection,
            Consumer<net.minecraft.core.BlockPos> postProcessing) {
        super(reader, biomes, boundedAccessor, targetSection, postProcessing);
        this.minBuildHeight = SectionPos.sectionToBlockCoord(reader.targetSectionY());
        this.maxBuildHeight = this.minBuildHeight + 16;
    }

    public void setNoiseChunk(NoiseChunk noiseChunk) {
        this.setPreparedNoiseChunk(Objects.requireNonNull(noiseChunk, "noiseChunk"));
    }

    @Override
    public int getMinBuildHeight() {
        return this.minBuildHeight;
    }

    @Override
    public int getMaxBuildHeight() {
        return this.maxBuildHeight;
    }

    @Override
    public int getHeight() {
        return 16;
    }

    /**
     * {@code NoiseBasedChunkGenerator.fillFromNoise} clamps its noise range to this accessor, so
     * the noise facade keeps the section-bounded range even though the shared facade reports the
     * level range for carver/surface contexts.
     */
    @Override
    public LevelHeightAccessor getHeightAccessorForGeneration() {
        return this.boundedHeightAccessor();
    }
}
