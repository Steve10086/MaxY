package com.maxy.section.generation;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import javax.annotation.Nullable;

import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * Calls the existing {@link ChunkGenerator} through its public, overridable stage methods.
 *
 * <p>This is deliberately a seam, not a replacement: mods that subclass the generator keep their
 * overrides, codec and identity. P3 supplies a section-bounded chunk facade and, for stages that
 * require it, a section-bounded {@link SectionGenRegion}. SURFACE, NOISE and CARVERS are wired
 * through the existing generator methods; FEATURES still uses the P3 placement/deferred-write
 * contract.</p>
 */
public final class SectionGeneratorStageInvoker {
    private final ServerLevel level;
    private final ChunkGenerator generator;
    private final RandomState randomState;
    private final StructureManager structureManager;

    public SectionGeneratorStageInvoker(
            ServerLevel level,
            ChunkGenerator generator,
            RandomState randomState,
            StructureManager structureManager) {
        this.level = Objects.requireNonNull(level, "level");
        this.generator = Objects.requireNonNull(generator, "generator");
        this.randomState = Objects.requireNonNull(randomState, "randomState");
        this.structureManager = Objects.requireNonNull(structureManager, "structureManager");
    }

    public ChunkGenerator generator() {
        return this.generator;
    }

    public void buildSurface(VanillaSectionTargetChunkAccess target) {
        this.buildSurface(target, null);
    }

    /**
     * Runs the generator's own {@code buildSurface}. With a raw NOISE profile the target facade
     * serves vanilla the column as it was after NOISE, so stone depth, water height and stone-run
     * bottoms match a whole-chunk surface pass; without one (non-noise generator, legacy
     * metadata) out-of-section reads fall back to the old final-state/air behaviour.
     */
    public void buildSurface(VanillaSectionTargetChunkAccess target, @Nullable ColumnNoiseProfile profile) {
        SectionGenRegion region = new SectionGenRegion(
                this.level,
                this.generator,
                this.randomState,
                target);
        boolean profiled = profile != null
                && this.generator instanceof NoiseBasedChunkGenerator noiseGenerator
                && this.beginSurfacePass(target, profile, noiseGenerator.generatorSettings().value());
        try {
            SurfaceColumnCache.within(
                    SurfaceColumnCache.of(target.columnContext(), target.getPos().x, target.getPos().z),
                    () -> this.generator.buildSurface(region, this.structureManager, this.randomState, target));
        } finally {
            if (profiled) {
                target.endSurfacePass();
            }
        }
    }

    private boolean beginSurfacePass(
            VanillaSectionTargetChunkAccess target,
            ColumnNoiseProfile profile,
            NoiseGeneratorSettings settings) {
        target.beginSurfacePass(profile, settings.defaultBlock(), settings.defaultFluid());
        return true;
    }

    public CompletableFuture<ChunkAccess> fillFromNoise(NoiseSectionTargetChunkAccess target) {
        return this.generator.fillFromNoise(
                Blender.empty(),
                this.randomState,
                this.structureManager,
                target);
    }

    public void applyCarvers(VanillaSectionTargetChunkAccess target) {
        CarverBiomeChunk neighbour = new CarverBiomeChunk(
                target.getPos(),
                this.level.registryAccess().registryOrThrow(Registries.BIOME),
                this.randomState);
        SectionGenRegion region = new SectionGenRegion(
                this.level,
                this.generator,
                this.randomState,
                target,
                ChunkStatus.CARVERS,
                neighbour);
        CarverReplay.begin(
                this.randomState,
                target.getPos().toLong(),
                net.minecraft.core.SectionPos.sectionToBlockCoord(target.getSectionYFromSectionIndex(0)));
        try {
            this.generator.applyCarvers(
                    region,
                    this.level.getSeed(),
                    this.randomState,
                    this.level.getBiomeManager(),
                    this.structureManager,
                    target,
                    GenerationStep.Carving.AIR);
        } finally {
            CarverReplay.end();
        }
    }

    public void applyBiomeDecoration(VanillaSectionTargetChunkAccess target) {
        SectionGenRegion region = new SectionGenRegion(
                this.level,
                this.generator,
                this.randomState,
                target,
                ChunkStatus.FEATURES,
                null);
        this.generator.applyBiomeDecoration(region, target, this.structureManager);
    }
}
