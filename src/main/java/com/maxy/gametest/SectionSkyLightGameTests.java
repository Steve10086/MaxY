package com.maxy.gametest;

import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionSkyLightSources;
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
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionSkyLightGameTests {
    private SectionSkyLightGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "skyLight")
    public static void openColumnSky(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5300);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 4;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos samplePos = blockPos(chunkPos, sectionY, 8, 8, 8);
        BlockPos abovePos = samplePos.above(16);
        UUID viewId = UUID.randomUUID();

        Runnable cleanup = () -> {
            runtime.removeView(viewId);
            runtime.tick();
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
                "Waiting for the open sky section to load"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, samplePos) == 15 && skyBrightness(level, abovePos) == 15,
                "Expected open-column sky 15 in the loaded section and the section above, got "
                        + skyBrightness(level, samplePos) + "/" + skyBrightness(level, abovePos)));
        sequence.thenExecute(() -> {
            SectionSkyLightSources sources = skySource(chunk);
            helper.assertTrue(
                    sources.getLowestSourceY(8, 8) < samplePos.getY(),
                    "Expected an open loaded column source below the sample");
            helper.assertTrue(
                    sources.getHighestLoadedSectionY() >= sectionY,
                    "Expected the loaded section to be tracked in the shadow column");
            cleanup.run();
            helper.succeed();
        });
    }

    /**
     * Unloaded sections stand in with their default sky light (0 below y 64, full from 64 up): a
     * loaded section under unloaded sections below y 64 is dark even in an open column, and gets
     * full sky light once the loaded range reaches y 64.
     */
    @GameTest(template = "empty", timeoutTicks = 900, batch = "skyLight")
    public static void unloadedSectionsBelow64ShadeTheSky(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5900);
        int[] sectionYs = {1, 2, 3, 4};
        UUID[] viewIds = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        BlockPos samplePos = blockPos(chunkPos, 1, 8, 8, 8);
        long lowSectionPos = SectionPos.asLong(chunkPos.x, 1, chunkPos.z);

        Runnable cleanup = () -> {
            for (UUID viewId : viewIds) {
                runtime.removeView(viewId);
            }
            runtime.tick();
            for (int sectionY : sectionYs) {
                runtime.getStore().delete(SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z));
            }
            releaseTestChunk(level, chunkPos);
        };

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.updateView(viewIds[0], lowSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(runtime.isSectionLoaded(lowSectionPos), "Waiting for the low section"));
        sequence.thenWaitUntil(() -> helper.assertTrue(skyBrightness(level, samplePos) == 0,
                "Expected no sky light under unloaded sections below y 64, got " + skyBrightness(level, samplePos)));
        sequence.thenExecute(() -> {
            for (int i = 1; i < sectionYs.length; i++) {
                runtime.updateView(viewIds[i], SectionPos.asLong(chunkPos.x, sectionYs[i], chunkPos.z), 0);
            }
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> {
            SectionSkyLightSources sources = skySource(level.getChunk(chunkPos.x, chunkPos.z));
            StringBuilder loaded = new StringBuilder();
            for (int sectionY = -1; sectionY <= 5; sectionY++) {
                loaded.append(sectionY).append(runtime.isSectionLoaded(SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z)) ? "L " : "- ");
            }
            helper.assertTrue(skyBrightness(level, samplePos) == 15,
                    "Expected full sky light once the loaded range reaches y 64, got " + skyBrightness(level, samplePos)
                            + " darkTop=" + sources.getDarkTop() + " raw=" + sources.getRawLowestSourceY(8, 8)
                            + " source=" + sources.getLowestSourceY(8, 8) + " loaded " + loaded);
        });
        sequence.thenExecute(() -> {
            cleanup.run();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 700, batch = "skyLight")
    public static void loadedRoofBlocksSky(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5400);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int lowSectionY = chunk.getMaxSection() - 9;
        int roofSectionY = chunk.getMaxSection() - 4;
        long lowSectionPos = SectionPos.asLong(chunkPos.x, lowSectionY, chunkPos.z);
        long roofSectionPos = SectionPos.asLong(chunkPos.x, roofSectionY, chunkPos.z);
        BlockPos roofPos = blockPos(chunkPos, roofSectionY, 8, 8, 8);
        BlockPos samplePos = blockPos(chunkPos, lowSectionY, 8, 8, 8);
        UUID lowViewId = UUID.randomUUID();
        UUID roofViewId = UUID.randomUUID();

        Runnable cleanup = cleanup(level, runtime, chunkPos, lowViewId, roofViewId, roofPos, lowSectionPos, roofSectionPos);

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.updateView(lowViewId, lowSectionPos, 0);
            runtime.updateView(roofViewId, roofSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(lowSectionPos) && runtime.isSectionLoaded(roofSectionPos),
                "Waiting for the low and roof sections to load"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, samplePos) == 15,
                "Expected open sky before the loaded roof, got " + skyBrightness(level, samplePos)));
        sequence.thenExecute(() -> level.setBlock(roofPos, Blocks.STONE.defaultBlockState(), 3));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, samplePos) < 15,
                "Expected the loaded stone roof to block sky light, got " + skyBrightness(level, samplePos)
));
        sequence.thenExecute(() -> {
            helper.assertTrue(runtime.isSectionLoaded(roofSectionPos), "Expected the roof section to stay loaded");
            helper.assertTrue(
                    skySource(chunk).getLowestSourceY(8, 8) == roofPos.getY() + 1,
                    "Expected the shadow source above the loaded roof, got "
                            + skySource(chunk).getLowestSourceY(8, 8));
            cleanup.run();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 1200, batch = "skyLight")
    public static void enclosedCaveKeepsSkyZeroAcrossRoofSectionReload(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5350);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int caveSectionY = chunk.getMaxSection() - 8;
        int roofSectionY = caveSectionY + 1;
        long caveSectionPos = SectionPos.asLong(chunkPos.x, caveSectionY, chunkPos.z);
        long roofSectionPos = SectionPos.asLong(chunkPos.x, roofSectionY, chunkPos.z);
        Cave cave = buildEnclosedCave(level, chunkPos, caveSectionY);
        UUID caveViewId = UUID.randomUUID();
        UUID roofViewId = UUID.randomUUID();

        Runnable cleanup = () -> {
            clearEnclosedCave(level, cave);
            runtime.removeView(caveViewId);
            runtime.removeView(roofViewId);
            runtime.tick();
            runtime.getStore().delete(caveSectionPos);
            runtime.getStore().delete(roofSectionPos);
            releaseTestChunk(level, chunkPos);
        };

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.updateView(caveViewId, caveSectionPos, 0);
            runtime.updateView(roofViewId, roofSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(caveSectionPos) && runtime.isSectionLoaded(roofSectionPos)
                        && runtime.isActive(caveSectionPos) && runtime.isActive(roofSectionPos),
                "Waiting for the enclosed cave and roof sections to load"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, cave.samplePos) == 0,
                "Expected the enclosed cave to start dark, got " + skyBrightness(level, cave.samplePos)));
        sequence.thenExecute(() -> {
            helper.assertTrue(
                    skySource(chunk).getLowestSourceY(cave.localX, cave.localZ) == cave.roofY + 1,
                    "Expected the loaded roof to be the column source, got "
                            + skySource(chunk).getLowestSourceY(cave.localX, cave.localZ));
            runtime.removeView(caveViewId);
            runtime.removeView(roofViewId);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                !runtime.isSectionLoaded(roofSectionPos) && !runtime.isSectionLoaded(caveSectionPos),
                "Waiting for the cave column to unload"));
        sequence.thenExecute(() -> {
            runtime.updateView(caveViewId, caveSectionPos, 0);
            runtime.updateView(roofViewId, roofSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(roofSectionPos) && runtime.isActive(roofSectionPos),
                "Waiting for the roof section to reload"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, cave.samplePos) == 0,
                "Expected the enclosed cave to stay dark after the roof section reload, got "
                        + skyBrightness(level, cave.samplePos)));
        sequence.thenExecute(() -> {
            level.setBlock(cave.interiorPos, Blocks.STONE.defaultBlockState(), 3);
            helper.assertTrue(
                    skyBrightness(level, cave.samplePos) == 0,
                    "Expected an interior placement to keep the cave dark, got "
                            + skyBrightness(level, cave.samplePos));
            level.setBlock(cave.interiorPos, Blocks.AIR.defaultBlockState(), 3);
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, cave.samplePos) == 0 && skyBrightness(level, cave.secondSamplePos) == 0,
                "Expected the cave to stay dark after replacing an interior block, got "
                        + skyBrightness(level, cave.samplePos) + "/"
                        + skyBrightness(level, cave.secondSamplePos)));
        sequence.thenExecute(() -> {
            helper.assertTrue(runtime.isSectionLoaded(caveSectionPos), "Expected the cave section to stay loaded");
            helper.assertTrue(runtime.isSectionLoaded(roofSectionPos), "Expected the roof section to stay loaded");
            cleanup.run();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 1200, batch = "skyLight")
    public static void chunkReloadKeepsEnclosedCaveDark(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5450);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int caveSectionY = chunk.getMaxSection() - 8;
        int roofSectionY = caveSectionY + 1;
        long caveSectionPos = SectionPos.asLong(chunkPos.x, caveSectionY, chunkPos.z);
        long roofSectionPos = SectionPos.asLong(chunkPos.x, roofSectionY, chunkPos.z);
        Cave cave = buildEnclosedCave(level, chunkPos, caveSectionY);
        UUID caveViewId = UUID.randomUUID();
        UUID roofViewId = UUID.randomUUID();

        Runnable cleanup = () -> {
            clearEnclosedCave(level, cave);
            runtime.removeView(caveViewId);
            runtime.removeView(roofViewId);
            runtime.tick();
            runtime.getStore().delete(caveSectionPos);
            runtime.getStore().delete(roofSectionPos);
            releaseTestChunk(level, chunkPos);
        };

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.updateView(caveViewId, caveSectionPos, 0);
            runtime.updateView(roofViewId, roofSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(caveSectionPos) && runtime.isSectionLoaded(roofSectionPos)
                        && runtime.isActive(caveSectionPos) && runtime.isActive(roofSectionPos),
                "Waiting for the enclosed cave and roof sections to load"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, cave.samplePos) == 0,
                "Expected the enclosed cave to start dark, got " + skyBrightness(level, cave.samplePos)));
        sequence.thenExecute(() -> {
            runtime.removeView(caveViewId);
            runtime.removeView(roofViewId);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                !runtime.isSectionLoaded(roofSectionPos) && !runtime.isSectionLoaded(caveSectionPos),
                "Waiting for the cave column to unload before the chunk reload"));
        sequence.thenExecute(() -> {
            runtime.onChunkUnload(chunk);
            runtime.onChunkLoad(chunk);
            runtime.updateView(caveViewId, caveSectionPos, 0);
            runtime.updateView(roofViewId, roofSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(caveSectionPos) && runtime.isSectionLoaded(roofSectionPos)
                        && runtime.isActive(caveSectionPos) && runtime.isActive(roofSectionPos),
                "Waiting for the enclosed cave and roof sections to reload"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, cave.samplePos) == 0,
                "Expected the enclosed cave to stay dark after the chunk reload, got "
                        + skyBrightness(level, cave.samplePos)));
        sequence.thenExecute(() -> {
            helper.assertTrue(
                    skySource(chunk).getLowestSourceY(cave.localX, cave.localZ) == cave.roofY + 1,
                    "Expected the reloaded roof to remain the column source, got "
                            + skySource(chunk).getLowestSourceY(cave.localX, cave.localZ));
            cleanup.run();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 700, batch = "skyLight")
    public static void unloadedRoofDoesNotBlockSky(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5500);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int lowSectionY = chunk.getMaxSection() - 9;
        int roofSectionY = chunk.getMaxSection() - 4;
        long lowSectionPos = SectionPos.asLong(chunkPos.x, lowSectionY, chunkPos.z);
        long roofSectionPos = SectionPos.asLong(chunkPos.x, roofSectionY, chunkPos.z);
        BlockPos roofPos = blockPos(chunkPos, roofSectionY, 8, 8, 8);
        BlockPos samplePos = blockPos(chunkPos, lowSectionY, 8, 8, 8);
        UUID lowViewId = UUID.randomUUID();
        UUID roofViewId = UUID.randomUUID();

        Runnable cleanup = cleanup(level, runtime, chunkPos, lowViewId, roofViewId, roofPos, lowSectionPos, roofSectionPos);

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.updateView(lowViewId, lowSectionPos, 0);
            runtime.updateView(roofViewId, roofSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(lowSectionPos) && runtime.isSectionLoaded(roofSectionPos),
                "Waiting for the low and roof sections to load"));
        sequence.thenExecute(() -> level.setBlock(roofPos, Blocks.STONE.defaultBlockState(), 3));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skySource(chunk).getLowestSourceY(8, 8) == roofPos.getY() + 1,
                "Waiting for the loaded roof source"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, samplePos) < 15,
                "Expected the loaded roof to darken the low section"));
        sequence.thenExecute(() -> {
            runtime.removeView(roofViewId);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                !runtime.isSectionLoaded(roofSectionPos),
                "Waiting for the roof section to unload"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skySource(chunk).getLowestSourceY(8, 8) < roofPos.getY() + 1,
                "Expected the unloaded roof to stop contributing a source, got "
                        + skySource(chunk).getLowestSourceY(8, 8)));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, samplePos) == 15,
                "Expected the loaded low section to return to open sky, got "
                        + skyBrightness(level, samplePos)));
        sequence.thenExecute(() -> {
            SectionData dormant = runtime.getStore().get(roofSectionPos);
            helper.assertTrue(
                    dormant != null && dormant.getSection() != null,
                    "Expected the unloaded roof payload to remain stored");
            helper.assertTrue(
                    skySource(chunk).getLowestSourceY(8, 8) < roofPos.getY(),
                    "Expected the shadow to ignore the unloaded roof payload");
            helper.assertTrue(runtime.isSectionLoaded(lowSectionPos), "Expected the low section to stay loaded");
            cleanup.run();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 700, batch = "skyLight")
    public static void sectionUnloadUpdatesLowerLoadedSky(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5600);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int lowSectionY = chunk.getMaxSection() - 9;
        int roofSectionY = chunk.getMaxSection() - 4;
        long lowSectionPos = SectionPos.asLong(chunkPos.x, lowSectionY, chunkPos.z);
        long roofSectionPos = SectionPos.asLong(chunkPos.x, roofSectionY, chunkPos.z);
        BlockPos roofPos = blockPos(chunkPos, roofSectionY, 8, 8, 8);
        BlockPos roofSample = blockPos(chunkPos, lowSectionY, 8, 8, 8);
        BlockPos controlSample = blockPos(chunkPos, lowSectionY, 4, 8, 4);
        UUID lowViewId = UUID.randomUUID();
        UUID roofViewId = UUID.randomUUID();

        Runnable cleanup = cleanup(level, runtime, chunkPos, lowViewId, roofViewId, roofPos, lowSectionPos, roofSectionPos);

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.updateView(lowViewId, lowSectionPos, 0);
            runtime.updateView(roofViewId, roofSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(lowSectionPos) && runtime.isSectionLoaded(roofSectionPos),
                "Waiting for the low and roof sections to load"));
        sequence.thenExecute(() -> level.setBlock(roofPos, Blocks.STONE.defaultBlockState(), 3));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skySource(chunk).getLowestSourceY(8, 8) == roofPos.getY() + 1,
                "Waiting for the roof-column source"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, roofSample) < 15 && skyBrightness(level, controlSample) == 15,
                "Expected only the roof column to be dark before unload, got roof="
                        + skyBrightness(level, roofSample) + " control=" + skyBrightness(level, controlSample)
                        + " source=" + skySource(chunk).getLowestSourceY(8, 8)));
        sequence.thenExecute(() -> {
            SectionSkyLightSources sources = skySource(chunk);
            helper.assertTrue(
                    sources.getHighestLoadedSectionY() >= roofSectionY,
                    "Expected the roof section to be the highest loaded section");
            runtime.removeView(roofViewId);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                !runtime.isSectionLoaded(roofSectionPos),
                "Waiting for the roof section to unload"));
        int expectedHighestLoaded = Math.min(chunk.getMaxSection() - 1, lowSectionY);
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skySource(chunk).getHighestLoadedSectionY() == expectedHighestLoaded,
                "Expected the highest loaded section to fall back to the remaining loaded low section at "
                        + expectedHighestLoaded + ", got " + skySource(chunk).getHighestLoadedSectionY()));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skySource(chunk).getLowestSourceY(8, 8) < roofPos.getY()
                        && skySource(chunk).getLowestSourceY(4, 4) < roofPos.getY(),
                "Expected both columns to lose the unloaded roof source"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, roofSample) == 15 && skyBrightness(level, controlSample) == 15,
                "Expected both loaded low columns to return to open sky"));
        sequence.thenExecute(() -> {
            helper.assertTrue(runtime.isSectionLoaded(lowSectionPos), "Expected the low section to stay loaded");
            cleanup.run();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 700, batch = "skyLight")
    public static void sectionLoadRecomputesOpenPositions(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5700);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int lowSectionY = chunk.getMaxSection() - 9;
        int roofSectionY = chunk.getMaxSection() - 4;
        long lowSectionPos = SectionPos.asLong(chunkPos.x, lowSectionY, chunkPos.z);
        long roofSectionPos = SectionPos.asLong(chunkPos.x, roofSectionY, chunkPos.z);
        BlockPos roofPos = blockPos(chunkPos, roofSectionY, 8, 8, 8);
        BlockPos samplePos = blockPos(chunkPos, lowSectionY, 8, 8, 8);
        UUID lowViewId = UUID.randomUUID();
        UUID roofViewId = UUID.randomUUID();

        Runnable cleanup = cleanup(level, runtime, chunkPos, lowViewId, roofViewId, roofPos, lowSectionPos, roofSectionPos);

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.updateView(lowViewId, lowSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(lowSectionPos),
                "Waiting for the low section to load"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, samplePos) == 15,
                "Expected the low section to start open"));
        sequence.thenExecute(() -> {
            helper.assertTrue(
                    skySource(chunk).getLowestSourceY(8, 8) < samplePos.getY(),
                    "Expected no loaded roof before the roof section loads");
            runtime.updateView(roofViewId, roofSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(roofSectionPos),
                "Waiting for the roof section to load"));
        sequence.thenExecute(() -> level.setBlock(roofPos, Blocks.STONE.defaultBlockState(), 3));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skySource(chunk).getLowestSourceY(8, 8) == roofPos.getY() + 1,
                "Expected loading the roof section to recompute the open column source"));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                skyBrightness(level, samplePos) < 15,
                "Expected the newly loaded roof to block sky light"));
        sequence.thenExecute(() -> {
            helper.assertTrue(runtime.isSectionLoaded(lowSectionPos), "Expected the low section to stay loaded");
            helper.assertTrue(runtime.isSectionLoaded(roofSectionPos), "Expected the roof section to stay loaded");
            cleanup.run();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 500, batch = "skyLight")
    public static void columnUnloadClearsSkyState(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5800);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int lowSectionY = chunk.getMaxSection() - 9;
        int roofSectionY = chunk.getMaxSection() - 4;
        long lowSectionPos = SectionPos.asLong(chunkPos.x, lowSectionY, chunkPos.z);
        long roofSectionPos = SectionPos.asLong(chunkPos.x, roofSectionY, chunkPos.z);
        BlockPos roofPos = blockPos(chunkPos, roofSectionY, 8, 8, 8);
        SectionSkyLightSources sources = skySource(chunk);
        UUID lowViewId = UUID.randomUUID();
        UUID roofViewId = UUID.randomUUID();

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            runtime.updateView(lowViewId, lowSectionPos, 0);
            runtime.updateView(roofViewId, roofSectionPos, 0);
            runtime.tick();
        });
        sequence.thenWaitUntil(() -> helper.assertTrue(
                runtime.isSectionLoaded(lowSectionPos) && runtime.isSectionLoaded(roofSectionPos),
                "Waiting for the test sections to load"));
        sequence.thenExecute(() -> level.setBlock(roofPos, Blocks.STONE.defaultBlockState(), 3));
        sequence.thenWaitUntil(() -> helper.assertTrue(
                sources.getLowestSourceY(8, 8) == roofPos.getY() + 1,
                "Waiting for the roof source before column unload"));
        sequence.thenExecute(() -> {
            long versionBefore = sources.getVersion();
            runtime.removeView(lowViewId);
            runtime.removeView(roofViewId);
            runtime.tick();
            runtime.onChunkUnload(chunk);
            helper.assertTrue(
                    sources.getHighestLoadedSectionY() == Integer.MIN_VALUE,
                    "Expected a whole-column unload to clear the highest loaded section, got "
                            + sources.getHighestLoadedSectionY());
            helper.assertTrue(
                    sources.getRawLowestSourceY(8, 8) == level.getMinBuildHeight() - 1,
                    "Expected a whole-column unload to reset the column map");
            // Unloaded sections below y 64 default to no sky light: the source stays at y 64.
            helper.assertTrue(
                    sources.getLowestSourceY(8, 8) == Math.max(level.getMinBuildHeight() - 1, 64),
                    "Expected an unloaded column's sky to start at y 64, got " + sources.getLowestSourceY(8, 8));
            helper.assertTrue(
                    sources.getVersion() > versionBefore,
                    "Expected a whole-column unload to advance the shadow version");
            runtime.onChunkLoad(chunk);
            runtime.tick();
        });
        sequence.thenExecute(() -> {
            level.setBlock(roofPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(roofSectionPos);
            runtime.getStore().delete(lowSectionPos);
            releaseTestChunk(level, chunkPos);
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "skyLight")
    public static void sectionLoadScanCounts(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (!canRun(helper, runtime)) {
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper, 5900);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int upperSectionY = chunk.getMaxSection() - 6;
        int lowerSectionY = upperSectionY - 1;
        long upperSectionPos = SectionPos.asLong(chunkPos.x, upperSectionY, chunkPos.z);
        long lowerSectionPos = SectionPos.asLong(chunkPos.x, lowerSectionY, chunkPos.z);
        SectionSkyLightSources sources = skySource(chunk);
        LevelChunkSection originalUpper = sectionAt(chunk, upperSectionY);
        LevelChunkSection originalLower = sectionAt(chunk, lowerSectionY);

        LevelChunkSection upper = new LevelChunkSection(level.registryAccess().registryOrThrow(Registries.BIOME));
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                if (x != 0 || z != 0) {
                    upper.setBlockState(x, 0, z, Blocks.STONE.defaultBlockState());
                }
            }
        }

        LevelChunkSection lower = new LevelChunkSection(level.registryAccess().registryOrThrow(Registries.BIOME));
        lower.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());

        try {
            sources.onColumnUnloaded();
            replaceSection(chunk, upperSectionY, upper);
            replaceSection(chunk, lowerSectionY, lower);

            sources.resetScannedBlockCount();
            sources.onSectionLoaded(upperSectionPos);
            helper.assertTrue(
                    sources.getScannedBlockCount() == 4096L,
                    "Expected an empty map to scan 16x16x16 blocks, got " + sources.getScannedBlockCount());
            helper.assertTrue(
                    sources.getRawLowestSourceY(1, 1) == SectionPos.sectionToBlockCoord(upperSectionY) + 1,
                    "Expected the upper section block to become the column source");
            helper.assertTrue(
                    sources.getRawLowestSourceY(0, 0) == level.getMinBuildHeight() - 1,
                    "Expected the open upper column to stay source-less");
            helper.assertTrue(
                    sources.getHighestLoadedSectionY() == upperSectionY,
                    "Expected the upper section to become the highest loaded section");

            long versionBeforeLower = sources.getVersion();
            sources.resetScannedBlockCount();
            sources.onSectionLoaded(lowerSectionPos);
            helper.assertTrue(
                    sources.getScannedBlockCount() == 16L,
                    "Expected only the single below-source column to scan 16 blocks, got "
                            + sources.getScannedBlockCount());
            helper.assertTrue(
                    sources.getLowestSourceY(0, 0) == SectionPos.sectionToBlockCoord(lowerSectionY) + 1,
                    "Expected the lower section block to fill the open column source");
            helper.assertTrue(
                    sources.getLowestSourceY(1, 1) == SectionPos.sectionToBlockCoord(upperSectionY) + 1,
                    "Expected higher sources to stay unchanged while loading a lower section");
            helper.assertTrue(
                    sources.getVersion() == versionBeforeLower + 1,
                    "Expected only the single changed column to advance the shadow version");
        } finally {
            sources.onColumnUnloaded();
            replaceSection(chunk, upperSectionY, originalUpper);
            replaceSection(chunk, lowerSectionY, originalLower);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    private static boolean canRun(GameTestHelper helper, SectionRuntime runtime) {
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return false;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return false;
        }

        return true;
    }

    private static Runnable cleanup(
            ServerLevel level,
            SectionRuntime runtime,
            ChunkPos chunkPos,
            UUID lowViewId,
            UUID roofViewId,
            BlockPos roofPos,
            long lowSectionPos,
            long roofSectionPos) {
        return () -> {
            level.setBlock(roofPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.removeView(lowViewId);
            runtime.removeView(roofViewId);
            runtime.tick();
            runtime.getStore().delete(lowSectionPos);
            runtime.getStore().delete(roofSectionPos);
            releaseTestChunk(level, chunkPos);
        };
    }

    private static SectionSkyLightSources skySource(LevelChunk chunk) {
        return (SectionSkyLightSources) ((ChunkAccessAccessor) chunk).maxy$getSkyLightSources();
    }

    private static int skyBrightness(ServerLevel level, BlockPos pos) {
        return level.getBrightness(LightLayer.SKY, pos);
    }

    private static BlockPos blockPos(ChunkPos chunkPos, int sectionY, int localX, int localY, int localZ) {
        return new BlockPos(
                chunkPos.getMinBlockX() + localX,
                SectionPos.sectionToBlockCoord(sectionY) + localY,
                chunkPos.getMinBlockZ() + localZ);
    }

    private static LevelChunkSection sectionAt(LevelChunk chunk, int sectionY) {
        return chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY));
    }

    private static Cave buildEnclosedCave(ServerLevel level, ChunkPos chunkPos, int caveSectionY) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        int baseY = SectionPos.sectionToBlockCoord(caveSectionY);
        int minX = chunkPos.getMinBlockX();
        int minZ = chunkPos.getMinBlockZ();
        int floorY = baseY + 12;
        int roofY = baseY + 16;
        for (int x = 6; x <= 10; x++) {
            for (int z = 6; z <= 10; z++) {
                level.setBlock(new BlockPos(minX + x, floorY, minZ + z), stone, 3);
                level.setBlock(new BlockPos(minX + x, roofY, minZ + z), stone, 3);
            }
        }

        for (int y = baseY + 13; y <= baseY + 15; y++) {
            for (int x = 6; x <= 10; x++) {
                for (int z = 6; z <= 10; z++) {
                    if (x == 6 || x == 10 || z == 6 || z == 10) {
                        level.setBlock(new BlockPos(minX + x, y, minZ + z), stone, 3);
                    }
                }
            }
        }

        return new Cave(
                new BlockPos(minX + 8, baseY + 14, minZ + 8),
                new BlockPos(minX + 9, baseY + 15, minZ + 9),
                new BlockPos(minX + 8, baseY + 13, minZ + 8),
                8,
                8,
                roofY,
                minX,
                minZ,
                baseY);
    }

    private static void clearEnclosedCave(ServerLevel level, Cave cave) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int x = 6; x <= 10; x++) {
            for (int z = 6; z <= 10; z++) {
                level.setBlock(new BlockPos(cave.minX + x, cave.baseY + 12, cave.minZ + z), air, 3);
                level.setBlock(new BlockPos(cave.minX + x, cave.roofY, cave.minZ + z), air, 3);
            }
        }

        for (int y = cave.baseY + 13; y <= cave.baseY + 15; y++) {
            for (int x = 6; x <= 10; x++) {
                for (int z = 6; z <= 10; z++) {
                    if (x == 6 || x == 10 || z == 6 || z == 10) {
                        level.setBlock(new BlockPos(cave.minX + x, y, cave.minZ + z), air, 3);
                    }
                }
            }
        }
    }

    private record Cave(
            BlockPos samplePos,
            BlockPos secondSamplePos,
            BlockPos interiorPos,
            int localX,
            int localZ,
            int roofY,
            int minX,
            int minZ,
            int baseY) {
    }

    private static void replaceSection(LevelChunk chunk, int sectionY, LevelChunkSection section) {
        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        sections[chunk.getSectionIndexFromSectionY(sectionY)] = section;
    }

    private static ChunkPos reserveTestChunk(ServerLevel level, GameTestHelper helper, int chunkOffset) {
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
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
