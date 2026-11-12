package com.maxy.gametest;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.maxy.MaxYMod;
import com.maxy.section.SectionStatus;
import com.maxy.section.generation.VanillaSectionFinalStateSource;
import com.maxy.section.generation.VanillaSectionGenerationPipeline;
import com.maxy.section.generation.VanillaSectionGenerationPipeline.VanillaSectionGenerationResult;
import com.maxy.section.generation.VanillaSectionGenerationSession;
import com.maxy.section.generation.VanillaSectionStructureIndex;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class VanillaSectionStructureDependencyGameTests {
    private static final List<SectionStatus> EXPECTED_STAGES = List.of(
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_REFERENCES,
            SectionStatus.NOISE,
            SectionStatus.SURFACE,
            SectionStatus.CARVERS,
            SectionStatus.FEATURES);

    private VanillaSectionStructureDependencyGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void unloadedNeighbourDefersStructureReferencesAtStructureStarts(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos targetPos = new ChunkPos(1670, 1600);
        ChunkPos neighbourPos = new ChunkPos(targetPos.x - 1, targetPos.z);
        Structure structure = structure(level);
        ProtoChunk targetColumn = newColumn(level, targetPos);
        targetColumn.addReferenceForStructure(structure, neighbourPos.toLong());

        VanillaSectionGenerationSession session = session(
                level,
                targetColumn,
                8,
                generator,
                randomState,
                chunkPos -> null,
                VanillaSectionFinalStateSource.unavailable());
        VanillaSectionGenerationResult result = new VanillaSectionGenerationPipeline().generate(session);

        helper.assertTrue(
                result.status() == SectionStatus.STRUCTURE_STARTS,
                "Expected STRUCTURE_REFERENCES to defer at STRUCTURE_STARTS, got " + result.status());
        helper.assertTrue(
                result.stageTrace().equals(List.of(SectionStatus.STRUCTURE_STARTS)),
                "Expected only STRUCTURE_STARTS in the stage trace, got " + result.stageTrace());
        helper.assertTrue(
                result.completedStatuses().equals(List.of(SectionStatus.STRUCTURE_STARTS)),
                "STRUCTURE_REFERENCES must not be reported as completed, got "
                        + result.completedStatuses());
        helper.assertTrue(result.structureDeferred(), "Expected structure deferral to be reported");
        helper.assertTrue(
                result.structureDeferralReason() != null
                        && result.structureDeferralReason().contains("waiting"),
                "Expected a waiting-for-neighbour reason, got " + result.structureDeferralReason());
        helper.assertTrue(
                result.structureWaitingColumnCount() == 1,
                "Expected one waiting column, got " + result.structureWaitingColumnCount());
        helper.assertTrue(
                result.structureMissingStartCount() == 0,
                "An absent source must report waiting, not missingStart, got "
                        + result.structureMissingStartCount());
        helper.assertTrue(
                result.structureMissingDependencyCount() == 1,
                "Expected one missing dependency, got " + result.structureMissingDependencyCount());
        helper.assertTrue(
                result.targetWriteCount() == 0 && result.discardedWriteCount() == 0,
                "Deferred STRUCTURE_REFERENCES must not write the target section");
        helper.assertFalse(result.completedTarget(), "A deferred structure handoff must not complete the target");

        VanillaSectionStructureIndex index = session.structureIndex();
        helper.assertFalse(index.resolutionComplete(), "Expected the unresolved index to stay incomplete");
        helper.assertTrue(
                index.waitingColumns().contains(neighbourPos),
                "Expected the unloaded neighbour column in the waiting set, got " + index.waitingColumns());
        helper.assertTrue(
                index.missingStartColumns().isEmpty(),
                "An absent source must not be reported as a missing start");
        helper.assertTrue(
                session.column().cachedEntryCount() == 0,
                "An incomplete structure index must not be cached in the column context");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void neighbourDataArrivalRetryResolvesAndDoesNotReuseUnresolvedSnapshot(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos targetPos = new ChunkPos(1671, 1600);
        ChunkPos neighbourPos = new ChunkPos(targetPos.x - 1, targetPos.z);
        int sectionY = 8;
        Structure structure = structure(level);
        BoundingBox box = new BoundingBox(
                targetPos.getMinBlockX(),
                0,
                targetPos.getMinBlockZ(),
                targetPos.getMinBlockX() + 3,
                15,
                targetPos.getMinBlockZ() + 3);
        ProtoChunk neighbourColumn = newColumn(level, neighbourPos);
        neighbourColumn.setStartForStructure(
                structure, structureStart(structure, neighbourPos, box));
        AtomicReference<VanillaSectionStructureIndex.ColumnStructureData> neighbourData =
                new AtomicReference<>();

        ProtoChunk targetColumn = newColumn(level, targetPos);
        targetColumn.addReferenceForStructure(structure, neighbourPos.toLong());
        VanillaSectionGenerationSession session = session(
                level,
                targetColumn,
                sectionY,
                generator,
                randomState,
                chunkPos -> chunkPos.equals(neighbourPos) ? neighbourData.get() : null,
                VanillaSectionFinalStateFixtures.completeRegion(
                        targetPos,
                        targetColumn.getMinSection(),
                        targetColumn.getMaxSection(),
                        sectionY));

        VanillaSectionGenerationResult first = new VanillaSectionGenerationPipeline().generate(session);
        helper.assertTrue(
                first.structureDeferred(),
                "Expected the first attempt to defer while the neighbour source is empty");
        helper.assertTrue(
                session.column().cachedEntryCount() == 0,
                "The unresolved snapshot must not be pinned in the column cache");

        neighbourData.set(VanillaSectionStructureIndex.ColumnStructureData.from(neighbourColumn));
        VanillaSectionGenerationResult retry = new VanillaSectionGenerationPipeline().generate(session);

        helper.assertTrue(
                retry.status() == SectionStatus.FEATURES,
                "Expected the retry to reach FEATURES, got " + retry.status());
        helper.assertFalse(retry.structureDeferred(), "Expected structure deferral to clear after retry");
        helper.assertFalse(
                retry.featuresDeferred(),
                "Expected FEATURES to complete with the fixture final state, got "
                        + retry.featureDeferralReason());
        helper.assertTrue(
                retry.stageTrace().equals(EXPECTED_STAGES),
                "Expected the full stage trace after retry, got " + retry.stageTrace());
        helper.assertTrue(
                retry.structureStartCount() == 1,
                "Expected the resolved neighbour start after retry, got "
                        + retry.structureStartCount());

        VanillaSectionStructureIndex resolved = session.structureIndex();
        helper.assertTrue(resolved.resolutionComplete(), "Expected the retry index to be complete");
        helper.assertTrue(
                resolved.resolvedReferenceCount() == 1,
                "Expected one resolved reference, got " + resolved.resolvedReferenceCount());
        helper.assertTrue(
                resolved.waitingColumns().isEmpty() && resolved.missingStartColumns().isEmpty(),
                "Expected no waiting or missing columns after retry");
        helper.assertTrue(
                session.structureIndex() == resolved,
                "Expected a complete structure index to be cached for later stages");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void availableColumnWithoutValidStartReportsMissingStartAndDefers(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos targetPos = new ChunkPos(1672, 1600);
        ChunkPos neighbourPos = new ChunkPos(targetPos.x - 1, targetPos.z);
        Structure structure = structure(level);
        ProtoChunk neighbourColumn = newColumn(level, neighbourPos);
        VanillaSectionStructureIndex.ColumnStructureData neighbourData =
                VanillaSectionStructureIndex.ColumnStructureData.from(neighbourColumn);

        ProtoChunk targetColumn = newColumn(level, targetPos);
        targetColumn.addReferenceForStructure(structure, neighbourPos.toLong());
        VanillaSectionGenerationSession session = session(
                level,
                targetColumn,
                8,
                generator,
                randomState,
                chunkPos -> chunkPos.equals(neighbourPos) ? neighbourData : null,
                VanillaSectionFinalStateSource.unavailable());
        VanillaSectionGenerationResult result = new VanillaSectionGenerationPipeline().generate(session);

        helper.assertTrue(
                result.status() == SectionStatus.STRUCTURE_STARTS,
                "Expected a missing start to defer STRUCTURE_REFERENCES at STRUCTURE_STARTS, got "
                        + result.status());
        helper.assertTrue(result.structureDeferred(), "Expected missingStart to defer the stage");
        helper.assertTrue(
                result.structureWaitingColumnCount() == 0,
                "An available column must not be counted as waiting, got "
                        + result.structureWaitingColumnCount());
        helper.assertTrue(
                result.structureMissingStartCount() == 1,
                "Expected one distinct missing start, got " + result.structureMissingStartCount());
        helper.assertTrue(
                result.structureMissingDependencyCount() == 1,
                "Expected one missing dependency, got " + result.structureMissingDependencyCount());
        helper.assertTrue(
                result.structureDeferralReason() != null
                        && result.structureDeferralReason().contains("missing"),
                "Expected a missing-start reason, got " + result.structureDeferralReason());
        helper.assertTrue(
                result.completedStatuses().equals(List.of(SectionStatus.STRUCTURE_STARTS)),
                "STRUCTURE_REFERENCES must not complete for a missing start, got "
                        + result.completedStatuses());
        helper.assertTrue(
                result.targetWriteCount() == 0 && result.discardedWriteCount() == 0,
                "Missing-start deferral must not write the target section");

        VanillaSectionStructureIndex index = session.structureIndex();
        helper.assertFalse(index.resolutionComplete(), "Expected the missing-start index to stay incomplete");
        helper.assertTrue(
                index.missingStartColumns().contains(neighbourPos),
                "Expected the referenced column in the missingStart set, got "
                        + index.missingStartColumns());
        helper.assertTrue(
                index.waitingColumns().isEmpty(),
                "An available column must not appear in the waiting set");

        BoundingBox nonIntersectingBox = new BoundingBox(
                targetPos.getMinBlockX() + 1000,
                0,
                targetPos.getMinBlockZ(),
                targetPos.getMinBlockX() + 1003,
                15,
                targetPos.getMinBlockZ() + 3);
        ProtoChunk nonIntersectingColumn = newColumn(level, neighbourPos);
        nonIntersectingColumn.setStartForStructure(
                structure,
                structureStart(structure, neighbourPos, nonIntersectingBox));
        VanillaSectionStructureIndex.ColumnStructureData nonIntersectingData =
                VanillaSectionStructureIndex.ColumnStructureData.from(nonIntersectingColumn);
        VanillaSectionStructureIndex nonIntersectingIndex = VanillaSectionStructureIndex.from(
                targetColumn,
                chunkPos -> chunkPos.equals(neighbourPos) ? nonIntersectingData : null);
        helper.assertFalse(
                nonIntersectingIndex.resolutionComplete(),
                "A start that does not intersect the target column must not resolve");
        helper.assertTrue(
                nonIntersectingIndex.missingStartColumns().contains(neighbourPos),
                "Expected a non-intersecting start to be reported as missingStart, got "
                        + nonIntersectingIndex.missingStartColumns());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void outOfRadiusReferencesArePreservedAndNotWaitable(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos targetPos = new ChunkPos(1673, 1600);
        int radius = VanillaSectionStructureIndex.STRUCTURE_REFERENCE_RADIUS;
        ChunkPos outsidePos = new ChunkPos(targetPos.x + radius + 1, targetPos.z);
        Structure structure = structure(level);
        ProtoChunk targetColumn = newColumn(level, targetPos);
        targetColumn.addReferenceForStructure(structure, outsidePos.toLong());
        VanillaSectionStructureIndex.ColumnStructureSource source = chunkPos -> {
            throw new AssertionError("Out-of-radius references must not query the column source: " + chunkPos);
        };

        VanillaSectionStructureIndex index = VanillaSectionStructureIndex.from(targetColumn, source);
        helper.assertTrue(index.resolutionComplete(), "Expected out-of-radius references to stay complete");
        helper.assertTrue(
                index.waitingColumnCount() == 0 && index.missingStartCount() == 0,
                "Out-of-radius references must not become waitable dependencies");
        helper.assertTrue(
                index.resolvedReferenceCount() == 0,
                "Out-of-radius references must not count as resolved references");
        helper.assertTrue(
                index.referenceCount() == 1
                        && index.referencesForStructure(structure).contains(outsidePos.toLong()),
                "Expected the out-of-radius reference to remain preserved");

        int sectionY = 8;
        VanillaSectionGenerationSession session = session(
                level,
                targetColumn,
                sectionY,
                generator,
                randomState,
                source,
                VanillaSectionFinalStateFixtures.completeRegion(
                        targetPos,
                        targetColumn.getMinSection(),
                        targetColumn.getMaxSection(),
                        sectionY));
        VanillaSectionGenerationResult result = new VanillaSectionGenerationPipeline().generate(session);
        helper.assertFalse(
                result.structureDeferred(),
                "Out-of-radius references must not defer STRUCTURE_REFERENCES, got "
                        + result.structureDeferralReason());
        helper.assertTrue(
                result.stageTrace().equals(EXPECTED_STAGES),
                "Expected the out-of-radius reference to keep the full pipeline running, got "
                        + result.stageTrace());
        helper.assertTrue(
                result.structureReferenceCount() == 1,
                "Expected the preserved out-of-radius reference, got "
                        + result.structureReferenceCount());
        helper.succeed();
    }

    private static VanillaSectionGenerationSession session(
            ServerLevel level,
            ProtoChunk column,
            int sectionY,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            VanillaSectionStructureIndex.ColumnStructureSource source,
            VanillaSectionFinalStateSource finalState) {
        return VanillaSectionGenerationSession.create(
                level,
                column,
                sectionY,
                generator,
                randomState,
                true,
                source,
                finalState);
    }

    private static ProtoChunk newColumn(ServerLevel level, ChunkPos chunkPos) {
        return new ProtoChunk(
                chunkPos,
                UpgradeData.EMPTY,
                LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight()),
                level.registryAccess().registryOrThrow(Registries.BIOME),
                null);
    }

    private static Structure structure(ServerLevel level) {
        return level.registryAccess()
                .registryOrThrow(Registries.STRUCTURE)
                .getOrThrow(BuiltinStructures.DESERT_PYRAMID);
    }

    private static StructureStart structureStart(Structure structure, ChunkPos chunkPos, BoundingBox box) {
        StructurePiece piece = new EmptyPiece(box);
        return new StructureStart(
                structure,
                chunkPos,
                0,
                new PiecesContainer(List.of(piece)));
    }

    private static NoiseBasedChunkGenerator noiseGenerator(ServerLevel level) {
        var registries = level.registryAccess();
        var settings = registries
                .lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var preset = registries
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
        return new NoiseBasedChunkGenerator(MultiNoiseBiomeSource.createFromPreset(preset), settings);
    }

    private static RandomState randomState(ServerLevel level, NoiseBasedChunkGenerator generator) {
        return RandomState.create(
                generator.generatorSettings().value(),
                level.registryAccess().lookupOrThrow(Registries.NOISE),
                level.getSeed());
    }

    private static final class EmptyPiece extends StructurePiece {
        private EmptyPiece(BoundingBox box) {
            super(StructurePieceType.SWAMPLAND_HUT, 0, box);
        }

        @Override
        public void postProcess(
                WorldGenLevel level,
                StructureManager structureManager,
                ChunkGenerator generator,
                RandomSource random,
                BoundingBox box,
                ChunkPos chunkPos,
                BlockPos pos) {
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        }
    }
}
