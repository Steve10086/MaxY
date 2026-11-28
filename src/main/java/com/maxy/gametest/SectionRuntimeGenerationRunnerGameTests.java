package com.maxy.gametest;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.debug.SectionNetworkProbe;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.GeneratedSectionLifecycle;
import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionRuntime.SectionAccessResult;
import com.maxy.section.SectionRuntime.SectionAccessStatus;
import com.maxy.section.SectionSkyLightSources;
import com.maxy.section.SectionStatus;
import com.maxy.section.VanillaSectionAccess;
import com.maxy.section.generation.SectionDependency;
import com.maxy.section.generation.SectionGenerationExecutor;
import com.maxy.section.generation.SectionGenerationPinListener;
import com.maxy.section.generation.SectionGenerationRadius;
import com.maxy.section.generation.SectionGenerationScheduler;
import com.maxy.section.generation.SectionPyramid;
import com.maxy.section.generation.SectionStep;
import com.maxy.section.generation.VanillaSectionFinalStateSource;
import com.maxy.section.generation.VanillaSectionGenerationPipeline;
import com.maxy.section.generation.VanillaSectionGenerationTasks;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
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
public final class SectionRuntimeGenerationRunnerGameTests {
    private SectionRuntimeGenerationRunnerGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void productionRunnerPublishesCarversFromLoadedColumn(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 13100);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ProtoChunk sampleColumn = newColumn(level, chunkPos);
        int sectionY = terrainSection(generator, randomState, sampleColumn);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);

        SectionGenerationScheduler scheduler = new SectionGenerationScheduler(
                VanillaSectionGenerationPipeline.pyramid(),
                run -> runtime.runScheduledGenerationStage(
                        run,
                        generator,
                        randomState,
                        VanillaSectionFinalStateSource.unavailable()),
                new NoopPins());

        try {
            CompletableFuture<SectionGenerationScheduler.RequestResult> request =
                    scheduler.request(sectionPos, SectionStatus.CARVERS);
            scheduler.drain();

            helper.assertTrue(request.isDone() && !request.isCompletedExceptionally(),
                    "Expected the production runner to complete the CARVERS request");
            helper.assertTrue(
                    request.join().achievedStatus() == SectionStatus.CARVERS,
                    "Expected CARVERS to be achieved, got " + request.join().achievedStatus());
            helper.assertTrue(
                    runtime.hasGeneratedSection(target, SectionStatus.CARVERS),
                    "Expected the production runner to publish CARVERS into the generated window");
            helper.assertFalse(
                    runtime.hasGeneratedSection(target, SectionStatus.FEATURES),
                    "A CARVERS request must not publish FEATURES");
            helper.assertFalse(
                    runtime.hasGeneratedSection(target, SectionStatus.FULL),
                    "Generated sections must never be published as FULL");
            helper.assertTrue(
                    runtime.getColumnStore(chunkPos.toLong()) != null
                            && runtime.getColumnStore(chunkPos.toLong()).getChunk() == chunk,
                    "The loaded test column must back the generated section");
        } finally {
            runtime.discardGeneratedSections(chunkPos);
            releaseTestChunk(level, chunkPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 800)
    public static void deferredFeaturesRetriesThroughProductionRunner(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 13110);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        // Section-band decoration only reads neighbours for placements inside this section, so use
        // an underground section: its ore placements read across the section boundary. A section
        // high in the air places nothing and has nothing to wait for.
        int sectionY = Math.max(chunk.getMinSection() + 1, 0);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        AtomicReference<VanillaSectionFinalStateSource> finalState =
                new AtomicReference<>(VanillaSectionFinalStateSource.unavailable());

        SectionGenerationScheduler scheduler = new SectionGenerationScheduler(
                featureOnlyPyramid(),
                run -> runtime.runScheduledGenerationStage(
                        run,
                        generator,
                        randomState,
                        finalState.get()),
                new NoopPins());

        try {
            CompletableFuture<SectionGenerationScheduler.RequestResult> request =
                    scheduler.request(sectionPos, SectionStatus.FEATURES);
            scheduler.tick();

            helper.assertFalse(request.isDone(), "Deferred FEATURES must not complete the request");
            helper.assertTrue(
                    scheduler.deferralCount() >= 1,
                    "Expected the production runner to report a FEATURES deferral");
            helper.assertTrue(
                    runtime.hasGeneratedSection(target, SectionStatus.CARVERS),
                    "A deferred FEATURES run must preserve and publish CARVERS");
            helper.assertFalse(
                    runtime.hasGeneratedSection(target, SectionStatus.FEATURES),
                    "A deferred FEATURES run must not publish FEATURES");

            finalState.set(VanillaSectionFinalStateFixtures.completeRegion(
                    chunkPos,
                    chunk.getMinSection(),
                    chunk.getMaxSection(),
                    sectionY));
            scheduler.notifyExternalStateChanged();
            for (int attempt = 0; attempt < 8 && !request.isDone(); attempt++) {
                scheduler.tick();
            }

            helper.assertTrue(
                    request.isDone() && !request.isCompletedExceptionally(),
                    "Expected the retried production runner to complete FEATURES");
            helper.assertTrue(
                    request.join().achievedStatus() == SectionStatus.FEATURES,
                    "Expected FEATURES after retry, got " + request.join().achievedStatus());
            helper.assertTrue(
                    runtime.hasGeneratedSection(target, SectionStatus.FEATURES),
                    "Expected the retried production runner to publish FEATURES");
            helper.assertFalse(
                    runtime.hasGeneratedSection(target, SectionStatus.FULL),
                    "Generated sections must never be published as FULL");
        } finally {
            runtime.discardGeneratedSections(chunkPos);
            releaseTestChunk(level, chunkPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void generatedSectionIsNotExposedBeforeFeaturesAndFeaturesArePreferred(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 13120);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 7;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        BlockPos markerPos = new BlockPos(
                chunkPos.getMinBlockX() + 1,
                SectionPos.sectionToBlockCoord(sectionY) + 2,
                chunkPos.getMinBlockZ() + 3);
        LevelChunkSection carvers = syntheticSection(level);
        carvers.setBlockState(1, 2, 3, Blocks.GOLD_BLOCK.defaultBlockState());
        LevelChunkSection features = syntheticSection(level);
        features.setBlockState(1, 2, 3, Blocks.DIAMOND_BLOCK.defaultBlockState());

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            level.setBlock(markerPos, Blocks.STONE.defaultBlockState(), 3);
            helper.assertTrue(
                    runtime.publishGeneratedSection(target, carvers, SectionStatus.CARVERS),
                    "Expected the CARVERS section to be published");

            SectionAccessResult carversAccess = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(carversAccess.isReady(), "Expected the loaded column to materialize normally");
            helper.assertTrue(
                    level.getBlockState(markerPos).is(Blocks.STONE),
                    "A generated CARVERS section must not be exposed before FEATURES");
            helper.assertFalse(
                    carversAccess.section() == carvers,
                    "Materialization must not use a generated section below FEATURES");
            helper.assertTrue(
                    runtime.getStore().get(sectionPos).getAccess() instanceof VanillaSectionAccess access
                            && access.getSection() != carvers,
                    "A CARVERS generated section must not be attached as the materialized access");

            helper.assertTrue(
                    runtime.publishGeneratedSection(target, features, SectionStatus.FEATURES),
                    "Expected the FEATURES section to replace the CARVERS entry");
            SectionAccessResult pending = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(
                    pending.status() == SectionAccessStatus.LIGHT_PENDING && !pending.isReady(),
                    "Generated FEATURES must wait for light before READY, got " + pending.status());
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == GeneratedSectionLifecycle.Stage.LIGHT,
                    "Generated FEATURES must start its post-FEATURES lifecycle, got "
                            + runtime.generatedSectionStage(sectionPos));
        });
        sequence.thenWaitUntil(() -> {
            runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);
            helper.assertTrue(
                    runtime.isGeneratedSectionFull(sectionPos),
                    "Waiting for generated FEATURES lifecycle FULL, stage="
                            + runtime.generatedSectionStage(sectionPos));
        });
        sequence.thenExecute(() -> {
            try {
                SectionAccessResult featuresAccess = runtime.ensureSectionAccess(
                        sectionPos,
                        FullSectionStatus.FULL);
                helper.assertTrue(
                        featuresAccess.isReady(),
                        "Expected the generated FEATURES section to materialize after lifecycle FULL");
                helper.assertTrue(
                        level.getBlockState(markerPos).is(Blocks.DIAMOND_BLOCK),
                        "A generated FEATURES section must replace the loaded LevelChunk section");
                helper.assertTrue(
                        featuresAccess.section() == features,
                        "ensureSectionAccess must expose the generated FEATURES section");
                helper.assertTrue(
                        runtime.getStore().get(sectionPos).getAccess() instanceof VanillaSectionAccess access
                                && access.getSection() == features,
                        "Materialized access must point at the generated FEATURES section");
                helper.assertTrue(
                        featuresAccess.holder().isFullStatusAtLeast(FullSectionStatus.FULL),
                        "A materialized FEATURES section must satisfy FULL");
                helper.assertFalse(
                        runtime.hasGeneratedSection(target, SectionStatus.FULL),
                        "Generated sections must never be published as FULL");
            } finally {
                runtime.discardGeneratedSections(chunkPos);
                level.setBlock(markerPos, Blocks.AIR.defaultBlockState(), 3);
                runtime.getStore().delete(sectionPos);
                releaseTestChunk(level, chunkPos);
            }
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void missingColumnGeneratesFreshSectionWithoutLoadingColumn(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        ChunkPos chunkPos = unloadedChunk(helper, 13130);
        long sectionPos = SectionPos.asLong(chunkPos.x, 4, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        CompletableFuture<SectionGenerationScheduler.RequestResult> request =
                runtime.requestGeneratedSection(sectionPos, SectionStatus.CARVERS);

        try {
            runtime.generationScheduler().drain();
            helper.assertTrue(
                    request.isDone() && !request.isCompletedExceptionally(),
                    "Fresh-column CARVERS must complete without a loaded column");
            helper.assertTrue(
                    request.join().achievedStatus().isOrAfter(SectionStatus.CARVERS),
                    "Expected CARVERS from the fresh column, got " + request.join().achievedStatus());
            helper.assertTrue(
                    runtime.hasGeneratedSection(target, SectionStatus.CARVERS),
                    "Fresh-column generation must publish the CARVERS section");
            helper.assertTrue(
                    level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z) == null,
                    "Fresh-column generation must not force-load the chunk");
            helper.assertTrue(
                    runtime.getColumnStore(chunkPos.toLong()) == null,
                    "Fresh-column generation must not create a ColumnStore");
        } finally {
            runtime.cancelGeneratedSection(sectionPos);
            runtime.discardGeneratedSections(chunkPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 800)
    public static void deferredStructureReferencesRetriesThroughProductionRunner(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos targetPos = reserveTestChunk(level, origin, 13140);
        LevelChunk targetChunk = level.getChunk(targetPos.x, targetPos.z);
        ChunkPos neighbourPos = new ChunkPos(targetPos.x - 1, targetPos.z);
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        int sectionY = targetChunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(targetPos.x, sectionY, targetPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        Structure structure = structure(level);
        BoundingBox box = new BoundingBox(
                targetPos.getMinBlockX(),
                SectionPos.sectionToBlockCoord(sectionY),
                targetPos.getMinBlockZ(),
                targetPos.getMinBlockX() + 3,
                SectionPos.sectionToBlockCoord(sectionY) + 15,
                targetPos.getMinBlockZ() + 3);
        targetChunk.addReferenceForStructure(structure, neighbourPos.toLong());
        VanillaSectionFinalStateSource finalState = VanillaSectionFinalStateFixtures.completeRegion(
                targetPos,
                targetChunk.getMinSection(),
                targetChunk.getMaxSection(),
                sectionY);

        SectionGenerationScheduler scheduler = new SectionGenerationScheduler(
                featureOnlyPyramid(),
                run -> runtime.runScheduledGenerationStage(run, generator, randomState, finalState),
                new NoopPins());

        try {
            CompletableFuture<SectionGenerationScheduler.RequestResult> request =
                    scheduler.request(sectionPos, SectionStatus.FEATURES);
            scheduler.tick();

            helper.assertFalse(request.isDone(), "Deferred STRUCTURE_REFERENCES must not complete the request");
            helper.assertTrue(
                    scheduler.deferralCount() >= 1,
                    "Expected the production runner to defer on unresolved structure references");
            helper.assertFalse(
                    runtime.hasGeneratedSection(target, SectionStatus.CARVERS),
                    "Structure deferral must not publish a section");

            reserveChunk(level, neighbourPos);
            LevelChunk neighbourChunk = level.getChunk(neighbourPos.x, neighbourPos.z);
            neighbourChunk.setStartForStructure(
                    structure,
                    structureStart(structure, neighbourPos, box));
            scheduler.notifyColumnAvailable(neighbourPos.toLong());
            for (int attempt = 0; attempt < 8 && !request.isDone(); attempt++) {
                scheduler.tick();
            }

            helper.assertTrue(
                    request.isDone() && !request.isCompletedExceptionally(),
                    "Expected the retried production runner to resolve the structure reference");
            helper.assertTrue(
                    request.join().achievedStatus() == SectionStatus.FEATURES,
                    "Expected FEATURES after the structure retry, got " + request.join().achievedStatus());
            helper.assertTrue(
                    runtime.hasGeneratedSection(target, SectionStatus.FEATURES),
                    "Expected the retried production runner to publish FEATURES");
        } finally {
            runtime.discardGeneratedSections(targetPos);
            releaseTestChunk(level, neighbourPos);
            releaseTestChunk(level, targetPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "p3Lifecycle")
    public static void lateWritesApplyOnceToGeneratedFeaturesInOrder(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 13150);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        BlockPos first = new BlockPos(
                chunkPos.getMinBlockX() + 1,
                SectionPos.sectionToBlockCoord(sectionY) + 2,
                chunkPos.getMinBlockZ() + 3);
        BlockPos second = first.east();
        var bus = runtime.deferredWriteBus();
        int appliedBefore = bus.lateAppliedWriteCount();

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.discardGeneratedSections(chunkPos);
            runtime.dematerializeSection(sectionPos);
            runtime.getStore().delete(sectionPos);
            bus.markCompleted(target);

            bus.publish(target, first, Blocks.STONE.defaultBlockState());
            bus.publish(target, second, Blocks.DIRT.defaultBlockState());
            bus.publish(target, first, Blocks.GOLD_BLOCK.defaultBlockState());

            helper.assertTrue(
                    bus.latePendingWriteCount(target) == 2,
                    "Expected two deduplicated pending late writes, got "
                            + bus.latePendingWriteCount(target));
            helper.assertTrue(
                    bus.lateAppliedWriteCount() == appliedBefore,
                    "An unavailable section must retain late writes instead of applying them");
            helper.assertTrue(
                    runtime.applyPendingLateWrites(sectionPos) == 0,
                    "An unavailable section must not apply late writes");

            LevelChunkSection features = syntheticSection(level);
            helper.assertTrue(
                    runtime.publishGeneratedSection(target, features, SectionStatus.FEATURES),
                    "Expected the FEATURES section to be published");

            helper.assertTrue(
                    features.getBlockState(1, 2, 3).is(Blocks.GOLD_BLOCK),
                    "Expected the repeated late position to keep its last state");
            helper.assertTrue(
                    features.getBlockState(2, 2, 3).is(Blocks.DIRT),
                    "Expected the second late position to be applied");
            helper.assertTrue(
                    bus.latePendingWriteCount(target) == 0,
                    "Expected all applied late writes to leave the late ledger");
            helper.assertTrue(
                    bus.lateAppliedWriteCount() == appliedBefore + 2,
                    "Expected exactly two late writes to be recorded as applied");
            helper.assertTrue(
                    bus.drainLate(target).isEmpty(),
                    "Applied late writes must not be drainable a second time");
            helper.assertTrue(
                    runtime.applyPendingLateWrites(sectionPos) == 0,
                    "Repeated application must be exactly-once");

            SectionAccessResult pending = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(
                    pending.status() == SectionAccessStatus.LIGHT_PENDING && !pending.isReady(),
                    "Generated FEATURES must wait for light before READY, got " + pending.status());
        });
        sequence.thenWaitUntil(() -> {
            runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);
            helper.assertTrue(
                    runtime.isGeneratedSectionFull(sectionPos),
                    "Waiting for generated FEATURES lifecycle FULL, stage="
                            + runtime.generatedSectionStage(sectionPos));
        });
        sequence.thenExecute(() -> {
            try {
                LevelChunkSection features = runtime.getGeneratedSection(
                        target,
                        SectionStatus.FEATURES);
                SectionAccessResult access = runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);
                helper.assertTrue(
                        access.isReady(),
                        "Expected the generated FEATURES section to materialize after lifecycle FULL");
                helper.assertTrue(
                        access.section() == features,
                        "Late-write application must stay on the generated FEATURES section");
                helper.assertTrue(
                        level.getBlockState(first).is(Blocks.GOLD_BLOCK)
                                && level.getBlockState(second).is(Blocks.DIRT),
                        "Expected late writes to be visible after FEATURES materialization");
                helper.assertTrue(
                        bus.lateAppliedWriteCount() == appliedBefore + 2,
                        "Materialization must not reapply already-drained late writes");

                runtime.discardGeneratedSections(chunkPos);
                bus.publish(target, second, Blocks.EMERALD_BLOCK.defaultBlockState());
                helper.assertTrue(
                        level.getBlockState(second).is(Blocks.EMERALD_BLOCK),
                        "A late write must fall back to the materialized LevelChunk section");
                helper.assertTrue(
                        bus.lateAppliedWriteCount() == appliedBefore + 3
                                && bus.latePendingWriteCount(target) == 0,
                        "The materialized-section late write must be applied exactly once");
            } finally {
                runtime.discardGeneratedSections(chunkPos);
                level.setBlock(first, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(second, Blocks.AIR.defaultBlockState(), 3);
                runtime.getStore().delete(sectionPos);
                releaseTestChunk(level, chunkPos);
            }
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 200, batch = "p3Lifecycle")
    public static void ensureSectionAccessRequestsFreshGenerationOnceWithoutLoadingColumn(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        ChunkPos chunkPos = unloadedChunk(helper, 13160);
        long sectionPos = SectionPos.asLong(chunkPos.x, 4, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        SectionRuntime.GenerationTriggerCounts triggersBefore = runtime.generationTriggerCounts();

        SectionAccessResult first = runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);
        SectionAccessResult second = runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);

        try {
            SectionRuntime.GenerationTriggerCounts triggersAfter = runtime.generationTriggerCounts();
            helper.assertTrue(
                    triggersAfter.accessRequests() >= triggersBefore.accessRequests() + 1,
                    "The first access must go through the single access trigger, before="
                            + triggersBefore + " after=" + triggersAfter);
            helper.assertTrue(
                    triggersAfter.deduplicatedRequests() >= triggersBefore.deduplicatedRequests() + 1,
                    "The repeated access must be counted as a deduplicated generation request, before="
                            + triggersBefore + " after=" + triggersAfter);
            helper.assertTrue(
                    first.status() == SectionAccessStatus.GENERATION_REQUESTED && !first.isReady(),
                    "Expected a non-ready generation request, got " + first.status());
            helper.assertTrue(
                    second.status() == SectionAccessStatus.GENERATION_REQUESTED && !second.isReady(),
                    "Repeated access must return the same non-ready generation request");
            helper.assertTrue(
                    runtime.hasPendingGeneratedAccess(sectionPos),
                    "Expected the section access to request generated FEATURES");
            helper.assertTrue(
                    runtime.pendingGeneratedAccessCount(sectionPos) == 1,
                    "Repeated access must not duplicate the pending request, got "
                            + runtime.pendingGeneratedAccessCount(sectionPos));
            helper.assertTrue(
                    runtime.generationScheduler().hasTask(sectionPos),
                    "Expected exactly one scheduled task for the target section");
            helper.assertTrue(
                    level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z) == null,
                    "Section access must not force-load the missing column");
            helper.assertTrue(
                    runtime.getColumnStore(chunkPos.toLong()) == null,
                    "Section access must not create a ColumnStore for a missing column");

            runtime.generationScheduler().drain();
            helper.assertTrue(
                    runtime.hasGeneratedSection(target, SectionStatus.CARVERS),
                    "Section access must generate fresh CARVERS without a loaded column, stage="
                            + runtime.generatedSectionStage(sectionPos));
            helper.assertTrue(
                    level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z) == null,
                    "Fresh generation must not force-load the missing column");
            helper.assertTrue(
                    runtime.getColumnStore(chunkPos.toLong()) == null,
                    "Fresh generation must not create a ColumnStore for a missing column");
        } finally {
            runtime.cancelGeneratedSection(sectionPos);
            runtime.discardGeneratedSections(chunkPos);
        }

        helper.assertFalse(
                runtime.hasPendingGeneratedAccess(sectionPos),
                "Cancelling the request must clear the pending access entry");
        helper.assertFalse(
                runtime.generationScheduler().hasTask(sectionPos),
                "Cancelling the request must retire its scheduled task");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600, batch = "p3Lifecycle")
    public static void generatedSubFeaturesSectionDoesNotEnterLightOrNetworkPath(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        if (!Config.SECTION_NETWORK_SYNC_ENABLED.get()
                || !Config.SECTION_LIFECYCLE_ENABLED.get()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 13170);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        BlockPos markerPos = new BlockPos(
                chunkPos.getMinBlockX() + 1,
                SectionPos.sectionToBlockCoord(sectionY) + 2,
                chunkPos.getMinBlockZ() + 3);

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.discardGeneratedSections(chunkPos);
            runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);
            for (int attempt = 0; attempt < 20; attempt++) {
                runtime.tick();
            }

            SectionSkyLightSources skySources =
                    (SectionSkyLightSources) ((ChunkAccessAccessor) chunk).maxy$getSkyLightSources();
            int sourceBefore = skySources.getLowestSourceY(1, 3);

            LevelChunkSection carvers = syntheticSection(level);
            carvers.setBlockState(1, 2, 3, Blocks.GLOWSTONE.defaultBlockState());
            helper.assertTrue(
                    runtime.publishGeneratedSection(target, carvers, SectionStatus.CARVERS),
                    "Expected the CARVERS section to be published");

            SectionAccessResult carversAccess = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(carversAccess.isReady(), "Expected the loaded column to materialize normally");
            helper.assertFalse(
                    carversAccess.section() == carvers,
                    "A generated CARVERS section must not be exposed through access");
            helper.assertFalse(
                    level.getBlockState(markerPos).is(Blocks.GLOWSTONE),
                    "A generated CARVERS section must not change LevelChunk terrain");

            for (int attempt = 0; attempt < 5; attempt++) {
                runtime.tick();
            }
            helper.assertFalse(
                    runtime.hasPendingSectionNetwork(sectionPos),
                    "A generated section below FEATURES must not queue network exposure");
            helper.assertTrue(
                    skySources.getLowestSourceY(1, 3) == sourceBefore,
                    "A generated section below FEATURES must not update the sky-light source path");
            helper.assertTrue(
                    blockLightAt(level, target, 1, 2, 3) == 0,
                    "A generated section below FEATURES must not update block light");

            LevelChunkSection features = syntheticSection(level);
            features.setBlockState(1, 2, 3, Blocks.GLOWSTONE.defaultBlockState());
            SectionNetworkProbe.reset();
            SectionNetworkProbe.enabled = true;
            helper.assertTrue(
                    runtime.publishGeneratedSection(target, features, SectionStatus.FEATURES),
                    "Expected the FEATURES section to replace the CARVERS entry");
            SectionAccessResult pending = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(
                    pending.status() == SectionAccessStatus.LIGHT_PENDING && !pending.isReady(),
                    "Generated FEATURES must wait for light before READY, got " + pending.status());
            helper.assertFalse(
                    runtime.hasPendingSectionNetwork(sectionPos),
                    "Generated FEATURES must not queue network before LIGHT is ready");
            helper.assertTrue(
                    skySources.getLowestSourceY(1, 3) == markerPos.getY() + 1,
                    "Generated FEATURES INITIALIZE_LIGHT must update the sky-light source path");
            helper.assertTrue(
                    skySources.getLowestSourceY(1, 3) > sourceBefore,
                    "Generated FEATURES must advance the sky-light source above the previous terrain source");
        });
        sequence.thenWaitUntil(() -> {
            runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);
            helper.assertTrue(
                    runtime.isGeneratedSectionFull(sectionPos),
                    "Waiting for generated FEATURES lifecycle FULL, stage="
                            + runtime.generatedSectionStage(sectionPos));
            helper.assertTrue(
                    SectionNetworkProbe.captures().stream()
                            .anyMatch(capture -> capture.chunkKey() == chunkPos.toLong()),
                    "Waiting for generated FEATURES network exposure after lifecycle FULL, pending="
                            + runtime.hasPendingSectionNetwork(sectionPos));
        });
        sequence.thenExecute(() -> {
            try {
                SectionAccessResult featuresAccess = runtime.ensureSectionAccess(
                        sectionPos,
                        FullSectionStatus.FULL);
                helper.assertTrue(
                        featuresAccess.isReady(),
                        "Expected the generated FEATURES section to materialize after lifecycle FULL");
                LevelChunkSection features = runtime.getGeneratedSection(
                        target,
                        SectionStatus.FEATURES);
                helper.assertTrue(
                        featuresAccess.section() == features,
                        "Generated FEATURES must be exposed through the existing materialization path");
                helper.assertTrue(
                        level.getBlockState(markerPos).is(Blocks.GLOWSTONE),
                        "Generated FEATURES must replace the loaded LevelChunk section");
                boolean captured = SectionNetworkProbe.captures().stream()
                        .anyMatch(capture -> capture.chunkKey() == chunkPos.toLong());
                helper.assertTrue(
                        captured,
                        "Generated FEATURES must enter the network path only after lifecycle FULL");
            } finally {
                SectionNetworkProbe.enabled = false;
                SectionNetworkProbe.reset();
                runtime.discardGeneratedSections(chunkPos);
                level.setBlock(markerPos, Blocks.AIR.defaultBlockState(), 3);
                runtime.getStore().delete(sectionPos);
                releaseTestChunk(level, chunkPos);
            }
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 1000, batch = "p3Lifecycle")
    public static void cancelingTargetWhileRealDependenciesRunClearsPartialWindowAndPins(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        List<ChunkPos> reserved = new ArrayList<>();
        ChunkPos targetPos = reserveTestChunk(level, origin, 13400);
        reserved.add(targetPos);
        LevelChunk targetChunk = level.getChunk(targetPos.x, targetPos.z);
        int sectionY = targetChunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(targetPos.x, sectionY, targetPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                if (x == 0 && z == 0) {
                    continue;
                }

                ChunkPos dependencyPos = new ChunkPos(targetPos.x + x, targetPos.z + z);
                reserveChunk(level, dependencyPos);
                reserved.add(dependencyPos);
            }
        }

        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        SectionGenerationScheduler scheduler = new SectionGenerationScheduler(
                VanillaSectionGenerationPipeline.pyramid(),
                run -> runtime.runScheduledGenerationStage(
                        run,
                        generator,
                        randomState,
                        VanillaSectionFinalStateSource.unavailable()),
                runtime.generationPinListener());
        int windowBaseline = runtime.generatedSectionMetrics().count();
        int pinnedBaseline = runtime.generatedSectionMetrics().pinnedEntries();
        int lifecycleBaseline = runtime.generatedSectionLifecycleMetrics().trackedSections();
        int columnPinBaseline = runtime.generationColumnPinCount();
        CompletableFuture<SectionGenerationScheduler.RequestResult> request = null;

        try {
            request = scheduler.request(sectionPos, SectionStatus.FEATURES);
            for (int attempt = 0; attempt < 400
                    && scheduler.completedTaskCount() == 0
                    && !request.isDone();
                    attempt++) {
                scheduler.tick(4);
            }

            helper.assertTrue(
                    scheduler.completedTaskCount() > 0,
                    "Expected at least one real dependency stage to complete");
            helper.assertFalse(
                    request.isDone(),
                    "The FEATURES target must still be waiting while its real dependencies run");
            helper.assertTrue(
                    scheduler.taskCount() > 1,
                    "Expected the target and dependency tasks to remain scheduled");
            helper.assertTrue(
                    runtime.generationColumnPinCount() > columnPinBaseline,
                    "In-flight real generation must pin its dependency columns");
            helper.assertTrue(
                    runtime.generatedSectionMetrics().count() > windowBaseline,
                    "Completed real dependencies must publish partial generated entries");

            helper.assertTrue(
                    scheduler.cancel(sectionPos) > 0,
                    "Cancellation must find the pending target task chain");
            helper.assertTrue(
                    request.isCancelled(),
                    "Cancellation must cancel the pending target request");
            helper.assertTrue(
                    scheduler.taskCount() == 0,
                    "Cancellation must retire every task, got " + scheduler.taskCount());
            helper.assertTrue(
                    scheduler.dependencyCount() == 0,
                    "Cancellation must clear the dependency index, got "
                            + scheduler.dependencyCount());
            helper.assertTrue(
                    runtime.generationColumnPinCount() == columnPinBaseline,
                    "Cancellation must release every column pin");
            helper.assertTrue(
                    runtime.generatedSectionMetrics().pinnedEntries() == pinnedBaseline,
                    "Cancellation must release every generated-window pin");
            helper.assertTrue(
                    runtime.generatedSectionMetrics().count() == windowBaseline,
                    "Cancellation must discard generated entries produced for the cancelled chain");
            helper.assertTrue(
                    runtime.generatedSectionWindow().status(target) == null,
                    "The cancelled target must not keep a partial generated entry");
            helper.assertTrue(
                    runtime.generatedSectionLifecycleMetrics().trackedSections() == lifecycleBaseline,
                    "Cancellation must not leave a post-FEATURES lifecycle entry");
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == null,
                    "The cancelled target must not enter the generated lifecycle");
            helper.assertFalse(
                    runtime.isGeneratedFeatureSection(sectionPos),
                    "A cancelled request must not be recorded as a generated FEATURES section");
            helper.assertFalse(
                    runtime.isGeneratedSectionFull(sectionPos),
                    "A cancelled request must never reach FULL");
            helper.assertFalse(
                    runtime.hasPendingSectionNetwork(sectionPos),
                    "A cancelled request must never queue network exposure");
            helper.assertFalse(
                    runtime.hasGeneratedSection(target, SectionStatus.FULL),
                    "A cancelled request must never publish FULL");
            assertNoGeneratedSectionsAround(helper, runtime, targetPos, sectionY);
        } finally {
            scheduler.cancelAll();
            for (ChunkPos chunkPos : reserved) {
                runtime.discardGeneratedSections(chunkPos);
                releaseTestChunk(level, chunkPos);
            }
            runtime.getStore().delete(sectionPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 800, batch = "p3Lifecycle")
    public static void repeatedRealRunnerCancelCyclesIgnoreLateCallbacksAndLeaveNoState(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 13410);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        AtomicReference<CompletableFuture<SectionGenerationExecutor.SectionGenerationResult>> gate =
                new AtomicReference<>();
        AtomicReference<SectionGenerationExecutor.SectionGenerationResult> completed =
                new AtomicReference<>();
        SectionGenerationScheduler scheduler = new SectionGenerationScheduler(
                VanillaSectionGenerationPipeline.pyramid(),
                run -> {
                    CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> actual =
                            runtime.runScheduledGenerationStage(
                                    run,
                                    generator,
                                    randomState,
                                    VanillaSectionFinalStateSource.unavailable());
                    CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> held =
                            new CompletableFuture<>();
                    gate.set(held);
                    actual.whenComplete((result, error) -> {
                        if (error != null) {
                            held.completeExceptionally(error);
                        } else {
                            completed.set(result);
                        }
                    });
                    return held;
                },
                runtime.generationPinListener());
        int windowBaseline = runtime.generatedSectionMetrics().count();
        int pinnedBaseline = runtime.generatedSectionMetrics().pinnedEntries();
        int lifecycleBaseline = runtime.generatedSectionLifecycleMetrics().trackedSections();
        int columnPinBaseline = runtime.generationColumnPinCount();

        try {
            for (int cycle = 0; cycle < 8; cycle++) {
                gate.set(null);
                completed.set(null);
                CompletableFuture<SectionGenerationScheduler.RequestResult> request =
                        scheduler.request(sectionPos, SectionStatus.CARVERS);
                scheduler.tick();

                helper.assertFalse(
                        request.isDone(),
                        "Cycle " + cycle + ": the real runner completion must still be in flight");
                helper.assertTrue(
                        runtime.hasGeneratedSection(target, SectionStatus.CARVERS),
                        "Cycle " + cycle + ": the real runner must publish CARVERS before its"
                                + " future completes");
                helper.assertTrue(
                        runtime.generationColumnPinCount() > columnPinBaseline,
                        "Cycle " + cycle + ": an in-flight request must pin its column");
                CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> held = gate.get();
                helper.assertTrue(
                        held != null,
                        "Cycle " + cycle + ": the held real-runner future was not captured");

                helper.assertTrue(
                        scheduler.cancel(sectionPos) > 0,
                        "Cycle " + cycle + ": cancellation must find the in-flight task");
                helper.assertTrue(
                        request.isCancelled(),
                        "Cycle " + cycle + ": cancellation must cancel the request future");
                assertCancelledRealRunnerState(
                        helper,
                        runtime,
                        scheduler,
                        sectionPos,
                        target,
                        windowBaseline,
                        pinnedBaseline,
                        lifecycleBaseline,
                        columnPinBaseline,
                        cycle);

                held.complete(completed.get());
                scheduler.tick();
                assertCancelledRealRunnerState(
                        helper,
                        runtime,
                        scheduler,
                        sectionPos,
                        target,
                        windowBaseline,
                        pinnedBaseline,
                        lifecycleBaseline,
                        columnPinBaseline,
                        cycle);
                helper.assertFalse(
                        runtime.hasPendingGeneratedAccess(sectionPos),
                        "Cycle " + cycle + ": cancellation must not leave a pending access entry");
            }
        } finally {
            scheduler.cancelAll();
            runtime.discardGeneratedSections(chunkPos);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200, batch = "p3Lifecycle")
    public static void repeatedAccessRequestCancelCyclesLeaveNoPendingAccessOrTasks(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        ChunkPos chunkPos = unloadedChunk(helper, 13420);
        long sectionPos = SectionPos.asLong(chunkPos.x, 4, chunkPos.z);
        int queuedBaseline = runtime.queuedGeneratedAccessCount();
        int taskBaseline = runtime.generationScheduler().taskCount();
        int dependencyBaseline = runtime.generationScheduler().dependencyCount();
        int columnPinBaseline = runtime.generationColumnPinCount();

        try {
            for (int cycle = 0; cycle < 16; cycle++) {
                SectionAccessResult access = runtime.ensureSectionAccess(
                        sectionPos,
                        FullSectionStatus.FULL);
                helper.assertTrue(
                        access.status() == SectionAccessStatus.GENERATION_REQUESTED,
                        "Cycle " + cycle + ": expected a generation request, got " + access.status());
                helper.assertTrue(
                        runtime.pendingGeneratedAccessCount(sectionPos) == 1,
                        "Cycle " + cycle + ": expected exactly one pending access entry");
                helper.assertTrue(
                        runtime.generationScheduler().hasTask(sectionPos),
                        "Cycle " + cycle + ": expected a scheduled generation task");
                helper.assertTrue(
                        runtime.generationColumnPinCount() > columnPinBaseline,
                        "Cycle " + cycle + ": expected the request to pin its column");

                helper.assertTrue(
                        runtime.cancelGeneratedSection(sectionPos),
                        "Cycle " + cycle + ": cancellation must find the requested task");
                helper.assertFalse(
                        runtime.hasPendingGeneratedAccess(sectionPos),
                        "Cycle " + cycle + ": cancellation must clear the pending access entry");
                helper.assertTrue(
                        runtime.queuedGeneratedAccessCount() == queuedBaseline,
                        "Cycle " + cycle + ": cancellation must not queue an exposure");
                helper.assertFalse(
                        runtime.generationScheduler().hasTask(sectionPos),
                        "Cycle " + cycle + ": cancellation must retire the task");
                helper.assertTrue(
                        runtime.generationScheduler().taskCount() == taskBaseline,
                        "Cycle " + cycle + ": cancellation must not leak scheduler tasks");
                helper.assertTrue(
                        runtime.generationScheduler().dependencyCount() == dependencyBaseline,
                        "Cycle " + cycle + ": cancellation must not leak dependency entries");
                helper.assertTrue(
                        runtime.generationColumnPinCount() == columnPinBaseline,
                        "Cycle " + cycle + ": cancellation must release the column pin");
            }

            runtime.generationScheduler().tick();
            helper.assertFalse(
                    runtime.hasPendingGeneratedAccess(sectionPos),
                    "A later scheduler tick must not resurrect a cancelled access request");
            helper.assertTrue(
                    runtime.queuedGeneratedAccessCount() == queuedBaseline,
                    "A later scheduler tick must not queue a cancelled exposure");
            helper.assertFalse(
                    level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z) != null,
                    "Cancelled access requests must never force-load the column");
            helper.assertTrue(
                    runtime.getColumnStore(chunkPos.toLong()) == null,
                    "Cancelled access requests must never create a ColumnStore");
        } finally {
            runtime.cancelGeneratedSection(sectionPos);
            runtime.cancelGeneratedColumn(chunkPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "p3Lifecycle")
    public static void chunkUnloadDuringPendingRealGenerationCancelsAndClearsPartialState(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 13430);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        int pendingSectionY = sectionY - 2;
        int lateSectionY = sectionY - 3;
        SectionPos pendingSection = SectionPos.of(chunkPos.x, pendingSectionY, chunkPos.z);
        SectionPos lateSection = SectionPos.of(chunkPos.x, lateSectionY, chunkPos.z);
        BlockPos pendingWritePos = new BlockPos(
                chunkPos.getMinBlockX() + 1,
                SectionPos.sectionToBlockCoord(pendingSectionY) + 1,
                chunkPos.getMinBlockZ() + 1);
        BlockPos lateWritePos = new BlockPos(
                chunkPos.getMinBlockX() + 2,
                SectionPos.sectionToBlockCoord(lateSectionY) + 1,
                chunkPos.getMinBlockZ() + 2);
        var bus = runtime.deferredWriteBus();
        int queuedBaseline = runtime.queuedGeneratedAccessCount();
        int taskBaseline = runtime.generationScheduler().taskCount();
        int dependencyBaseline = runtime.generationScheduler().dependencyCount();
        int columnPinBaseline = runtime.generationColumnPinCount();
        int windowBaseline = runtime.generatedSectionMetrics().count();
        int lifecycleBaseline = runtime.generatedSectionLifecycleMetrics().trackedSections();
        if (com.maxy.section.ColumnWindow.isWindowed(chunk)) {
            // Lazy slots (ColumnWindow): a null slot is an unallocated section, which counts as usable,
            // so "missing" cannot be simulated by nulling it. The pending-write checks are off-mode only.
            helper.succeed();
            return;
        }
        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        int sectionIndex = chunk.getSectionIndex(SectionPos.sectionToBlockCoord(sectionY));
        LevelChunkSection originalSection = sections[sectionIndex];
        sections[sectionIndex] = null;

        try {
            bus.publish(pendingSection, pendingWritePos, Blocks.STONE.defaultBlockState());
            bus.markCompleted(lateSection);
            bus.publish(lateSection, lateWritePos, Blocks.DIRT.defaultBlockState());
            helper.assertTrue(
                    bus.pendingWriteCount(pendingSection) == 1,
                    "Expected a pending deferred write before unload");
            helper.assertTrue(
                    bus.latePendingWriteCount(lateSection) == 1,
                    "Expected a late deferred write before unload");

            SectionAccessResult access = runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);
            helper.assertTrue(
                    access.status() == SectionAccessStatus.GENERATION_REQUESTED,
                    "A missing section must request generated FEATURES, got " + access.status());
            helper.assertTrue(
                    runtime.hasPendingGeneratedAccess(sectionPos),
                    "Expected the access request to stay pending before unload");
            helper.assertTrue(
                    runtime.generationColumnPinCount() > columnPinBaseline,
                    "Expected the pending generation to pin its column");

            runtime.onChunkUnload(chunk);

            helper.assertFalse(
                    runtime.hasPendingGeneratedAccess(sectionPos),
                    "Column unload must clear the pending access entry");
            helper.assertTrue(
                    runtime.queuedGeneratedAccessCount() == queuedBaseline,
                    "Column unload must not leave a completed exposure entry");
            helper.assertFalse(
                    runtime.generationScheduler().hasTask(sectionPos),
                    "Column unload must cancel the pending target task");
            helper.assertTrue(
                    runtime.generationScheduler().taskCount() == taskBaseline,
                    "Column unload must retire every task for the column");
            helper.assertTrue(
                    runtime.generationScheduler().dependencyCount() == dependencyBaseline,
                    "Column unload must clear dependency-index entries");
            helper.assertTrue(
                    runtime.generationColumnPinCount() == columnPinBaseline,
                    "Column unload must release every generation pin");
            helper.assertTrue(
                    runtime.generatedSectionMetrics().count() == windowBaseline,
                    "Column unload must not keep partial generated-window entries");
            helper.assertTrue(
                    runtime.generatedSectionWindow().status(target) == null,
                    "Column unload must not keep a partial target entry");
            helper.assertTrue(
                    runtime.generatedSectionLifecycleMetrics().trackedSections() == lifecycleBaseline,
                    "Column unload must not create a lifecycle entry");
            helper.assertFalse(
                    runtime.isGeneratedFeatureSection(sectionPos),
                    "Column unload must not record a generated FEATURES section");
            helper.assertFalse(
                    runtime.hasPendingSectionNetwork(sectionPos),
                    "Column unload must not queue network for a pending request");
            helper.assertTrue(
                    bus.pendingWriteCount(pendingSection) > 0,
                    "Column unload must keep pending deferred writes: their section applies them later");
            helper.assertTrue(
                    bus.retainedLateWriteCount(lateSection) > 0,
                    "Column unload must keep late deferred writes: their section applies them on load");
            helper.assertTrue(
                    bus.pendingWritesBySection().keySet().stream()
                            .anyMatch(pos -> SectionPosKey.chunkKey(pos) == chunkPos.toLong()),
                    "Column unload must keep the pending-write ledger entries (saved with the level)");
            helper.assertTrue(
                    bus.lateWritesBySection().keySet().stream()
                            .noneMatch(pos -> SectionPosKey.chunkKey(pos) == chunkPos.toLong()),
                    "Column unload must not leave late-write ledger entries for the column");
        } finally {
            sections[sectionIndex] = originalSection;
            bus.discardColumn(chunkPos, level.getMinSection(), level.getMaxSection());
            runtime.onChunkLoad(chunk);
            runtime.discardGeneratedSections(chunkPos);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }
        helper.succeed();
    }

    /** The level's saved copy of the write bus keeps a pending write across a save and a load (a restart). */
    @GameTest(template = "empty", timeoutTicks = 100, batch = "p3Lifecycle")
    public static void pendingWriteSurvivesSaveAndLoad(GameTestHelper helper) {
        var registries = helper.getLevel().registryAccess();
        BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
        SectionPos section = SectionPos.of(pos);
        net.minecraft.world.level.block.state.BlockState state = Blocks.OAK_LOG.defaultBlockState();
        var bus = new com.maxy.section.generation.VanillaSectionDeferredWriteBus();
        bus.publish(section, pos, state);

        com.maxy.section.PendingWriteData saver = com.maxy.section.PendingWriteData.FACTORY.constructor().get();
        saver.bind(bus);
        CompoundTag saved = saver.save(new CompoundTag(), registries);
        com.maxy.section.PendingWriteData loaded =
                com.maxy.section.PendingWriteData.FACTORY.deserializer().apply(saved, registries);
        var restored = new com.maxy.section.generation.VanillaSectionDeferredWriteBus();
        loaded.restoreInto(restored);

        helper.assertTrue(
                restored.pendingWriteCount(section) == 1,
                "Expected the pending write to survive save and load, got " + restored.pendingWriteCount(section));
        java.util.List<com.maxy.section.generation.VanillaSectionDeferredWriteBus.DeferredWrite> drained =
                restored.drain(section);
        helper.assertTrue(
                drained.size() == 1 && drained.get(0).pos().equals(pos) && drained.get(0).state().equals(state),
                "Expected the saved write's position and block state back after a load");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "p3Lifecycle")
    public static void chunkUnloadDuringLightPendingClearsLifecycleWindowAndLateWrites(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 13440);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        SectionGenerationScheduler scheduler = new SectionGenerationScheduler(
                featureOnlyPyramid(),
                run -> runtime.runScheduledGenerationStage(
                        run,
                        generator,
                        randomState,
                        VanillaSectionFinalStateFixtures.completeRegion(
                                chunkPos,
                                chunk.getMinSection(),
                                chunk.getMaxSection(),
                                sectionY)),
                runtime.generationPinListener());
        int pendingSectionY = sectionY - 2;
        int lateSectionY = sectionY - 3;
        SectionPos pendingSection = SectionPos.of(chunkPos.x, pendingSectionY, chunkPos.z);
        SectionPos lateSection = SectionPos.of(chunkPos.x, lateSectionY, chunkPos.z);
        BlockPos pendingWritePos = new BlockPos(
                chunkPos.getMinBlockX() + 1,
                SectionPos.sectionToBlockCoord(pendingSectionY) + 1,
                chunkPos.getMinBlockZ() + 1);
        BlockPos lateWritePos = new BlockPos(
                chunkPos.getMinBlockX() + 2,
                SectionPos.sectionToBlockCoord(lateSectionY) + 1,
                chunkPos.getMinBlockZ() + 2);
        var bus = runtime.deferredWriteBus();
        int windowBaseline = runtime.generatedSectionMetrics().count();
        int pinnedBaseline = runtime.generatedSectionMetrics().pinnedEntries();
        int lifecycleBaseline = runtime.generatedSectionLifecycleMetrics().trackedSections();
        boolean unloaded = false;

        try {
            CompletableFuture<SectionGenerationScheduler.RequestResult> request =
                    scheduler.request(sectionPos, SectionStatus.FEATURES);
            scheduler.drain();
            helper.assertTrue(
                    request.isDone() && !request.isCompletedExceptionally(),
                    "Expected the real runner to complete the FEATURES request");
            helper.assertTrue(
                    request.join().achievedStatus() == SectionStatus.FEATURES,
                    "Expected the real runner to achieve FEATURES, got "
                            + request.join().achievedStatus());
            helper.assertTrue(
                    runtime.hasGeneratedSection(target, SectionStatus.FEATURES),
                    "Expected the real runner to publish the generated FEATURES section");
            SectionAccessResult pending = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(
                    pending.status() == SectionAccessStatus.LIGHT_PENDING && !pending.isReady(),
                    "Expected generated FEATURES to wait at LIGHT, got " + pending.status());
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == GeneratedSectionLifecycle.Stage.LIGHT,
                    "Expected the generated lifecycle to be at LIGHT before unload");
            helper.assertFalse(
                    runtime.cancelGeneratedSection(sectionPos),
                    "A completed FEATURES request must not still own a scheduler task");
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == null,
                    "Cancelling before FULL must remove the pending lifecycle entry");
            helper.assertTrue(
                    runtime.hasGeneratedSection(target, SectionStatus.FEATURES),
                    "Cancelling exposure must keep the completed generated FEATURES terrain");
            SectionAccessResult restarted = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(
                    restarted.status() == SectionAccessStatus.LIGHT_PENDING && !restarted.isReady(),
                    "A later access must restart the exposure sequence, got " + restarted.status());
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == GeneratedSectionLifecycle.Stage.LIGHT,
                    "The restarted lifecycle must wait at LIGHT again");

            bus.publish(pendingSection, pendingWritePos, Blocks.STONE.defaultBlockState());
            bus.markCompleted(lateSection);
            bus.publish(lateSection, lateWritePos, Blocks.DIRT.defaultBlockState());
            helper.assertTrue(
                    bus.pendingWriteCount(pendingSection) == 1,
                    "Expected a pending deferred write before unload");
            helper.assertTrue(
                    bus.latePendingWriteCount(lateSection) == 1,
                    "Expected a late deferred write before unload");
            helper.assertFalse(
                    runtime.hasPendingSectionNetwork(sectionPos),
                    "LIGHT_PENDING must not queue network before unload");

            runtime.onChunkUnload(chunk);
            unloaded = true;

            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == null,
                    "Column unload must remove the LIGHT_PENDING lifecycle entry");
            helper.assertTrue(
                    runtime.generatedSectionLifecycleTrace(sectionPos).isEmpty(),
                    "Column unload must clear the post-FEATURES lifecycle trace");
            helper.assertFalse(
                    runtime.isGeneratedSectionFull(sectionPos),
                    "Column unload must not mark a LIGHT_PENDING section FULL");
            helper.assertTrue(
                    runtime.generatedSectionWindow().status(target) == null,
                    "Column unload must discard the LIGHT_PENDING generated-window entry");
            helper.assertTrue(
                    runtime.generatedSectionMetrics().count() == windowBaseline,
                    "Column unload must keep the generated window at its baseline size");
            helper.assertTrue(
                    runtime.generatedSectionMetrics().pinnedEntries() == pinnedBaseline,
                    "Column unload must not leave generated-window pins");
            helper.assertTrue(
                    runtime.generatedSectionLifecycleMetrics().trackedSections() == lifecycleBaseline,
                    "Column unload must remove the post-FEATURES lifecycle entry");
            helper.assertFalse(
                    runtime.isGeneratedFeatureSection(sectionPos),
                    "Column unload must clear the generated FEATURES record");
            helper.assertFalse(
                    runtime.hasPendingSectionNetwork(sectionPos),
                    "Column unload must not expose a LIGHT_PENDING section to the network");
            helper.assertTrue(
                    bus.pendingWriteCount(pendingSection) > 0,
                    "Column unload must keep pending deferred writes: their section applies them later");
            helper.assertTrue(
                    bus.retainedLateWriteCount(lateSection) > 0,
                    "Column unload must keep late deferred writes: their section applies them on load");
            helper.assertTrue(
                    runtime.getStore().get(sectionPos) == null
                            || runtime.getStore().get(sectionPos).getStatus()
                                    != SectionStatus.FULL,
                    "Column unload must not persist a LIGHT_PENDING section as FULL");
        } finally {
            scheduler.cancelAll();
            if (!unloaded) {
                runtime.onChunkUnload(chunk);
            }
            // Writes kept across the unload belong to this test only: the column's sections are removed.
            bus.discardColumn(chunkPos, level.getMinSection(), level.getMaxSection());
            runtime.onChunkLoad(chunk);
            runtime.discardGeneratedSections(chunkPos);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }
        helper.succeed();
    }

    private static void assertNoGeneratedSectionsAround(
            GameTestHelper helper,
            SectionRuntime runtime,
            ChunkPos center,
            int centerSectionY) {
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                for (int y = centerSectionY - 1; y <= centerSectionY + 1; y++) {
                    SectionPos pos = SectionPos.of(center.x + x, y, center.z + z);
                    helper.assertTrue(
                            runtime.generatedSectionWindow().status(pos) == null,
                            "Dependency cancellation left a generated entry at " + pos);
                }
            }
        }
    }

    private static void assertCancelledRealRunnerState(
            GameTestHelper helper,
            SectionRuntime runtime,
            SectionGenerationScheduler scheduler,
            long sectionPos,
            SectionPos target,
            int windowBaseline,
            int pinnedBaseline,
            int lifecycleBaseline,
            int columnPinBaseline,
            int cycle) {
        helper.assertTrue(
                scheduler.taskCount() == 0,
                "Cycle " + cycle + ": cancellation must retire every task");
        helper.assertTrue(
                scheduler.dependencyCount() == 0,
                "Cycle " + cycle + ": cancellation must clear the dependency index");
        helper.assertTrue(
                runtime.generationColumnPinCount() == columnPinBaseline,
                "Cycle " + cycle + ": cancellation must release every column pin");
        helper.assertTrue(
                runtime.generatedSectionMetrics().count() == windowBaseline,
                "Cycle " + cycle + ": cancellation must discard partial generated entries");
        helper.assertTrue(
                runtime.generatedSectionMetrics().pinnedEntries() == pinnedBaseline,
                "Cycle " + cycle + ": cancellation must release generated-window pins");
        helper.assertTrue(
                runtime.generatedSectionWindow().status(target) == null,
                "Cycle " + cycle + ": the target must not keep a partial generated entry");
        helper.assertTrue(
                runtime.generatedSectionLifecycleMetrics().trackedSections() == lifecycleBaseline,
                "Cycle " + cycle + ": cancellation must not leave a lifecycle entry");
        helper.assertTrue(
                runtime.generatedSectionStage(sectionPos) == null,
                "Cycle " + cycle + ": cancellation must not start the generated lifecycle");
        helper.assertFalse(
                runtime.isGeneratedFeatureSection(sectionPos),
                "Cycle " + cycle + ": cancellation must not record a generated FEATURES section");
        helper.assertFalse(
                runtime.isGeneratedSectionFull(sectionPos),
                "Cycle " + cycle + ": cancellation must never reach FULL");
        helper.assertFalse(
                runtime.hasPendingSectionNetwork(sectionPos),
                "Cycle " + cycle + ": cancellation must never queue network exposure");
    }

    private static int blockLightAt(
            ServerLevel level,
            SectionPos sectionPos,
            int x,
            int y,
            int z) {
        DataLayer layer = level.getLightEngine()
                .getLayerListener(LightLayer.BLOCK)
                .getDataLayerData(sectionPos);
        return layer == null ? 0 : layer.get(x, y, z);
    }

    private static SectionRuntime runtime(GameTestHelper helper) {
        SectionRuntime runtime = SectionRuntime.get(helper.getLevel());
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
        }
        return runtime;
    }

    private static SectionPyramid featureOnlyPyramid() {
        List<SectionDependency> none = List.of();
        return new SectionPyramid(List.of(new SectionStep(
                SectionStatus.FEATURES,
                none,
                none,
                SectionGenerationRadius.NONE,
                VanillaSectionGenerationTasks::features)));
    }

    private static LevelChunkSection syntheticSection(ServerLevel level) {
        return new LevelChunkSection(level.registryAccess().registryOrThrow(Registries.BIOME));
    }

    private static ChunkPos unloadedChunk(GameTestHelper helper, int offset) {
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        return new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + offset,
                SectionPos.blockToSectionCoord(origin.getZ()) + offset);
    }

    private static ChunkPos reserveTestChunk(ServerLevel level, BlockPos origin, int chunkOffset) {
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + chunkOffset,
                SectionPos.blockToSectionCoord(origin.getZ()) + chunkOffset);
        reserveChunk(level, chunkPos);
        return chunkPos;
    }

    private static void reserveChunk(ServerLevel level, ChunkPos chunkPos) {
        level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
        level.getChunk(chunkPos.x, chunkPos.z);
    }

    private static void releaseTestChunk(ServerLevel level, ChunkPos chunkPos) {
        level.getChunkSource().removeRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
    }

    private static ProtoChunk newColumn(ServerLevel level, ChunkPos chunkPos) {
        return new ProtoChunk(
                chunkPos,
                UpgradeData.EMPTY,
                LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight()),
                level.registryAccess().registryOrThrow(Registries.BIOME),
                null);
    }

    private static int terrainSection(
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            ProtoChunk column) {
        ChunkPos chunkPos = column.getPos();
        int surface = generator.getBaseHeight(
                chunkPos.getMiddleBlockX(),
                chunkPos.getMiddleBlockZ(),
                Heightmap.Types.WORLD_SURFACE_WG,
                column,
                randomState);
        int sectionY = SectionPos.blockToSectionCoord(surface - 1);
        return Math.max(column.getMinSection(), Math.min(column.getMaxSection() - 1, sectionY));
    }

    private static NoiseBasedChunkGenerator noiseGenerator(ServerLevel level) {
        var registries = level.registryAccess();
        Holder<NoiseGeneratorSettings> settings = registries
                .lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        Holder<MultiNoiseBiomeSourceParameterList> preset = registries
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

    private static Structure structure(ServerLevel level) {
        return level.registryAccess()
                .registryOrThrow(Registries.STRUCTURE)
                .getOrThrow(BuiltinStructures.DESERT_PYRAMID);
    }

    private static StructureStart structureStart(Structure structure, ChunkPos chunkPos, BoundingBox box) {
        return new StructureStart(
                structure,
                chunkPos,
                0,
                new PiecesContainer(List.of(new EmptyPiece(box))));
    }

    private static final class NoopPins implements SectionGenerationPinListener {
        @Override
        public void pinColumn(long chunkKey) {
        }

        @Override
        public void releaseColumn(long chunkKey) {
        }

        @Override
        public void pinSection(long sectionPos) {
        }

        @Override
        public void releaseSection(long sectionPos) {
        }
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
