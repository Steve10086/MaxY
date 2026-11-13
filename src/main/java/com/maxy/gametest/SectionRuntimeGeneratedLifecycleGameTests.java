package com.maxy.gametest;

import java.lang.reflect.Constructor;
import java.util.List;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.debug.SectionNetworkProbe;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.GeneratedSectionLifecycle;
import com.maxy.section.SectionHolder;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionRuntime.SectionAccessResult;
import com.maxy.section.SectionRuntime.SectionAccessStatus;
import com.maxy.section.SectionStatus;
import com.maxy.section.VanillaSectionAccess;
import com.maxy.section.store.SectionData;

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
public final class SectionRuntimeGeneratedLifecycleGameTests {
    private SectionRuntimeGeneratedLifecycleGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 600, batch = "p3Lifecycle")
    public static void generatedFeaturesProgressInOrderAndGateReadinessAndNetwork(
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

        ChunkPos chunkPos = reserveTestChunk(level, helper.absolutePos(BlockPos.ZERO), 13300);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        LevelChunkSection features = syntheticSection(level);
        features.setBlockState(1, 2, 3, Blocks.GLOWSTONE.defaultBlockState());
        boolean networkEnabled = Config.SECTION_NETWORK_SYNC_ENABLED.get();

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            SectionNetworkProbe.reset();
            SectionNetworkProbe.enabled = networkEnabled;
            helper.assertTrue(
                    runtime.publishGeneratedSection(target, features, SectionStatus.FEATURES),
                    "Expected the generated FEATURES section to be published");
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == GeneratedSectionLifecycle.Stage.FEATURES,
                    "A published generated FEATURES section must start at FEATURES, got "
                            + runtime.generatedSectionStage(sectionPos));
            helper.assertFalse(
                    runtime.isGeneratedSectionFull(sectionPos),
                    "A newly published generated FEATURES section must not be FULL");
            helper.assertFalse(
                    runtime.hasPendingSectionNetwork(sectionPos),
                    "Publishing FEATURES must not queue network before the lifecycle stages");
            if (networkEnabled) {
                helper.assertFalse(
                        SectionNetworkProbe.captures().stream()
                                .anyMatch(capture -> capture.chunkKey() == chunkPos.toLong()),
                        "Network must not be sent before the generated lifecycle reaches FULL");
            }

            SectionAccessResult pending = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(
                    pending.status() == SectionAccessStatus.LIGHT_PENDING && !pending.isReady(),
                    "Pending light must return data without READY, got " + pending.status());
            helper.assertTrue(
                    pending.data() != null,
                    "Pending light access may return the materialized section data");
            helper.assertTrue(
                    pending.data().getStatus() == SectionStatus.LIGHT,
                    "Pending light data must stay below FULL, got " + pending.data().getStatus());
            helper.assertTrue(
                    pending.section() == features,
                    "Pending light access may return the generated section data");
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == GeneratedSectionLifecycle.Stage.LIGHT,
                    "The lifecycle must wait at LIGHT after initialization, got "
                            + runtime.generatedSectionStage(sectionPos));
            helper.assertTrue(
                    runtime.generatedSectionLightWaitCount() >= 1,
                    "Expected at least one generated section waiting for light");
            helper.assertTrue(
                    runtime.generatedSectionFullCount() == 0,
                    "No generated section may be FULL while light is pending");
            helper.assertFalse(
                    runtime.hasPendingSectionNetwork(sectionPos),
                    "Network must not be queued before LIGHT is ready");

            SectionHolder holder = runtime.getSectionHolder(sectionPos);
            helper.assertTrue(
                    holder != null && holder.getPersistedStatus() == SectionStatus.LIGHT,
                    "The holder must stay below FULL while light is pending, got "
                            + (holder == null ? null : holder.getPersistedStatus()));
        });
        sequence.thenWaitUntil(() -> {
            runtime.ensureSectionAccess(sectionPos, FullSectionStatus.FULL);
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == GeneratedSectionLifecycle.Stage.FULL,
                    "Waiting for generated lifecycle FULL, stage="
                            + runtime.generatedSectionStage(sectionPos)
                            + " lightWait=" + runtime.generatedSectionLightWaitCount());
        });
        sequence.thenExecute(() -> helper.assertTrue(
                !networkEnabled
                        || runtime.hasPendingSectionNetwork(sectionPos)
                        || SectionNetworkProbe.captures().stream()
                                .anyMatch(capture -> capture.chunkKey() == chunkPos.toLong()),
                "FULL must either queue or send the section network update"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                !networkEnabled
                        || SectionNetworkProbe.captures().stream()
                                .anyMatch(capture -> capture.chunkKey() == chunkPos.toLong()),
                "Waiting for the FULL generated section's network update; pending="
                        + runtime.hasPendingSectionNetwork(sectionPos)
                        + " pendingCount=" + runtime.pendingSectionNetworkCount()));
        sequence.thenExecute(() -> {
            try {
                helper.assertTrue(
                        runtime.generatedSectionLifecycleTrace(sectionPos).equals(List.of(
                                GeneratedSectionLifecycle.Stage.FEATURES,
                                GeneratedSectionLifecycle.Stage.INITIALIZE_LIGHT,
                                GeneratedSectionLifecycle.Stage.LIGHT,
                                GeneratedSectionLifecycle.Stage.SPAWN,
                                GeneratedSectionLifecycle.Stage.FULL)),
                        "Unexpected generated lifecycle order: "
                                + runtime.generatedSectionLifecycleTrace(sectionPos));
                helper.assertTrue(
                        runtime.generatedSectionLightWaitCount() == 0,
                        "A FULL generated section must not still be waiting for light");
                helper.assertTrue(
                        runtime.generatedSectionFullCount() >= 1,
                        "Expected the generated section to be counted as FULL");

                SectionData data = runtime.getStore().get(sectionPos);
                helper.assertTrue(
                        data != null && data.getStatus() == SectionStatus.FULL,
                        "FULL must mark SectionData FULL");
                helper.assertTrue(
                        data.getAccess() instanceof VanillaSectionAccess access
                                && access.getSection() == features,
                        "FULL must attach the generated section as materialized access");

                SectionHolder holder = runtime.getSectionHolder(sectionPos);
                helper.assertTrue(
                        holder != null && holder.getPersistedStatus() == SectionStatus.FULL,
                        "FULL must mark the holder persisted status FULL");

                SectionAccessResult ready = runtime.ensureSectionAccess(
                        sectionPos,
                        FullSectionStatus.FULL);
                helper.assertTrue(
                        ready.status() == SectionAccessStatus.READY && ready.isReady(),
                        "A FULL generated section must be READY, got " + ready.status());
                helper.assertTrue(
                        ready.section() == features,
                        "READY access must expose the generated FEATURES section");

                if (networkEnabled) {
                    boolean captured = SectionNetworkProbe.captures().stream()
                            .anyMatch(capture -> capture.chunkKey() == chunkPos.toLong());
                    helper.assertTrue(
                            captured,
                            "Network must be sent only after the generated lifecycle reaches FULL");
                }
            } finally {
                SectionNetworkProbe.enabled = false;
                SectionNetworkProbe.reset();
                runtime.discardGeneratedSections(chunkPos);
                runtime.getStore().delete(sectionPos);
                releaseTestChunk(level, chunkPos);
            }
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "p3Lifecycle")
    public static void normalLevelChunkMaterializationKeepsImmediateFullPath(GameTestHelper helper) {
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

        boolean previousGeneration = Config.SECTION_GENERATION_ENABLED.get();
        Config.SECTION_GENERATION_ENABLED.set(false);
        ChunkPos chunkPos = reserveTestChunk(level, helper.absolutePos(BlockPos.ZERO), 13310);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos markerPos = new BlockPos(
                chunkPos.getMinBlockX() + 2,
                SectionPos.sectionToBlockCoord(sectionY) + 3,
                chunkPos.getMinBlockZ() + 4);

        try {
            level.setBlock(markerPos, Blocks.STONE.defaultBlockState(), 3);
            SectionAccessResult access = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(
                    access.status() == SectionAccessStatus.READY && access.isReady(),
                    "Normal LevelChunk materialization must stay immediately READY, got "
                            + access.status());
            helper.assertTrue(
                    access.section() != null && access.section().getBlockState(2, 3, 4).is(Blocks.STONE),
                    "Normal materialization must expose the LevelChunk section");
            helper.assertTrue(
                    runtime.getStore().get(sectionPos).getStatus() == SectionStatus.FULL,
                    "Normal materialization must keep SectionData FULL");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Normal materialization must keep the existing loaded-section state");
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == null,
                    "Normal LevelChunk materialization must not enter the generated lifecycle");
            helper.assertFalse(
                    runtime.isGeneratedSectionFull(sectionPos),
                    "Normal LevelChunk materialization must not mark generated lifecycle FULL");
        } finally {
            Config.SECTION_GENERATION_ENABLED.set(previousGeneration);
            runtime.getStore().delete(sectionPos);
            level.setBlock(markerPos, Blocks.AIR.defaultBlockState(), 3);
            releaseTestChunk(level, chunkPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "p3Lifecycle")
    public static void columnUnloadResetsGeneratedLifecycleState(GameTestHelper helper) {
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

        ChunkPos chunkPos = reserveTestChunk(level, helper.absolutePos(BlockPos.ZERO), 13320);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos target = SectionPos.of(sectionPos);
        LevelChunkSection features = syntheticSection(level);
        features.setBlockState(1, 2, 3, Blocks.GOLD_BLOCK.defaultBlockState());

        try {
            helper.assertTrue(
                    runtime.publishGeneratedSection(target, features, SectionStatus.FEATURES),
                    "Expected the generated FEATURES section to be published");
            SectionAccessResult pending = runtime.ensureSectionAccess(
                    sectionPos,
                    FullSectionStatus.FULL);
            helper.assertTrue(
                    pending.status() == SectionAccessStatus.LIGHT_PENDING,
                    "Expected the generated lifecycle to be pending before unload, got "
                            + pending.status());
            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == GeneratedSectionLifecycle.Stage.LIGHT,
                    "Expected the generated lifecycle to be at LIGHT before unload");

            runtime.onChunkUnload(chunk);

            helper.assertTrue(
                    runtime.generatedSectionStage(sectionPos) == null,
                    "Column unload must remove the generated lifecycle entry");
            helper.assertTrue(
                    runtime.generatedSectionLifecycleTrace(sectionPos).isEmpty(),
                    "Column unload must clear the generated lifecycle trace");
            helper.assertFalse(
                    runtime.isGeneratedSectionFull(sectionPos),
                    "Column unload must clear the generated FULL stage");
        } finally {
            runtime.onChunkLoad(chunk);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200, batch = "p3Lifecycle")
    public static void levelCloseResetsGeneratedLifecycleMetrics(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime detached = detachedRuntime(level);
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(helper.absolutePos(BlockPos.ZERO).getX()) + 4,
                SectionPos.blockToSectionCoord(helper.absolutePos(BlockPos.ZERO).getZ()) + 4);
        long sectionPos = SectionPos.asLong(chunkPos.x, 4, chunkPos.z);

        try {
            helper.assertTrue(
                    detached.publishGeneratedSection(
                            SectionPos.of(sectionPos),
                            syntheticSection(level),
                            SectionStatus.FEATURES),
                    "Expected the detached runtime to publish generated FEATURES");
            helper.assertTrue(
                    detached.generatedSectionStage(sectionPos) == GeneratedSectionLifecycle.Stage.FEATURES,
                    "Expected the detached runtime to track the generated lifecycle");
            helper.assertTrue(
                    detached.generatedSectionLifecycleMetrics().trackedSections() == 1,
                    "Expected one tracked generated lifecycle entry");

            detached.close();

            helper.assertTrue(
                    detached.generatedSectionStage(sectionPos) == null,
                    "Level close must clear the generated lifecycle entry");
            helper.assertTrue(
                    detached.generatedSectionLifecycleMetrics().trackedSections() == 0
                            && detached.generatedSectionLifecycleMetrics().fullSections() == 0
                            && detached.generatedSectionLifecycleMetrics().lightWaitingSections() == 0,
                    "Level close must clear generated lifecycle metrics");
        } finally {
            detached.close();
        }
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
