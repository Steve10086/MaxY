package com.maxy.gametest;

import java.util.Set;
import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionAccess;
import com.maxy.section.SectionHolder;
import com.maxy.section.SectionLevel;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionTicketType;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStorage;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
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
public final class SectionEnsureSectionGameTests {
    private SectionEnsureSectionGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void ensureSectionReturnsHolderForActiveLoadedSection(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!readThroughEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 3100);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 4;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        UUID viewId = UUID.randomUUID();

        try {
            runtime.updateView(viewId, sectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isActive(sectionPos), "Expected the test section to be active");
            helper.assertTrue(
                    runtime.getColumnStore(chunkPos.toLong()) != null,
                    "Expected the test column to be loaded");

            Set<Long> activeBefore = runtime.getActiveSections();
            SectionData data = runtime.getStore().get(sectionPos);
            if (data == null || data.getAccess() == null) {
                helper.fail("Expected the active section to be materialized before ensureSection");
                return;
            }

            SectionAccess accessBefore = data.getAccess();
            SectionHolder holder = runtime.ensureSection(sectionPos, FullSectionStatus.ENTITY_TICKING);

            helper.assertTrue(holder.getPos() == sectionPos, "Expected the holder for " + sectionPos);
            helper.assertTrue(
                    holder.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING),
                    "Expected the holder to satisfy ENTITY_TICKING, got " + holder.getFullStatus());
            helper.assertTrue(
                    runtime.getActiveSections().equals(activeBefore),
                    "ensureSection must not change the active section set");
            helper.assertTrue(
                    runtime.getStore().get(sectionPos).getAccess() == accessBefore,
                    "ensureSection must not rematerialize an already materialized section");
        } finally {
            runtime.removeView(viewId);
            runtime.tick();
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void ensureSectionDoesNotRematerializeOnRepeatedCalls(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!readThroughEnabled()) {
            helper.succeed();
            return;
        }

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 3200);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 5;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos stonePos = new BlockPos(
                chunkPos.getMinBlockX() + 4,
                SectionPos.sectionToBlockCoord(sectionY) + 4,
                chunkPos.getMinBlockZ() + 4);

        try {
            level.setBlock(stonePos, Blocks.STONE.defaultBlockState(), 3);
            runtime.dematerializeSection(sectionPos);
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the test section to be unloaded before ensureSection");
            SectionData stored = runtime.getStore().get(sectionPos);
            helper.assertTrue(
                    stored != null && stored.getAccess() == null,
                    "Expected the unloaded section to have no live access");
            helper.assertTrue(
                    runtime.saveSectionsForChunk(chunk) > 0,
                    "Expected saveSectionsForChunk to persist the unloaded section");

            runtime.getStore().remove(sectionPos);
            helper.assertTrue(
                    runtime.getStore().get(sectionPos) == null,
                    "Expected the in-memory section entry to be dropped before ensureSection");

            long loadsBefore = runtime.getStore().getStorageLoadCount();
            SectionHolder first = runtime.ensureSection(sectionPos, FullSectionStatus.FULL);
            long loadsAfterFirst = runtime.getStore().getStorageLoadCount();

            helper.assertTrue(
                    loadsAfterFirst == loadsBefore + 1,
                    "Expected the first ensureSection to load the section once, got "
                            + (loadsAfterFirst - loadsBefore) + " loads");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected ensureSection to load the unloaded section");
            helper.assertTrue(
                    level.getBlockState(stonePos).is(Blocks.STONE),
                    "Expected ensureSection to restore the stored stone");

            SectionData materialized = runtime.getStore().get(sectionPos);
            if (materialized == null || materialized.getAccess() == null) {
                helper.fail("Expected ensureSection to attach a live access to the stored section");
                return;
            }

            SectionAccess accessAfterFirst = materialized.getAccess();
            SectionHolder second = runtime.ensureSection(sectionPos, FullSectionStatus.BLOCK_TICKING);

            helper.assertTrue(first == second, "Expected repeated ensureSection to return the same holder");
            helper.assertTrue(
                    runtime.getStore().getStorageLoadCount() == loadsAfterFirst,
                    "Repeated ensureSection must not read the section from disk again");
            helper.assertTrue(
                    runtime.getStore().get(sectionPos).getAccess() == accessAfterFirst,
                    "Repeated ensureSection must not rematerialize the section");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Repeated ensureSection must keep the section loaded");
        } finally {
            level.setBlock(stonePos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void blockStateReadMaterializesDormantSectionOnce(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!readThroughEnabled()) {
            helper.succeed();
            return;
        }

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 3500);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 7;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos stonePos = new BlockPos(
                chunkPos.getMinBlockX() + 4,
                SectionPos.sectionToBlockCoord(sectionY) + 4,
                chunkPos.getMinBlockZ() + 4);

        try {
            level.setBlock(stonePos, Blocks.STONE.defaultBlockState(), 3);
            runtime.dematerializeSection(sectionPos);
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the test section to be unloaded before reading its block state");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the unloaded section to stay an empty shell");
            helper.assertTrue(
                    runtime.saveSectionsForChunk(chunk) > 0,
                    "Expected saveSectionsForChunk to persist the unloaded section");
            runtime.getStore().remove(sectionPos);
            helper.assertTrue(
                    runtime.getStore().get(sectionPos) == null,
                    "Expected the in-memory section entry to be dropped before reading");

            Set<Long> activeBefore = runtime.getActiveSections();
            long loadsBefore = runtime.getStore().getStorageLoadCount();

            BlockState firstRead = level.getBlockState(stonePos);
            long loadsAfterFirst = runtime.getStore().getStorageLoadCount();

            helper.assertTrue(firstRead.is(Blocks.STONE), "Expected the block state read to return the stored stone");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the block state read to load the unloaded section");
            helper.assertTrue(
                    loadsAfterFirst == loadsBefore + 1,
                    "Expected the first block state read to load the section once, got "
                            + (loadsAfterFirst - loadsBefore) + " loads");
            helper.assertTrue(
                    runtime.getActiveSections().equals(activeBefore),
                    "Block state reads must not change the active section set");

            SectionData materialized = runtime.getStore().get(sectionPos);
            if (materialized == null || materialized.getAccess() == null) {
                helper.fail("Expected the block state read to attach a live access to the stored section");
                return;
            }

            SectionAccess accessAfterFirst = materialized.getAccess();
            BlockState secondRead = level.getBlockState(stonePos);

            helper.assertTrue(secondRead.is(Blocks.STONE), "Expected the repeated block state read to return the stone");
            helper.assertTrue(
                    runtime.getStore().getStorageLoadCount() == loadsAfterFirst,
                    "Repeated block state reads must not read the section from disk again");
            helper.assertTrue(
                    runtime.getStore().get(sectionPos).getAccess() == accessAfterFirst,
                    "Repeated block state reads must not rematerialize the section");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Repeated block state reads must keep the section loaded");
            helper.assertTrue(
                    runtime.getActiveSections().equals(activeBefore),
                    "Repeated block state reads must not change the active section set");
        } finally {
            level.setBlock(stonePos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void ensureSectionWithoutLoadedColumnReturnsHolderOnly(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int chunkX = SectionPos.blockToSectionCoord(origin.getX()) + 3300;
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ()) + 3300;
        int sectionY = Math.max(level.getMinSection(), Math.min(level.getMaxSection() - 1, 0));
        long chunkKey = ChunkPos.asLong(chunkX, chunkZ);
        long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        long loadsBefore = runtime.getStore().getStorageLoadCount();
        int holdersBefore = runtime.snapshot().holders();

        try {
            SectionHolder holder = runtime.ensureSection(sectionPos, FullSectionStatus.FULL);

            helper.assertTrue(holder.getPos() == sectionPos, "Expected the holder for " + sectionPos);
            helper.assertTrue(
                    holder.isFullStatusAtLeast(FullSectionStatus.FULL),
                    "Expected the holder to satisfy FULL, got " + holder.getFullStatus());
            helper.assertTrue(
                    runtime.getColumnStore(chunkKey) == null,
                    "ensureSection must not create a column for an unloaded chunk");
            helper.assertFalse(
                    runtime.isActive(sectionPos),
                    "ensureSection must not activate a section without a loaded column");
            helper.assertTrue(
                    runtime.getStore().get(sectionPos) == null,
                    "ensureSection must not materialize a section without a loaded column");
            helper.assertTrue(
                    runtime.getStore().getStorageLoadCount() == loadsBefore,
                    "ensureSection must not read storage without a loaded column");
            helper.assertTrue(
                    runtime.snapshot().holders() == holdersBefore + 1,
                    "Expected ensureSection to add exactly one source holder, got "
                            + (runtime.snapshot().holders() - holdersBefore));
            helper.assertTrue(
                    runtime.hasSectionHolder(sectionPos),
                    "Expected exactly one holder row for the ensured section " + sectionPos);
        } finally {
            runtime.tick();
            runtime.tick();
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void ensureSectionRejectsInaccessible(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int chunkX = SectionPos.blockToSectionCoord(origin.getX()) + 3400;
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ()) + 3400;
        int sectionY = Math.max(level.getMinSection(), Math.min(level.getMaxSection() - 1, 0));
        long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        long loadsBefore = runtime.getStore().getStorageLoadCount();
        int holdersBefore = runtime.snapshot().holders();
        Set<Long> activeBefore = runtime.getActiveSections();

        try {
            runtime.ensureSection(sectionPos, FullSectionStatus.INACCESSIBLE);
            helper.fail("Expected ensureSection to reject INACCESSIBLE");
            return;
        } catch (IllegalArgumentException expected) {
        }

        helper.assertTrue(
                runtime.snapshot().holders() == holdersBefore,
                "Rejected INACCESSIBLE must not create a holder");
        helper.assertTrue(
                runtime.getStore().get(sectionPos) == null,
                "Rejected INACCESSIBLE must not create section data");
        helper.assertTrue(
                runtime.getStore().getStorageLoadCount() == loadsBefore,
                "Rejected INACCESSIBLE must not read storage");
        helper.assertTrue(
                runtime.getActiveSections().equals(activeBefore),
                "Rejected INACCESSIBLE must not change the active section set");

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300, batch = "accessTtl")
    public static void ensureSectionHolderSurvivesUntilAccessTtlExpires(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!readThroughEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 3600);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 8;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);

        try {
            runtime.dematerializeSection(sectionPos);
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the test section to be unloaded before ensureSection");

            SectionHolder holder = runtime.ensureSection(sectionPos, FullSectionStatus.FULL);
            helper.assertTrue(holder.getPos() == sectionPos, "Expected the holder for " + sectionPos);
            helper.assertTrue(runtime.hasSectionHolder(sectionPos), "Expected ensureSection to create a holder");
            helper.assertFalse(runtime.isActive(sectionPos), "ensureSection must not activate the section");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected ensureSection to load an empty section with a live access");

            runtime.tick();

            helper.assertTrue(
                    runtime.hasSectionHolder(sectionPos),
                    "Expected the ensureSection holder to survive a tick while the ACCESS ticket is valid");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the section to stay loaded while the ACCESS ticket is valid");

            for (int i = 0; i < SectionTicketType.ACCESS.timeout() + 5; i++) {
                runtime.tick();
            }

            helper.assertFalse(
                    runtime.hasSectionHolder(sectionPos),
                    "Expected the holder to be removed after the ACCESS ticket expires");
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the section to unload after the ACCESS ticket expires");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the unloaded empty section to stay an empty shell");
            helper.assertTrue(
                    runtime.getStore().get(sectionPos) == null,
                    "Expected the unloaded empty section to drop its data and access");
        } finally {
            for (int i = 0; i < 8; i++) {
                runtime.tick();
            }
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "accessTtl")
    public static void activeSectionRemovalKeepsAccessMaterializedUntilTtlExpires(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!readThroughEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 3700);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 9;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos stonePos = new BlockPos(
                chunkPos.getMinBlockX() + 5,
                SectionPos.sectionToBlockCoord(sectionY) + 5,
                chunkPos.getMinBlockZ() + 5);
        UUID viewId = UUID.randomUUID();

        try {
            level.setBlock(stonePos, Blocks.STONE.defaultBlockState(), 3);
            runtime.updateView(viewId, sectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isActive(sectionPos), "Expected the test section to be active");

            runtime.ensureSection(sectionPos, FullSectionStatus.FULL);
            runtime.removeView(viewId);
            runtime.tick();

            helper.assertFalse(
                    runtime.isActive(sectionPos),
                    "Expected removeView and the next tick to deactivate the section");
            helper.assertTrue(
                    runtime.hasSectionHolder(sectionPos),
                    "Expected the ACCESS ticket to keep the holder after the view was removed");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "The ACCESS ticket must keep the section loaded after the view was removed");
            helper.assertTrue(
                    level.getBlockState(stonePos).is(Blocks.STONE),
                    "Expected the active section data to survive removeView");

            for (int i = 0; i < SectionTicketType.ACCESS.timeout() + 5; i++) {
                runtime.tick();
            }

            helper.assertFalse(
                    runtime.hasSectionHolder(sectionPos),
                    "Expected the holder to be removed after the ACCESS ticket expires");
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the section to unload after the ACCESS ticket expires");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the unloaded section to stay an empty shell");
            SectionData stored = runtime.getStore().load(sectionPos);
            helper.assertTrue(
                    stored != null && stored.getAccess() == null,
                    "Expected the unloaded section data to drop its live access");
            helper.assertTrue(
                    stored != null
                            && stored.getSection() != null
                            && stored.getSection().getBlockState(5, 5, 5).is(Blocks.STONE),
                    "Expected the stored stone to survive unloading");
        } finally {
            runtime.removeView(viewId);
            for (int i = 0; i < 8; i++) {
                runtime.tick();
            }
            level.setBlock(stonePos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void sourceOnlyRowsDoNotPropagateAboveFull(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int chunkX = SectionPos.blockToSectionCoord(origin.getX()) + 3800;
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ()) + 3800;
        int sectionY = Math.max(level.getMinSection(), Math.min(level.getMaxSection() - 1, 0));
        long basePos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        long level34Pos = SectionPos.asLong(chunkX + 1, sectionY, chunkZ);
        long level44Pos = SectionPos.asLong(chunkX + SectionLevel.MAX_LEVEL - SectionLevel.FULL_SECTION_LEVEL,
                sectionY, chunkZ);
        long outsidePos = SectionPos.asLong(
                chunkX + SectionLevel.MAX_LEVEL - SectionLevel.FULL_SECTION_LEVEL + 1,
                sectionY,
                chunkZ);

        try {
            SectionHolder base = runtime.ensureSection(basePos, FullSectionStatus.FULL);

            helper.assertTrue(base.getTicketLevel() == SectionLevel.FULL_SECTION_LEVEL,
                    "Expected the ensured section at level 33, got " + base.getTicketLevel());
            helper.assertFalse(
                    runtime.hasSectionHolder(level34Pos),
                    "Propagated positions above FULL must not create holder rows");
            helper.assertFalse(
                    runtime.hasSectionHolder(level44Pos),
                    "Sparse propagation must not create a level " + SectionLevel.MAX_LEVEL + " holder row");
            helper.assertFalse(
                    runtime.isSectionLoaded(level34Pos),
                    "Propagated positions above FULL must not materialize section data");
            helper.assertTrue(
                    runtime.getStore().get(level34Pos) == null,
                    "Propagated positions above FULL must not create SectionStore data");
            helper.assertFalse(
                    runtime.hasSectionHolder(outsidePos),
                    "Positions above MAX_LEVEL must not have holder rows");
        } finally {
            for (int i = 0; i < SectionTicketType.ACCESS.timeout() + 5; i++) {
                runtime.tick();
            }
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void dataDematerializesWhenSourceRowIsReleased(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!readThroughEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 3900);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 10;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        long distantCenter = SectionPos.asLong(chunkPos.x + 2, sectionY, chunkPos.z);
        UUID dataViewId = UUID.randomUUID();
        UUID distantViewId = UUID.randomUUID();

        try {
            runtime.updateView(dataViewId, sectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isSectionLoaded(sectionPos), "Expected the section data to materialize at level 31");

            runtime.updateView(distantViewId, distantCenter, 0);
            runtime.tick();
            runtime.removeView(dataViewId);
            for (int i = 0; i < 8 && runtime.hasSectionHolder(sectionPos); i++) {
                runtime.tick();
            }

            helper.assertFalse(
                    runtime.hasSectionHolder(sectionPos),
                    "Source-only holder rows must be recycled after their last ticket is released");
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Section data must dematerialize when the source row is released");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Dematerialized section data must become an empty shell");
            helper.assertTrue(
                    runtime.getTicketCount(sectionPos) == 0,
                    "Expected the released source section to have no remaining tickets");
        } finally {
            runtime.removeView(dataViewId);
            runtime.removeView(distantViewId);
            runtime.tick();
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 500)
    public static void reextractionKeepsDataLevelSectionsMaterialized(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!readThroughEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 4000);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int targetSectionY = chunk.getMaxSection() - 12;
        int viewSectionY = targetSectionY + 1;
        int index = chunk.getSectionIndexFromSectionY(targetSectionY);
        long targetPos = SectionPos.asLong(chunkPos.x, targetSectionY, chunkPos.z);
        long viewPos = SectionPos.asLong(chunkPos.x, viewSectionY, chunkPos.z);
        BlockPos stonePos = new BlockPos(
                chunkPos.getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(targetSectionY) + 8,
                chunkPos.getMinBlockZ() + 8);
        UUID viewId = UUID.randomUUID();

        try {
            level.setBlock(stonePos, Blocks.STONE.defaultBlockState(), 3);
            runtime.updateView(viewId, viewPos, 0);
            runtime.tick();

            SectionHolder holder = runtime.getSectionHolder(targetPos);
            helper.assertTrue(
                    holder != null
                            && holder.getTicketLevel() > SectionLevel.ENTITY_TICKING_LEVEL
                            && holder.getTicketLevel() <= SectionLevel.FULL_SECTION_LEVEL,
                    "Expected a data-level but non-entity-ticking target row, got "
                            + (holder == null ? "absent" : holder.getTicketLevel()));
            helper.assertTrue(
                    runtime.isSectionLoaded(targetPos),
                    "Expected the data-level target section to be materialized before reextraction");

            runtime.onChunkUnload(chunk);
            chunk.addPackedPostProcess((short) 0, index);
            runtime.onChunkLoad(chunk);

            helper.assertTrue(
                    runtime.isSectionLoaded(targetPos),
                    "onChunkLoad must restore the data-level target before reextraction");
            runtime.tick();

            helper.assertTrue(
                    runtime.isSectionLoaded(targetPos),
                    "Reextraction must not dematerialize a holder row at or below FULL");
            helper.assertTrue(
                    chunk.getSection(index).getBlockState(8, 8, 8).is(Blocks.STONE),
                    "The reextracted data-level section must keep its real blocks");
            helper.assertTrue(runtime.isBlockTicking(targetPos), "Expected the target row to stay block-ticking");

            LevelChunkSection[] tickSections = runtime.getSectionsForRandomTick(chunk);
            LevelChunkSection targetSection = chunk.getSection(index);
            boolean found = false;
            for (int tickIndex = 0; tickIndex < tickSections.length; tickIndex++) {
                if (runtime.getRandomTickSectionY(tickIndex) == targetSectionY) {
                    found = true;
                    helper.assertTrue(
                            tickSections[tickIndex] == targetSection,
                            "Random ticks must use the materialized target section instance");
                    helper.assertTrue(
                            !tickSections[tickIndex].hasOnlyAir()
                                    && tickSections[tickIndex].getBlockState(8, 8, 8).is(Blocks.STONE),
                            "Random ticks must see the materialized target blocks");
                }
            }
            helper.assertTrue(found, "Expected random ticks to include the reextracted data-level target");
        } finally {
            runtime.removeView(viewId);
            runtime.tick();
            com.maxy.section.ColumnSections.clearPostProcessing(chunk, targetSectionY);
            level.setBlock(stonePos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(targetPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    private static boolean readThroughEnabled() {
        return Config.SECTION_LIFECYCLE_ENABLED.get() && Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get();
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
