package com.maxy.section.generation;

import java.util.concurrent.CompletableFuture;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;

public final class VanillaSectionGenerationTasks {
    private static final int CARVER_CHUNK_RADIUS = 8;

    private VanillaSectionGenerationTasks() {
    }

    public static CompletableFuture<SectionAccess> structureStarts(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.STRUCTURE_STARTS);
        session.structureIndex();
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> structureReferences(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.STRUCTURE_REFERENCES);
        VanillaSectionStructureIndex structures = session.structureIndex();
        if (!structures.resolutionComplete()) {
            session.deferStructures(structures);
            throw new SectionGenerationDeferralException(
                    SectionStatus.STRUCTURE_REFERENCES,
                    structures.deferralReason(),
                    structures.missingDependencyCount());
        }
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> noise(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.NOISE);
        long sectionPos = session.sectionPos();
        LevelChunkSection sampled = VanillaNoiseSectionSampler.sample(
                session.biomes(),
                sectionPos,
                (blockX, blockZ) -> session.generator()
                        .getBaseColumn(blockX, blockZ, session.chunk(), session.randomState()));
        session.replaceTargetSection(sampled);
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> surface(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.SURFACE);
        VanillaSectionTargetChunkAccess target = session.targetChunk();
        WorldGenerationContext worldContext =
                new WorldGenerationContext(session.generator(), session.chunk());
        session.randomState().surfaceSystem().buildSurface(
                session.randomState(),
                session.biomeManager(),
                session.biomes(),
                session.generator().generatorSettings().value().useLegacyRandomSource(),
                worldContext,
                target,
                session.noiseChunk(),
                session.generator().generatorSettings().value().surfaceRule());
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> carvers(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.CARVERS);
        VanillaSectionTargetChunkAccess target = session.targetChunk();
        ChunkPos chunkPos = target.getPos();
        long seed = session.seed();
        BiomeManager biomeManager = session.biomeManager()
                .withDifferentSource((quartX, quartY, quartZ) -> session.generator()
                        .getBiomeSource()
                        .getNoiseBiome(
                                quartX,
                                quartY,
                                quartZ,
                                session.randomState().sampler()));
        WorldgenRandom carveRandom =
                new WorldgenRandom(new LegacyRandomSource(RandomSupport.generateUniqueSeed()));
        CarvingContext carvingContext = new CarvingContext(
                session.generator(),
                session.level().registryAccess(),
                session.chunk(),
                session.noiseChunk(),
                session.randomState(),
                session.generator().generatorSettings().value().surfaceRule());
        net.minecraft.world.level.chunk.CarvingMask mask =
                target.getOrCreateCarvingMask(GenerationStep.Carving.AIR);

        for (int offsetX = -CARVER_CHUNK_RADIUS; offsetX <= CARVER_CHUNK_RADIUS; offsetX++) {
            for (int offsetZ = -CARVER_CHUNK_RADIUS; offsetZ <= CARVER_CHUNK_RADIUS; offsetZ++) {
                ChunkPos carverChunk = new ChunkPos(chunkPos.x + offsetX, chunkPos.z + offsetZ);
                Holder<Biome> biome = session.generator()
                        .getBiomeSource()
                        .getNoiseBiome(
                                QuartPos.fromBlock(carverChunk.getMinBlockX()),
                                0,
                                QuartPos.fromBlock(carverChunk.getMinBlockZ()),
                                session.randomState().sampler());
                BiomeGenerationSettings settings = session.generator().getBiomeGenerationSettings(biome);
                int carverIndex = 0;
                for (Holder<ConfiguredWorldCarver<?>> holder
                        : settings.getCarvers(GenerationStep.Carving.AIR)) {
                    ConfiguredWorldCarver<?> carver = holder.value();
                    carveRandom.setLargeFeatureSeed(seed + carverIndex, carverChunk.x, carverChunk.z);
                    if (carver.isStartChunk(carveRandom)) {
                        carver.carve(
                                carvingContext,
                                target,
                                biomeManager::getBiome,
                                carveRandom,
                                session.noiseChunk().aquifer(),
                                carverChunk,
                                mask);
                    }
                    carverIndex++;
                }
            }
        }

        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> features(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.FEATURES);
        VanillaSectionFeatureRegion region = session.featureRegion();
        try {
            region.preflight();
        } catch (VanillaSectionFeatureDependencyException exception) {
            session.deferFeatures(exception);
            return CompletableFuture.completedFuture(session.access());
        }

        try {
            region.beginPlacement();
            VanillaSectionStructureIndex structures = session.structureIndex();
            VanillaSectionFeatureDecoration decoration = new VanillaSectionFeatureDecoration(
                    session,
                    structures,
                    region,
                    session.generateStructures());
            decoration.decorate();
            session.recordFeaturePlacements(decoration.featurePlacements());
            session.recordStructurePlacements(
                    decoration.structureIntersections(),
                    decoration.structurePlacements());
            region.commitPlacement();
        } catch (VanillaSectionFeatureDependencyException exception) {
            region.rollbackPlacement();
            session.deferFeatures(exception);
        } catch (RuntimeException | Error exception) {
            region.rollbackPlacement();
            throw exception;
        }
        return CompletableFuture.completedFuture(session.access());
    }

    private static VanillaSectionGenerationSession session(
            SectionGenerationContext context,
            SectionStatus expectedStatus) {
        if (!(context instanceof VanillaSectionGenerationContext vanillaContext)) {
            throw new IllegalArgumentException(
                    "Vanilla section stage requires VanillaSectionGenerationContext, got "
                            + context.getClass().getName());
        }
        if (vanillaContext.step().targetStatus() != expectedStatus) {
            throw new IllegalArgumentException(
                    "Expected section step " + expectedStatus + ", got "
                            + vanillaContext.step().targetStatus());
        }
        VanillaSectionGenerationSession session = vanillaContext.session();
        session.beginStage(expectedStatus);
        return session;
    }
}
