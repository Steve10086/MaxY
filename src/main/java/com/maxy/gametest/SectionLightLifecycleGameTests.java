package com.maxy.gametest;

import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.SectionLightEngineAccess;
import com.maxy.section.SectionRuntime;
import com.maxy.section.VanillaSectionLightAdapter;
import com.maxy.section.store.SectionData;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionLightLifecycleGameTests {
    private SectionLightLifecycleGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 700)
    public static void sourceSectionUnloadStopsLightingActiveNeighbor(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 5000);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sourceSectionY = chunk.getMaxSection() - 17;
        int neighborSectionY = sourceSectionY + 1;
        long sourcePos = SectionPos.asLong(chunkPos.x, sourceSectionY, chunkPos.z);
        long neighborPos = SectionPos.asLong(chunkPos.x, neighborSectionY, chunkPos.z);
        BlockPos glowPos = new BlockPos(
                chunkPos.getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sourceSectionY) + 15,
                chunkPos.getMinBlockZ() + 8);
        BlockPos samplePos = glowPos.above(2);
        UUID sourceViewId = UUID.randomUUID();
        UUID neighborViewId = UUID.randomUUID();

        level.setBlock(glowPos, Blocks.GLOWSTONE.defaultBlockState(), 3);
        runtime.updateView(sourceViewId, sourcePos, 0);
        runtime.updateView(neighborViewId, neighborPos, 0);
        runtime.tick();

        helper.assertTrue(runtime.isActive(sourcePos), "Expected the source section to be active");
        helper.assertTrue(runtime.isActive(neighborPos), "Expected the neighbor section to be active");

        Runnable cleanup = () -> {
            runtime.removeView(sourceViewId);
            runtime.removeView(neighborViewId);
            runtime.tick();
            level.setBlock(glowPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sourcePos);
            releaseTestChunk(level, chunkPos);
        };

        GameTestSequence sequence = helper.startSequence();
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, samplePos) > 0,
                "Waiting for glowstone light in the neighbor section"));
        sequence.thenExecute(() -> {
            helper.assertTrue(
                    sectionLight(level, neighborPos, samplePos) > 0,
                    "Expected glowstone light in the neighbor section's block light layer");
            helper.assertTrue(
                    level.getRawBrightness(samplePos, 0) > 0,
                    "Expected glowstone to raise raw brightness in the neighbor section");
            runtime.removeView(sourceViewId);
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                isDematerialized(runtime, sourcePos),
                "A source section must dematerialize when its own view is removed, even if a neighbor view remains"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, samplePos) == 0
                        && sectionLight(level, neighborPos, samplePos) == 0,
                "Expected the released source section to stop lighting the active neighbor"));
        sequence.thenExecute(() -> {
            helper.assertTrue(runtime.isActive(neighborPos), "Expected the neighbor section to stay active");
            runtime.removeView(neighborViewId);
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                isDematerialized(runtime, sourcePos),
                "Waiting for the source section to dematerialize after all views are removed"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, samplePos) == 0
                        && sectionLight(level, neighborPos, samplePos) == 0,
                "Expected the unloaded source section to stop lighting the neighbor"));
        sequence.thenExecute(() -> {
            assertSectionDisabled(helper, level, sourcePos);
            assertBoundaryDark(helper, level, neighborPos, 0);
            runtime.updateView(sourceViewId, sourcePos, 0);
            runtime.updateView(neighborViewId, neighborPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, samplePos) > 0,
                "Waiting for glowstone light after rematerializing the source section"));
        sequence.thenExecute(() -> {
            helper.assertTrue(runtime.isActive(sourcePos), "Expected the source section to be active again");
            helper.assertTrue(
                    sectionLight(level, neighborPos, samplePos) > 0,
                    "Expected the restored source section to light the active neighbor again");
            runtime.removeView(sourceViewId);
            runtime.removeView(neighborViewId);
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                isDematerialized(runtime, sourcePos),
                "Waiting for the source section to dematerialize again"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, samplePos) == 0
                        && sectionLight(level, neighborPos, samplePos) == 0,
                "Expected no stale light after unloading the rematerialized source section"));
        sequence.thenExecute(() -> {
            assertSectionDisabled(helper, level, sourcePos);
            cleanup.run();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void lateralSourceSectionUnloadStopsLightingActiveNeighbor(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 5100);
        ChunkPos neighborChunkPos = new ChunkPos(chunkPos.x + 1, chunkPos.z);
        level.getChunkSource().addRegionTicket(TicketType.START, neighborChunkPos, 0, Unit.INSTANCE);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        level.getChunk(neighborChunkPos.x, neighborChunkPos.z);
        int sectionY = chunk.getMaxSection() - 17;
        int sourceSectionX = chunkPos.x;
        int neighborSectionX = chunkPos.x + 1;
        long sourcePos = SectionPos.asLong(sourceSectionX, sectionY, chunkPos.z);
        long neighborPos = SectionPos.asLong(neighborSectionX, sectionY, chunkPos.z);
        BlockPos glowPos = new BlockPos(
                SectionPos.sectionToBlockCoord(sourceSectionX) + 15,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunkPos.getMinBlockZ() + 8);
        BlockPos samplePos = glowPos.east(2);
        UUID sourceViewId = UUID.randomUUID();
        UUID neighborViewId = UUID.randomUUID();

        level.setBlock(glowPos, Blocks.GLOWSTONE.defaultBlockState(), 3);
        runtime.updateView(sourceViewId, sourcePos, 0);
        runtime.updateView(neighborViewId, neighborPos, 0);
        runtime.tick();

        helper.assertTrue(runtime.isActive(sourcePos), "Expected the lateral source section to be active");
        helper.assertTrue(runtime.isActive(neighborPos), "Expected the lateral neighbor section to be active");

        Runnable cleanup = () -> {
            runtime.removeView(sourceViewId);
            runtime.removeView(neighborViewId);
            runtime.tick();
            level.setBlock(glowPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sourcePos);
            releaseTestChunk(level, chunkPos);
            releaseTestChunk(level, neighborChunkPos);
        };

        GameTestSequence sequence = helper.startSequence();
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, samplePos) > 0,
                "Waiting for lateral glowstone light in the neighbor section"));
        sequence.thenExecute(() -> {
            helper.assertTrue(
                    sectionLight(level, neighborPos, samplePos) > 0,
                    "Expected lateral glowstone light in the neighbor section's block light layer");
            runtime.removeView(sourceViewId);
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                isDematerialized(runtime, sourcePos),
                "A lateral source must dematerialize when its own view is removed, even if a neighbor view remains"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, samplePos) == 0
                        && sectionLight(level, neighborPos, samplePos) == 0,
                "Expected the released lateral source to stop lighting the active neighbor"));
        sequence.thenExecute(() -> {
            helper.assertTrue(runtime.isActive(neighborPos), "Expected the lateral neighbor to stay active");
            runtime.removeView(neighborViewId);
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                isDematerialized(runtime, sourcePos),
                "Waiting for the lateral source section to dematerialize after all views are removed"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, samplePos) == 0
                        && sectionLight(level, neighborPos, samplePos) == 0,
                "Expected the unloaded lateral source section to stop lighting the neighbor"));
        sequence.thenExecute(() -> {
            assertSectionDisabled(helper, level, sourcePos);
            assertBoundaryDark(helper, level, neighborPos, 0);
            cleanup.run();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 500)
    public static void injectedBlockLightLayerClearsWithoutBlockSource(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 5200);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 17;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        SectionPos section = SectionPos.of(sectionPos);
        BlockPos anchorPos = new BlockPos(
                section.minBlockX() + 8,
                section.minBlockY() + 8,
                section.minBlockZ() + 8);
        BlockPos litPos = new BlockPos(
                section.minBlockX() + 8,
                section.minBlockY() + 15,
                section.minBlockZ() + 8);
        UUID viewId = UUID.randomUUID();

        level.setBlock(anchorPos, Blocks.STONE.defaultBlockState(), 3);

        Runnable cleanup = () -> {
            runtime.removeView(viewId);
            runtime.tick();
            level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        };

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.updateView(viewId, sectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(sectionPos),
                "Waiting for the injected-light section to materialize"));
        sequence.thenExecute(() -> {
            DataLayer injected = new DataLayer();
            injected.set(8, 15, 8, 15);
            level.getLightEngine().queueSectionData(LightLayer.BLOCK, section, injected);
            level.getLightEngine().updateSectionStatus(section, false);
            ((ThreadedLevelLightEngine) level.getLightEngine()).tryScheduleUpdate();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, litPos) == 15,
                "Waiting for the injected block light DataLayer"));
        sequence.thenExecute(() -> {
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the section to stay materialized while the injected DataLayer is live");
            runtime.removeView(viewId);
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                isDematerialized(runtime, sectionPos),
                "Waiting for the injected-light section to dematerialize"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockBrightness(level, litPos) == 0 && blockLightLayer(level, sectionPos) == null,
                "Expected the injected DataLayer to be removed after unload"));
        sequence.thenExecute(() -> {
            assertSectionDisabled(helper, level, sectionPos);
            ((SectionLightEngineAccess) (Object) level.getLightEngine()).maxy$enableSection(section);
            ((ThreadedLevelLightEngine) level.getLightEngine()).tryScheduleUpdate();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockLightLayer(level, sectionPos) != null,
                "Waiting for the disabled section's light storage to be re-enabled"));
        sequence.thenExecute(() -> {
            ((SectionLightEngineAccess) (Object) level.getLightEngine()).maxy$disableSection(section);
            ((ThreadedLevelLightEngine) level.getLightEngine()).tryScheduleUpdate();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                blockLightLayer(level, sectionPos) == null,
                "Waiting for the re-enabled section to be disabled again"));
        sequence.thenExecute(() -> {
            assertSectionDisabled(helper, level, sectionPos);
            cleanup.run();
            helper.succeed();
        });
    }

    /** A status still queued when its section unloads (a busy light thread) must not outlive the unload. */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void queuedStatusDoesNotOutliveSectionUnload(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ChunkPos chunkPos = reserveTestChunk(level, helper.absolutePos(BlockPos.ZERO), 5300);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        long sectionPos = SectionPos.asLong(chunkPos.x, chunk.getMaxSection() - 17, chunkPos.z);

        level.getLightEngine().updateSectionStatus(SectionPos.of(sectionPos), false);
        new VanillaSectionLightAdapter(level).onSectionUnloaded(sectionPos, chunk);

        helper.startSequence().thenIdle(20).thenExecute(() -> {
            assertSectionDisabled(helper, level, sectionPos);
            releaseTestChunk(level, chunkPos);
        }).thenSucceed();
    }

    private static void assertSectionDisabled(GameTestHelper helper, ServerLevel level, long sectionPos) {
        DataLayer left = blockLightLayer(level, sectionPos);
        if (left != null) {
            // The failure is intermittent: say what was left behind.
            int lit = 0;
            for (int i = 0; i < 4096; i++) {
                lit += left.get(i & 15, i >> 8, i >> 4 & 15) > 0 ? 1 : 0;
            }
            helper.fail("Expected the disabled section's block light DataLayer to be removed; type="
                    + level.getLightEngine().getDebugSectionType(LightLayer.BLOCK, SectionPos.of(sectionPos))
                    + " litCells=" + lit + " pendingLightWork="
                    + ((SectionLightEngineAccess) (Object) level.getLightEngine()).maxy$hasPendingWork());
        }
        LayerLightSectionStorage.SectionType type =
                level.getLightEngine().getDebugSectionType(LightLayer.BLOCK, SectionPos.of(sectionPos));
        helper.assertTrue(
                type != LayerLightSectionStorage.SectionType.LIGHT_AND_DATA,
                "Expected the disabled section to have no block light data state, got " + type);
    }

    private static boolean isDematerialized(SectionRuntime runtime, long sectionPos) {
        SectionData data = runtime.getStore().load(sectionPos);
        return data != null && data.getAccess() == null && !runtime.isSectionLoaded(sectionPos);
    }

    private static void assertBoundaryDark(GameTestHelper helper, ServerLevel level, long sectionPos, int localY) {
        DataLayer layer = blockLightLayer(level, sectionPos);
        if (layer == null) {
            return;
        }

        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int light = layer.get(x, localY, z);
                helper.assertTrue(
                        light == 0,
                        "Expected no block light at the neighbor boundary (" + x + ", " + localY + ", " + z
                                + "), got " + light);
            }
        }
    }

    private static int blockBrightness(ServerLevel level, BlockPos pos) {
        return level.getBrightness(LightLayer.BLOCK, pos);
    }

    private static int sectionLight(ServerLevel level, long sectionPos, BlockPos pos) {
        DataLayer layer = blockLightLayer(level, sectionPos);
        return layer == null
                ? 0
                : layer.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
    }

    private static DataLayer blockLightLayer(ServerLevel level, long sectionPos) {
        return level.getLightEngine().getLayerListener(LightLayer.BLOCK).getDataLayerData(SectionPos.of(sectionPos));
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
