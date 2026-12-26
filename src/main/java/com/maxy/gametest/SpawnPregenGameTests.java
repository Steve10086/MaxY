package com.maxy.gametest;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Verifies 1.1 3D spawn pre-generation aligned to vanilla's {@code spawnChunkRadius}.
 */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SpawnPregenGameTests {
    private SpawnPregenGameTests() {
    }

    @GameTest(template = "empty", batch = "maxySpawnPregen", timeoutTicks = 600)
    public static void spawnViewAligns3DCubeToRadiusAndClearsAtZero(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null || !Config.p3Enabled()) {
            helper.succeed();
            return;
        }
        BlockPos origin = helper.absolutePos(new BlockPos(0, 0, 0));
        BlockPos spawnPos = new BlockPos(origin.getX(), Math.max(level.getMinBuildHeight() + 64, 64), origin.getZ());
        ChunkPos spawnChunk = new ChunkPos(spawnPos);
        int radius = 1;
        level.getChunkSource().addRegionTicket(TicketType.START, spawnChunk, radius + 1, Unit.INSTANCE);
        try {
            runtime.forgetAllViewsForTest();
            SectionRuntime.SpawnViewProgress progress =
                    runtime.prepareSpawnSections(level.getServer(), spawnPos, radius);

            int expectedSide = 2 * radius + 1;
            int minY = Math.max(level.getMinSection(), SectionPos.blockToSectionCoord(spawnPos.getY()) - radius);
            int maxY = Math.min(level.getMaxSection() - 1, SectionPos.blockToSectionCoord(spawnPos.getY()) + radius);
            int expectedTotal = expectedSide * expectedSide * (maxY - minY + 1);
            helper.assertTrue(
                    progress.total() == expectedTotal,
                    "Expected 3D spawn box total " + expectedTotal + " for radius " + radius + ", got " + progress.total());
            helper.assertTrue(
                    progress.isComplete() && progress.loaded() == expectedTotal,
                    "Expected all 3D spawn sections loaded, got " + progress.loaded() + "/" + progress.total());

            // Radius 0 removes the spawn view cleanly.
            runtime.syncSpawnView(spawnPos, 0);
            SectionRuntime.SpawnViewProgress cleared = runtime.spawnViewProgress();
            helper.assertTrue(
                    cleared.total() == 0 && cleared.loaded() == 0,
                    "Expected spawn view cleared at radius 0, got " + cleared.loaded() + "/" + cleared.total());
            helper.succeed();
        } finally {
            runtime.syncSpawnView(spawnPos, 0);
            level.getChunkSource().removeRegionTicket(TicketType.START, spawnChunk, radius + 1, Unit.INSTANCE);
        }
    }
}
