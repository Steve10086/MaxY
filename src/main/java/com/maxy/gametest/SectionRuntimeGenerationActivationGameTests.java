package com.maxy.gametest;

import java.lang.reflect.Constructor;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionRuntime.SectionAccessResult;
import com.maxy.section.SectionRuntime.SectionAccessStatus;
import com.maxy.section.SectionStatus;
import com.maxy.section.VanillaSectionAccess;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionRuntimeGenerationActivationGameTests {
    private SectionRuntimeGenerationActivationGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "p3Lifecycle")
    public static void disabledFlagKeepsLevelChunkMaterializationWithoutGenerationRequest(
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

        helper.assertFalse(
                Config.SECTION_GENERATION_ENABLED.getDefault(),
                "P3 section generation must be opt-in by default");
        boolean previous = Config.SECTION_GENERATION_ENABLED.get();
        Config.SECTION_GENERATION_ENABLED.set(false);
        ChunkPos chunkPos = reserveTestChunk(level, helper.absolutePos(BlockPos.ZERO), 13200);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);

        try {
            SectionAccessResult access = runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);

            helper.assertTrue(
                    access.status() == SectionAccessStatus.READY && access.isReady(),
                    "The disabled flag must keep the existing LevelChunk materialization path, got "
                            + access.status());
            helper.assertTrue(
                    access.section() != null,
                    "The disabled flag must materialize the usable LevelChunk section");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "The disabled flag must keep the existing loaded-section state");
            helper.assertFalse(
                    runtime.hasPendingGeneratedAccess(sectionPos),
                    "The disabled flag must not request P3 generation for a usable section");
            helper.assertFalse(
                    runtime.generationScheduler().hasTask(sectionPos),
                    "The disabled flag must not schedule P3 generation for a usable section");
            helper.assertFalse(
                    runtime.isGeneratedFeatureSection(sectionPos),
                    "The disabled flag must not record P3-generated sections");
        } finally {
            Config.SECTION_GENERATION_ENABLED.set(previous);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "p3Lifecycle")
    public static void enabledFlagRequestsFeaturesOnceForExistingLevelChunkSection(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            helper.succeed();
            return;
        }

        boolean previous = Config.SECTION_GENERATION_ENABLED.get();
        Config.SECTION_GENERATION_ENABLED.set(true);
        ChunkPos chunkPos = reserveTestChunk(level, helper.absolutePos(BlockPos.ZERO), 13210);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);

        try {
            SectionAccessResult first = runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);
            SectionAccessResult second = runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);

            helper.assertTrue(
                    first.status() == SectionAccessStatus.GENERATION_REQUESTED && !first.isReady(),
                    "Enabled generation must request FEATURES for an existing usable section, got "
                            + first.status());
            helper.assertTrue(
                    second.status() == SectionAccessStatus.GENERATION_REQUESTED && !second.isReady(),
                    "Repeated access must keep the same pending generation request, got "
                            + second.status());
            helper.assertTrue(
                    runtime.hasPendingGeneratedAccess(sectionPos),
                    "Enabled generation must keep the FEATURES request pending");
            helper.assertTrue(
                    runtime.pendingGeneratedAccessCount(sectionPos) == 1,
                    "Enabled generation must request FEATURES exactly once, got "
                            + runtime.pendingGeneratedAccessCount(sectionPos));
            helper.assertTrue(
                    runtime.generationScheduler().hasTask(sectionPos),
                    "Enabled generation must schedule the target section");
            helper.assertFalse(
                    runtime.hasGeneratedSection(SectionPos.of(sectionPos), SectionStatus.FEATURES),
                    "A pending request must not expose a generated FEATURES section");
        } finally {
            runtime.cancelGeneratedSection(sectionPos);
            Config.SECTION_GENERATION_ENABLED.set(previous);
            releaseTestChunk(level, chunkPos);
        }

        helper.assertFalse(
                runtime.hasPendingGeneratedAccess(sectionPos),
                "Cancelling the request must clear the pending access entry");
        helper.assertFalse(
                runtime.generationScheduler().hasTask(sectionPos),
                "Cancelling the request must retire the scheduled task");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600, batch = "p3Lifecycle")
    public static void generatedFeatureRecordSurvivesWindowEvictionWithoutDuplicateRequest(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            helper.succeed();
            return;
        }

        boolean previous = Config.SECTION_GENERATION_ENABLED.get();
        Config.SECTION_GENERATION_ENABLED.set(true);
        ChunkPos chunkPos = reserveTestChunk(level, helper.absolutePos(BlockPos.ZERO), 13220);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        BlockPos markerPos = new BlockPos(
                chunkPos.getMinBlockX() + 1,
                SectionPos.sectionToBlockCoord(sectionY) + 2,
                chunkPos.getMinBlockZ() + 3);
        LevelChunkSection features = syntheticSection(level);
        features.setBlockState(1, 2, 3, Blocks.GOLD_BLOCK.defaultBlockState());

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            helper.assertTrue(
                    runtime.publishGeneratedSection(target, features, SectionStatus.FEATURES),
                    "Expected the generated FEATURES section to be published");
            helper.assertTrue(
                    runtime.isGeneratedFeatureSection(sectionPos),
                    "Publishing generated FEATURES must record the section");

            SectionAccessResult materialized = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(
                    materialized.status() == SectionAccessStatus.LIGHT_PENDING
                            && !materialized.isReady()
                            && materialized.section() == features,
                    "The generated FEATURES record must materialize data while light is pending, got "
                            + materialized.status());
            helper.assertTrue(
                    level.getBlockState(markerPos).is(Blocks.GOLD_BLOCK),
                    "The generated FEATURES section must replace the LevelChunk section");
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
                SectionAccessResult ready = runtime.ensureSectionAccess(
                        sectionPos,
                        FullSectionStatus.FULL);
                helper.assertTrue(
                        ready.isReady() && ready.section() == features,
                        "The generated FEATURES record must materialize through the existing access path");

                helper.assertTrue(
                        runtime.discardGeneratedSections(chunkPos) == 1,
                        "Expected the generated window entry to be evicted");
                helper.assertFalse(
                        runtime.hasGeneratedSection(target, SectionStatus.FEATURES),
                        "The generated window entry must be gone after eviction");
                helper.assertTrue(
                        runtime.isGeneratedFeatureSection(sectionPos),
                        "The generated-section record must survive window eviction");

                SectionAccessResult afterEviction = runtime.ensureSectionAccess(
                        sectionPos,
                        FullSectionStatus.FULL);
                helper.assertTrue(
                        afterEviction.isReady(),
                        "An evicted generated FEATURES section must still materialize from the tracked record");
                helper.assertTrue(
                        afterEviction.section() == features,
                        "Eviction must not discard the materialized generated section");
                helper.assertFalse(
                        runtime.hasPendingGeneratedAccess(sectionPos),
                        "Eviction must not create a duplicate generation request");
                helper.assertFalse(
                        runtime.generationScheduler().hasTask(sectionPos),
                        "Eviction must not schedule a duplicate generation task");
                helper.assertTrue(
                        runtime.getStore().get(sectionPos).getAccess() instanceof VanillaSectionAccess access
                                && access.getSection() == features,
                        "The tracked generated section must remain attached as materialized access");
            } finally {
                runtime.discardGeneratedSections(chunkPos);
                level.setBlock(markerPos, Blocks.AIR.defaultBlockState(), 3);
                runtime.getStore().delete(sectionPos);
                Config.SECTION_GENERATION_ENABLED.set(previous);
                releaseTestChunk(level, chunkPos);
            }
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "p3Lifecycle")
    public static void unloadAndCloseClearGeneratedFeatureTracking(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper.absolutePos(BlockPos.ZERO), 13230);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        LevelChunkSection features = syntheticSection(level);

        try {
            helper.assertTrue(
                    runtime.publishGeneratedSection(
                            SectionPos.of(sectionPos),
                            features,
                            SectionStatus.FEATURES),
                    "Expected the generated FEATURES section to be published");
            helper.assertTrue(
                    runtime.isGeneratedFeatureSection(sectionPos),
                    "Publishing generated FEATURES must record the section");

            runtime.onChunkUnload(chunk);

            helper.assertFalse(
                    runtime.isGeneratedFeatureSection(sectionPos),
                    "Column unload must clear the generated-section record");
        } finally {
            runtime.onChunkLoad(chunk);
            releaseTestChunk(level, chunkPos);
        }

        SectionRuntime detached = detachedRuntime(level);
        long detachedSection = SectionPos.asLong(chunkPos.x + 4, 0, chunkPos.z + 4);
        try {
            helper.assertTrue(
                    detached.publishGeneratedSection(
                            SectionPos.of(detachedSection),
                            syntheticSection(level),
                            SectionStatus.FEATURES),
                    "Expected the detached runtime to publish generated FEATURES");
            helper.assertTrue(
                    detached.isGeneratedFeatureSection(detachedSection),
                    "The detached runtime must record its generated section");

            detached.close();

            helper.assertFalse(
                    detached.isGeneratedFeatureSection(detachedSection),
                    "Level close must clear generated-section tracking");
            helper.assertTrue(
                    detached.generatedFeatureSectionCount() == 0,
                    "Level close must clear every generated-section record");
        } finally {
            detached.close();
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200, batch = "p3Lifecycle")
    public static void missingSectionStillRequestsFeaturesWithoutLoadingColumn(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = runtime(helper);
        if (runtime == null) {
            return;
        }

        boolean previous = Config.SECTION_GENERATION_ENABLED.get();
        Config.SECTION_GENERATION_ENABLED.set(false);
        ChunkPos chunkPos = unloadedChunk(helper, 13240);
        long sectionPos = SectionPos.asLong(chunkPos.x, 4, chunkPos.z);

        try {
            SectionAccessResult access = runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);

            helper.assertTrue(
                    access.status() == SectionAccessStatus.GENERATION_REQUESTED && !access.isReady(),
                    "A missing section must request FEATURES even without the activation flag, got "
                            + access.status());
            helper.assertTrue(
                    runtime.hasPendingGeneratedAccess(sectionPos),
                    "A missing section must keep the FEATURES request pending");
            helper.assertTrue(
                    runtime.pendingGeneratedAccessCount(sectionPos) == 1,
                    "A missing section must request FEATURES exactly once");
            helper.assertTrue(
                    runtime.generationScheduler().hasTask(sectionPos),
                    "A missing section must schedule FEATURES generation");
            helper.assertTrue(
                    level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z) == null,
                    "Missing-section access must not force-load the column");
            helper.assertTrue(
                    runtime.getColumnStore(chunkPos.toLong()) == null,
                    "Missing-section access must not create a ColumnStore");
        } finally {
            runtime.cancelGeneratedSection(sectionPos);
            Config.SECTION_GENERATION_ENABLED.set(previous);
        }

        helper.assertFalse(
                runtime.hasPendingGeneratedAccess(sectionPos),
                "Cancelling the missing-section request must clear the pending entry");
        helper.assertFalse(
                runtime.generationScheduler().hasTask(sectionPos),
                "Cancelling the missing-section request must retire the task");
        helper.succeed();
    }

    private static SectionRuntime runtime(GameTestHelper helper) {
        SectionRuntime runtime = SectionRuntime.get(helper.getLevel());
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
        }
        return runtime;
    }

    private static SectionRuntime detachedRuntime(ServerLevel level) {
        try {
            Constructor<SectionRuntime> constructor =
                    SectionRuntime.class.getDeclaredConstructor(ServerLevel.class);
            constructor.setAccessible(true);
            return constructor.newInstance(level);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Failed to create a detached SectionRuntime", exception);
        }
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
        level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
        level.getChunk(chunkPos.x, chunkPos.z);
        return chunkPos;
    }

    private static void releaseTestChunk(ServerLevel level, ChunkPos chunkPos) {
        level.getChunkSource().removeRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
    }
}
