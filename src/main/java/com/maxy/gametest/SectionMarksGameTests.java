package com.maxy.gametest;

import java.util.concurrent.CompletableFuture;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.generation.SectionGenerationScheduler;
import com.maxy.section.generation.SectionMarks;
import com.maxy.section.generation.VanillaSectionDeferredWriteBus;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** The per-section generated marks (completed, empty): bits per column, the save format, the write bus around them. */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionMarksGameTests {
    private SectionMarksGameTests() {
    }

    @GameTest(template = "empty", batch = "sectionMarks")
    public static void marksKeepBitsPerSectionAndSurviveTheSaveFormat(GameTestHelper helper) {
        SectionMarks marks = new SectionMarks();
        long high = SectionPos.asLong(3, 40000, -7);
        long low = SectionPos.asLong(3, -60000, -7);
        long other = SectionPos.asLong(-4, 5, 9);
        marks.complete(high, true);
        marks.complete(low, false);
        marks.complete(other, true);
        marks.complete(SectionPos.asLong(3, 64, -7), true);
        marks.complete(SectionPos.asLong(3, 63, -7), false);
        marks.setEmpty(low, true);
        marks.setEmpty(SectionPos.asLong(3, 1, -7), true);

        helper.assertTrue(marks.completed(high) && marks.empty(high), "high section completed and empty");
        helper.assertTrue(marks.completed(low) && marks.empty(low), "setEmpty marks a completed section");
        helper.assertTrue(marks.completed(SectionPos.asLong(3, 63, -7)) && !marks.empty(SectionPos.asLong(3, 63, -7)),
                "the word boundary keeps the bits apart");
        helper.assertFalse(marks.completed(SectionPos.asLong(3, 1, -7)), "setEmpty on an unmarked section marks nothing");
        helper.assertFalse(marks.completed(SectionPos.asLong(3, 0, -7)), "bits that were never set are clear");

        SectionMarks restored = SectionMarks.fromExport(marks.export());
        for (long key : new long[] {high, low, other, SectionPos.asLong(3, 64, -7), SectionPos.asLong(3, 63, -7)}) {
            helper.assertTrue(restored.completed(key) == marks.completed(key) && restored.empty(key) == marks.empty(key),
                    "the save format keeps the marks of " + SectionPos.of(key));
        }
        helper.assertTrue(restored.completedCount() == 5 && restored.emptyCount() == 4,
                "five completed, four of them empty, got " + restored.completedCount() + "/" + restored.emptyCount());

        marks.remove(high);
        helper.assertFalse(marks.completed(high) || marks.empty(high), "remove clears both marks");
        marks.removeColumn(net.minecraft.world.level.ChunkPos.asLong(3, -7));
        helper.assertFalse(marks.completed(low), "removeColumn clears every section of the column");
        helper.assertTrue(marks.completed(other), "another column is untouched");

        SectionMarks legacy = new SectionMarks();
        legacy.addCompleted(new long[] {other, high});
        helper.assertTrue(legacy.completed(other) && legacy.completed(high) && !legacy.empty(other),
                "the older save format lists completed sections, none known empty");
        helper.succeed();
    }

    @GameTest(template = "empty", batch = "sectionMarks")
    public static void knownEmptyNeedsNothingWaitingToBeWrittenAndFollowsTheSnapshot(GameTestHelper helper) {
        VanillaSectionDeferredWriteBus bus = new VanillaSectionDeferredWriteBus();
        SectionPos section = SectionPos.of(11, 4, -3);
        long key = section.asLong();
        helper.assertFalse(bus.isKnownEmpty(key), "an unknown section is not known empty");

        bus.markCompleted(section, true);
        helper.assertTrue(bus.isCompleted(section) && bus.isKnownEmpty(key), "completed and empty");
        bus.setEmpty(key, false);
        helper.assertFalse(bus.isKnownEmpty(key), "a section that holds blocks is not empty");
        helper.assertTrue(bus.isCompleted(section), "setEmpty leaves the completed mark");
        bus.setEmpty(key, true);

        // A write that reached a completed section is a late write: it does not make the mark stale on its own, the
        // section's content does (setEmpty when it unloads).
        VanillaSectionDeferredWriteBus.Snapshot saved = bus.snapshot();
        VanillaSectionDeferredWriteBus restored = new VanillaSectionDeferredWriteBus();
        restored.restore(saved, false);
        helper.assertTrue(restored.isCompleted(section) && restored.isKnownEmpty(key), "the snapshot carries both marks");

        // Rebuild: reopened, the marks go and the section generates as any other.
        restored.reopenSection(section);
        helper.assertFalse(restored.isCompleted(section) || restored.isKnownEmpty(key), "reopenSection clears the marks");

        // Pending writes wait for a section that is not completed: it cannot be known empty with writes waiting.
        VanillaSectionDeferredWriteBus pending = new VanillaSectionDeferredWriteBus();
        pending.publish(section, new BlockPos(180, 70, -40), Blocks.STONE.defaultBlockState());
        pending.markCompleted(section, true);
        helper.assertTrue(pending.pendingWriteCount(section) > 0, "the write waits in the bus");
        helper.assertFalse(pending.isKnownEmpty(key), "pending writes keep the stages of a section running");
        helper.succeed();
    }

    /**
     * A neighbour's FEATURES reads the section next to it at CARVERS. A section known empty skips its own stages, but
     * must still reach CARVERS and publish its (air) snapshot, so the neighbour completes with the same content as when
     * the section was generated in full.
     */
    @GameTest(template = "empty", timeoutTicks = 1200, batch = "sectionMarks")
    public static void neighbourOfKnownEmptySectionStillReachesFeatures(GameTestHelper helper) {
        SectionRuntime runtime = SectionRuntime.get(helper.getLevel());
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunk = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + 13400,
                SectionPos.blockToSectionCoord(origin.getZ()) + 13400);
        int surfaceY = helper.getLevel().getChunkSource().getGenerator().getBaseHeight(
                chunk.getMiddleBlockX(), chunk.getMiddleBlockZ(),
                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG, helper.getLevel(),
                helper.getLevel().getChunkSource().randomState());
        int neighbourY = SectionPos.blockToSectionCoord(surfaceY);
        long neighbour = SectionPos.asLong(chunk.x, neighbourY, chunk.z);
        long above = SectionPos.asLong(chunk.x, neighbourY + 1, chunk.z);
        var bus = runtime.deferredWriteBus();
        long[] control = new long[1];
        long[] skipsBefore = new long[1];
        CompletableFuture<?>[] request = new CompletableFuture<?>[1];

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            request[0] = runtime.requestGeneratedSection(neighbour, SectionStatus.FEATURES);
        });
        sequence.thenWaitUntil(() -> {
            runtime.generationScheduler().drain();
            helper.assertTrue(request[0].isDone(), "the control run of the neighbour completes");
        });
        sequence.thenExecute(() -> {
            helper.assertFalse(request[0].isCompletedExceptionally(), "the control run does not fail");
            LevelChunkSection section = runtime.generatedSectionWindow().getSection(
                    SectionPos.of(neighbour), SectionStatus.FEATURES);
            LevelChunkSection aboveSection = runtime.generatedSectionWindow().getCarversSection(SectionPos.of(above));
            helper.assertTrue(section != null, "the control run publishes the neighbour");
            helper.assertTrue(aboveSection != null && aboveSection.hasOnlyAir(),
                    "the fixture needs the section above the surface section to be air (surface " + surfaceY + ")");
            control[0] = hashOf(section);
            // Start again: the window and the column's marks are cleared, then the section above is known empty.
            runtime.discardGeneratedSections(chunk);
            bus.discardColumn(chunk, helper.getLevel().getMinSection(), helper.getLevel().getMaxSection());
            runtime.cancelGeneratedSection(neighbour);
            runtime.cancelGeneratedSection(above);
            bus.markCompleted(SectionPos.of(above), true);
            synchronized (bus) {
                skipsBefore[0] = bus.emptySkipCount();
            }
            request[0] = runtime.requestGeneratedSection(neighbour, SectionStatus.FEATURES);
        });
        sequence.thenWaitUntil(() -> {
            runtime.generationScheduler().drain();
            helper.assertTrue(request[0].isDone(), "the neighbour of a known empty section completes");
        });
        sequence.thenExecute(() -> {
            helper.assertFalse(request[0].isCompletedExceptionally(), "the run beside the empty section does not fail");
            LevelChunkSection section = runtime.generatedSectionWindow().getSection(
                    SectionPos.of(neighbour), SectionStatus.FEATURES);
            helper.assertTrue(section != null, "FEATURES is published for the neighbour");
            helper.assertTrue(runtime.generatedSectionWindow().getCarversSection(SectionPos.of(above)) != null,
                    "the known empty section still publishes its CARVERS snapshot");
            long skips;
            synchronized (bus) {
                skips = bus.emptySkipCount() - skipsBefore[0];
            }
            helper.assertTrue(skips >= 1, "the known empty section skipped its stages (skips " + skips + ", generator "
                    + helper.getLevel().getChunkSource().getGenerator().getClass().getSimpleName() + ", above "
                    + runtime.generatedSectionWindow().describe(SectionPos.of(above)) + ", known " + bus.isKnownEmpty(above) + ")");
            helper.assertTrue(hashOf(section) == control[0],
                    "the neighbour has the content it has when the section above is generated in full");
            runtime.discardGeneratedSections(chunk);
            bus.discardColumn(chunk, helper.getLevel().getMinSection(), helper.getLevel().getMaxSection());
            helper.succeed();
        });
    }

    /** A section the level knows to be air is installed from its marks: no request reaches the scheduler. */
    @GameTest(template = "empty", timeoutTicks = 600, batch = "sectionMarks")
    public static void knownEmptySectionInstallsWithoutGeneration(GameTestHelper helper) {
        SectionRuntime runtime = SectionRuntime.get(helper.getLevel());
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + 13500,
                SectionPos.blockToSectionCoord(origin.getZ()) + 13500);
        helper.getLevel().getChunkSource().addRegionTicket(
                net.minecraft.server.level.TicketType.START, chunkPos, 0, net.minecraft.util.Unit.INSTANCE);
        net.minecraft.world.level.chunk.LevelChunk chunk = helper.getLevel().getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 6;
        long pos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        var bus = runtime.deferredWriteBus();

        try {
            bus.markCompleted(SectionPos.of(pos), true);
            long tasks = runtime.generationTaskCount();
            long installs = runtime.knownEmptyInstallCount();
            runtime.benchGenerate(pos);
            helper.assertTrue(runtime.knownEmptyInstallCount() == installs + 1, "the section is installed from its marks");
            helper.assertTrue(runtime.generationTaskCount() == tasks && !runtime.generationScheduler().hasTask(pos),
                    "no generation task exists for it");
            helper.assertTrue(runtime.generatedSectionWindow().getSection(SectionPos.of(pos), SectionStatus.FEATURES) != null
                    && runtime.generatedSectionWindow().getCarversSection(SectionPos.of(pos)) != null,
                    "it is published at CARVERS and FEATURES, for its neighbours' sake");
            helper.assertTrue(runtime.generatedSectionWindow().getSection(SectionPos.of(pos), SectionStatus.FEATURES)
                    .hasOnlyAir(), "it holds air");

            // With a write waiting for it, it is generated like any other.
            long other = SectionPos.asLong(chunkPos.x, sectionY - 1, chunkPos.z);
            bus.publish(SectionPos.of(other), new BlockPos(chunkPos.getMinBlockX(), SectionPos.sectionToBlockCoord(sectionY - 1),
                    chunkPos.getMinBlockZ()), Blocks.STONE.defaultBlockState());
            bus.markCompleted(SectionPos.of(other), true);
            long installsAfter = runtime.knownEmptyInstallCount();
            runtime.benchGenerate(other);
            helper.assertTrue(runtime.knownEmptyInstallCount() == installsAfter,
                    "a section with pending writes is not installed from its marks");
            runtime.cancelGeneratedSection(other);
        } finally {
            runtime.discardGeneratedSections(chunkPos);
            bus.discardColumn(chunkPos, helper.getLevel().getMinSection(), helper.getLevel().getMaxSection());
            helper.getLevel().getChunkSource().removeRegionTicket(
                    net.minecraft.server.level.TicketType.START, chunkPos, 0, net.minecraft.util.Unit.INSTANCE);
        }
        helper.succeed();
    }

    private static long hashOf(LevelChunkSection section) {
        long hash = 1125899906842597L;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    hash = hash * 31 + net.minecraft.world.level.block.Block.getId(section.getBlockState(x, y, z));
                }
            }
        }
        return hash;
    }
}
