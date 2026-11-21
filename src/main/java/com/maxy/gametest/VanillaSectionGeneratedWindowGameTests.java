package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.generation.VanillaSectionFinalStateSource;
import com.maxy.section.generation.VanillaSectionGeneratedWindow;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class VanillaSectionGeneratedWindowGameTests {
    private VanillaSectionGeneratedWindowGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void finalStateReadsGeneratedSectionWithoutLoadingColumn(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        ChunkPos chunkPos = unloadedChunk(helper, 12000);
        int sectionY = 4;
        SectionPos sectionPos = SectionPos.of(chunkPos, sectionY);
        LevelChunkSection generated = syntheticSection(level);
        generated.setBlockState(3, 4, 5, Blocks.GOLD_BLOCK.defaultBlockState());

        helper.assertTrue(
                level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z) == null,
                "Test chunk must start unloaded: " + chunkPos);
        helper.assertTrue(
                runtime.publishGeneratedSection(sectionPos, generated, SectionStatus.CARVERS),
                "Expected the generated section to be published");
        helper.assertTrue(
                runtime.getColumnStore(chunkPos.toLong()) == null,
                "Publishing a generated section must not create a ColumnStore");
        helper.assertFalse(
                runtime.isSectionLoaded(SectionPos.asLong(sectionPos.x(), sectionPos.y(), sectionPos.z())),
                "Publishing a generated section must not materialize a loaded section");

        VanillaSectionFinalStateSource source = VanillaSectionFinalStateSource.loadedColumns(level);
        BlockState read = source.getBlockState(
                chunkPos.getMinBlockX() + 3,
                SectionPos.sectionToBlockCoord(sectionY) + 4,
                chunkPos.getMinBlockZ() + 5);
        helper.assertTrue(
                read != null && read.is(Blocks.GOLD_BLOCK),
                "Expected the final-state source to read the generated section, got " + read);
        helper.assertTrue(
                source.hasFinalSection(sectionPos),
                "Expected the generated section to satisfy the final-section preflight");
        helper.assertTrue(
                level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z) == null,
                "Reading the generated window must not force-load the column");

        ChunkPos missed = unloadedChunk(helper, 12001);
        BlockState missing = source.getBlockState(
                missed.getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(4) + 8,
                missed.getMinBlockZ() + 8);
        helper.assertTrue(missing == null, "Expected no final state for an unloaded column, got " + missing);
        helper.assertTrue(
                level.getChunkSource().getChunkNow(missed.x, missed.z) == null,
                "A final-state miss must not force-load the column");
        runtime.discardGeneratedSections(chunkPos);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void generatedSectionStatusGatesReadsAndPublishReplaces(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        ChunkPos chunkPos = unloadedChunk(helper, 12010);
        int sectionY = 6;
        SectionPos sectionPos = SectionPos.of(chunkPos, sectionY);
        LevelChunkSection noise = syntheticSection(level);
        noise.setBlockState(1, 2, 3, Blocks.DIRT.defaultBlockState());
        LevelChunkSection carvers = syntheticSection(level);
        carvers.setBlockState(1, 2, 3, Blocks.GOLD_BLOCK.defaultBlockState());

        helper.assertTrue(
                runtime.publishGeneratedSection(sectionPos, noise, SectionStatus.NOISE),
                "Expected the NOISE section to be published");
        helper.assertTrue(
                runtime.getGeneratedSection(sectionPos, SectionStatus.NOISE) == noise,
                "Expected the NOISE entry to be readable at its own status");
        helper.assertTrue(
                runtime.getGeneratedSection(sectionPos, SectionStatus.CARVERS) == null,
                "A NOISE section must not satisfy a CARVERS read");
        helper.assertFalse(
                runtime.hasGeneratedSection(sectionPos, SectionStatus.CARVERS),
                "A NOISE section must not satisfy the CARVERS final-section preflight");
        int windowAfterNoise = runtime.generatedSectionWindow().size();

        VanillaSectionFinalStateSource source = VanillaSectionFinalStateSource.loadedColumns(level);
        BlockState belowStatus = source.getBlockState(
                chunkPos.getMinBlockX() + 1,
                SectionPos.sectionToBlockCoord(sectionY) + 2,
                chunkPos.getMinBlockZ() + 3);
        helper.assertTrue(
                belowStatus == null,
                "The final-state source must not read below CARVERS, got " + belowStatus);

        // The metric is level-wide; tests in the same batch replace sections too.
        long replacedBefore = runtime.generatedSectionMetrics().replaced();
        helper.assertTrue(
                runtime.publishGeneratedSection(sectionPos, carvers, SectionStatus.CARVERS),
                "Expected the CARVERS replacement to be stored");
        helper.assertTrue(
                runtime.generatedSectionWindow().size() == windowAfterNoise,
                "Replacing a generated section must not grow the window");
        helper.assertTrue(
                runtime.generatedSectionMetrics().replaced() > replacedBefore,
                "Expected the replacement to be counted");
        helper.assertTrue(
                runtime.getGeneratedSection(sectionPos, SectionStatus.CARVERS) == carvers,
                "Expected the CARVERS entry to replace the previous section");

        BlockState afterStatus = source.getBlockState(
                chunkPos.getMinBlockX() + 1,
                SectionPos.sectionToBlockCoord(sectionY) + 2,
                chunkPos.getMinBlockZ() + 3);
        helper.assertTrue(
                afterStatus != null && afterStatus.is(Blocks.GOLD_BLOCK),
                "Expected the final-state source to read the CARVERS section, got " + afterStatus);
        helper.assertTrue(
                source.hasFinalSection(sectionPos),
                "Expected the CARVERS generated section to satisfy the final-section preflight");
        runtime.discardGeneratedSections(chunkPos);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void retainedGeneratedSectionSurvivesColumnDiscardUntilRelease(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        ChunkPos chunkPos = unloadedChunk(helper, 12020);
        SectionPos retainedPos = SectionPos.of(chunkPos, 1);
        SectionPos discardedPos = SectionPos.of(chunkPos, 2);
        ChunkPos otherColumn = unloadedChunk(helper, 12021);
        SectionPos otherPos = SectionPos.of(otherColumn, 1);
        LevelChunkSection section = syntheticSection(level);

        helper.assertTrue(
                runtime.publishGeneratedSection(retainedPos, section, SectionStatus.CARVERS),
                "Expected the retained entry to be published");
        helper.assertTrue(
                runtime.publishGeneratedSection(discardedPos, section, SectionStatus.CARVERS),
                "Expected the discarded entry to be published");
        helper.assertTrue(
                runtime.publishGeneratedSection(otherPos, section, SectionStatus.CARVERS),
                "Expected the other-column entry to be published");
        helper.assertTrue(
                runtime.retainGeneratedSection(retainedPos),
                "Expected the generated entry to be retained");
        helper.assertFalse(
                runtime.retainGeneratedSection(SectionPos.of(chunkPos, 9)),
                "Retaining an absent section must fail");

        int removed = runtime.discardGeneratedSections(chunkPos);
        helper.assertTrue(removed == 1, "Expected one unpinned entry to be discarded, got " + removed);
        helper.assertTrue(
                runtime.hasGeneratedSection(retainedPos, SectionStatus.CARVERS),
                "A retained entry must survive column discard");
        helper.assertFalse(
                runtime.hasGeneratedSection(discardedPos, SectionStatus.CARVERS),
                "An unpinned entry must be discarded with its column");
        helper.assertTrue(
                runtime.hasGeneratedSection(otherPos, SectionStatus.CARVERS),
                "Discard must not touch another column");
        helper.assertTrue(
                runtime.generatedSectionWindow().discardPendingCount() == 1,
                "Expected the retained entry to be marked discard-pending");

        helper.assertTrue(
                runtime.releaseGeneratedSection(retainedPos),
                "Expected the retained entry to be released");
        helper.assertFalse(
                runtime.hasGeneratedSection(retainedPos, SectionStatus.CARVERS),
                "Releasing the last pin must remove a discard-pending entry");
        helper.assertFalse(
                runtime.releaseGeneratedSection(retainedPos),
                "Releasing an absent entry must fail");
        helper.assertTrue(
                runtime.generatedSectionWindow().discardPendingCount() == 0,
                "Expected no discard-pending entries after release");
        runtime.discardGeneratedSections(otherColumn);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200, batch = "generatedWindowUnload")
    public static void columnUnloadDiscardsGeneratedWindowAndClearRemovesEverything(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 12030);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        SectionPos first = SectionPos.of(chunkPos, chunk.getMaxSection() - 3);
        SectionPos second = SectionPos.of(chunkPos, chunk.getMaxSection() - 2);
        LevelChunkSection section = syntheticSection(level);

        try {
            helper.assertTrue(
                    runtime.publishGeneratedSection(first, section, SectionStatus.CARVERS),
                    "Expected the first column entry to be published");
            helper.assertTrue(
                    runtime.publishGeneratedSection(second, section, SectionStatus.CARVERS),
                    "Expected the second column entry to be published");
            helper.assertTrue(
                    runtime.retainGeneratedSection(first),
                    "Expected the first entry to be retained before unload");
            helper.assertTrue(
                    runtime.hasGeneratedSection(first, SectionStatus.CARVERS)
                            && runtime.hasGeneratedSection(second, SectionStatus.CARVERS),
                    "Expected both generated entries before unload");

            runtime.onChunkUnload(chunk);
            helper.assertTrue(
                    runtime.hasGeneratedSection(first, SectionStatus.CARVERS),
                    "Column unload must keep a retained generated entry");
            helper.assertFalse(
                    runtime.hasGeneratedSection(second, SectionStatus.CARVERS),
                    "Column unload must discard the unpinned generated entry");
            helper.assertTrue(
                    runtime.releaseGeneratedSection(first),
                    "Expected the retained entry to be released after unload");
            helper.assertFalse(
                    runtime.hasGeneratedSection(first, SectionStatus.CARVERS),
                    "Releasing the last pin after unload must discard the entry");
        } finally {
            runtime.onChunkLoad(chunk);
            releaseTestChunk(level, chunkPos);
        }

        ChunkPos otherColumn = unloadedChunk(helper, 12031);
        helper.assertTrue(
                runtime.publishGeneratedSection(
                        SectionPos.of(otherColumn, 0),
                        syntheticSection(level),
                        SectionStatus.CARVERS),
                "Expected another generated entry before level clear");
        runtime.generatedSectionWindow().clear();
        helper.assertTrue(
                runtime.generatedSectionWindow().isEmpty(),
                "Level clear must remove every generated-window entry");
        helper.assertTrue(
                runtime.generatedSectionMetrics().count() == 0,
                "Level clear must reset the generated-window metrics");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void generatedWindowIsBoundedAndReportsMetrics(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ChunkPos chunkPos = unloadedChunk(helper, 12040);
        VanillaSectionGeneratedWindow window = new VanillaSectionGeneratedWindow(2);
        LevelChunkSection section = syntheticSection(level);
        SectionPos first = SectionPos.of(chunkPos, 0);
        SectionPos second = SectionPos.of(chunkPos, 1);
        SectionPos third = SectionPos.of(chunkPos, 2);
        SectionPos fourth = SectionPos.of(chunkPos, 3);

        helper.assertTrue(window.capacity() == 2, "Expected the test window to be bounded to two entries");
        helper.assertTrue(window.publish(first, section, SectionStatus.CARVERS), "Expected first publish");
        helper.assertTrue(window.publish(second, section, SectionStatus.CARVERS), "Expected second publish");
        helper.assertTrue(window.size() == 2, "Expected the window to hold two entries");

        helper.assertTrue(window.retain(first), "Expected the first entry to be retained");
        helper.assertTrue(window.publish(third, section, SectionStatus.CARVERS), "Expected third publish");
        helper.assertTrue(window.size() == 2, "Expected eviction to keep the window bounded");
        helper.assertFalse(
                window.containsAtLeast(second, SectionStatus.CARVERS),
                "Expected the oldest unpinned entry to be evicted");
        helper.assertTrue(
                window.containsAtLeast(first, SectionStatus.CARVERS),
                "A retained entry must not be evicted");

        helper.assertTrue(window.retain(third), "Expected the third entry to be retained");
        helper.assertFalse(
                window.publish(fourth, section, SectionStatus.CARVERS),
                "A window full of pinned entries must reject new publications");

        VanillaSectionGeneratedWindow.Metrics metrics = window.metrics();
        helper.assertTrue(metrics.count() == 2, "Expected two resident entries, got " + metrics.count());
        helper.assertTrue(metrics.capacity() == 2, "Expected capacity 2, got " + metrics.capacity());
        helper.assertTrue(metrics.pinnedEntries() == 2, "Expected two pinned entries, got " + metrics.pinnedEntries());
        helper.assertTrue(metrics.published() == 3, "Expected three publications, got " + metrics.published());
        helper.assertTrue(metrics.evicted() == 1, "Expected one eviction, got " + metrics.evicted());
        helper.assertTrue(metrics.rejected() == 1, "Expected one rejection, got " + metrics.rejected());
        helper.assertTrue(metrics.retained() == 2, "Expected two retains, got " + metrics.retained());

        window.clear();
        helper.assertTrue(window.isEmpty(), "Expected clear to empty the window");
        helper.assertTrue(
                window.metrics().published() == 0 && window.metrics().evicted() == 0,
                "Expected clear to reset the window metrics");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void reservedPositionsAreNeverRejectedOrEvicted(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ChunkPos chunkPos = unloadedChunk(helper, 12050);
        VanillaSectionGeneratedWindow window = new VanillaSectionGeneratedWindow(2);
        LevelChunkSection section = syntheticSection(level);
        SectionPos first = SectionPos.of(chunkPos, 0);
        SectionPos second = SectionPos.of(chunkPos, 1);
        SectionPos stray = SectionPos.of(chunkPos, 2);
        long[] both = {first.asLong(), second.asLong()};

        helper.assertTrue(window.tryReserve(both), "Expected two slots to be reservable");
        helper.assertFalse(
                window.tryReserve(new long[] {stray.asLong()}),
                "A reservation beyond capacity must be refused");
        helper.assertFalse(
                window.publish(stray, section, SectionStatus.CARVERS),
                "An unreserved publication must not take a reserved slot");
        helper.assertTrue(window.publish(first, section, SectionStatus.CARVERS), "Expected reserved publish");
        helper.assertTrue(window.publish(second, section, SectionStatus.CARVERS), "Expected reserved publish");
        helper.assertTrue(window.protectedSlotCount() == 2, "Expected two protected slots");

        window.unreserve(both);
        helper.assertTrue(window.protectedSlotCount() == 0, "Expected unreserve to unprotect unpinned entries");
        helper.assertTrue(window.retain(first), "Expected retain");
        helper.assertTrue(window.protectedSlotCount() == 1, "A pinned entry stays protected");
        helper.assertTrue(
                window.tryReserve(new long[] {stray.asLong()}),
                "The unpinned entry is evictable, so one more slot can be reserved");
        helper.assertTrue(
                window.publish(stray, section, SectionStatus.CARVERS),
                "A reserved publication evicts an unprotected entry");
        helper.assertTrue(
                window.containsAtLeast(first, SectionStatus.CARVERS),
                "A pinned entry must survive the eviction");
        helper.assertTrue(window.reservedAbsentCount() == 0, "Expected no outstanding reserved slots");
        helper.succeed();
    }

    /**
     * Vanilla PalettedContainer.copy() keeps the original as the copied palette's resize handler.
     * Writing many new states into such a copy resized the original and stored wrong palette
     * indices in the copy. The FEATURES working copy must be fully independent.
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void sectionCopyIsIndependentWhenItsPaletteGrows(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        LevelChunkSection original = syntheticSection(level);
        original.setBlockState(0, 0, 0, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        LevelChunkSection copy = com.maxy.section.SectionRuntime.copySection(original);
        java.util.List<net.minecraft.world.level.block.state.BlockState> states = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .stream()
                .map(net.minecraft.world.level.block.Block::defaultBlockState)
                .limit(300)
                .toList();
        for (int i = 0; i < states.size(); i++) {
            copy.setBlockState(i & 15, (i >> 4) & 15, (i >> 8) & 15, states.get(i));
        }
        for (int i = 0; i < states.size(); i++) {
            helper.assertTrue(copy.getBlockState(i & 15, (i >> 4) & 15, (i >> 8) & 15) == states.get(i),
                    "Copy lost write " + i + " (" + states.get(i) + ")");
        }
        helper.assertTrue(original.getBlockState(0, 0, 0).is(net.minecraft.world.level.block.Blocks.STONE),
                "The original must keep its own block");
        helper.assertTrue(original.getBlockState(1, 0, 0).isAir(), "Writes to the copy must not reach the original");
        helper.succeed();
    }

    /** Eviction prefers entries no queued request still needs over older demanded ones. */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void evictionKeepsDemandedSnapshots(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ChunkPos chunkPos = unloadedChunk(helper, 12060);
        VanillaSectionGeneratedWindow window = new VanillaSectionGeneratedWindow(2);
        LevelChunkSection section = syntheticSection(level);
        SectionPos older = SectionPos.of(chunkPos, 0);
        SectionPos newer = SectionPos.of(chunkPos, 1);
        SectionPos incoming = SectionPos.of(chunkPos, 2);

        helper.assertTrue(window.publish(older, section, SectionStatus.CARVERS), "Expected publish");
        helper.assertTrue(window.publish(newer, section, SectionStatus.CARVERS), "Expected publish");
        window.addDemand(new long[] {older.asLong()}, 1);
        helper.assertTrue(window.publish(incoming, section, SectionStatus.CARVERS), "Expected publish");
        helper.assertTrue(window.containsAtLeast(older, SectionStatus.CARVERS),
                "The demanded entry must survive even though it is older");
        helper.assertFalse(window.containsAtLeast(newer, SectionStatus.CARVERS),
                "The undemanded entry must be evicted first");

        window.addDemand(new long[] {older.asLong()}, -1);
        window.addDemand(new long[] {incoming.asLong()}, 1);
        helper.assertTrue(window.publish(newer, section, SectionStatus.CARVERS), "Expected publish");
        helper.assertFalse(window.containsAtLeast(older, SectionStatus.CARVERS),
                "Once no longer demanded the old entry is evicted");
        helper.succeed();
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
