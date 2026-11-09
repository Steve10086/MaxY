package com.maxy.gametest;

import java.lang.reflect.Field;
import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionDistanceManager;
import com.maxy.section.SectionHolder;
import com.maxy.section.SectionLevel;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionTicketType;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionBlockTickingGameTests {
    private SectionBlockTickingGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void activeSectionIsBlockTicking(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 4100);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 3;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        long chunkKey = chunkPos.toLong();
        UUID viewId = UUID.randomUUID();

        try {
            runtime.updateView(viewId, sectionPos, 0);
            runtime.tick();

            helper.assertTrue(runtime.isActive(sectionPos), "Expected the section to be entity-active");
            helper.assertTrue(runtime.isBlockTicking(sectionPos), "Expected the active section to be block-ticking");
            helper.assertTrue(
                    runtime.isColumnBlockTicking(chunkKey),
                    "Expected the active column to be block-ticking");

            LevelChunkSection[] sections = runtime.getSectionsForRandomTick(chunk);
            helper.assertTrue(
                    sections.length == 1,
                    "Expected random ticks to include exactly the active source section, got " + sections.length);
            assertBlockTickingSections(helper, runtime, chunk, sections);
            boolean targetTicked = false;
            for (int tickIndex = 0; tickIndex < sections.length; tickIndex++) {
                if (sections[tickIndex] == chunk.getSection(index)) {
                    targetTicked = true;
                }
                helper.assertTrue(
                        runtime.getRandomTickSectionY(tickIndex) >= level.getMinSection()
                                && runtime.getRandomTickSectionY(tickIndex) < level.getMaxSection(),
                        "Random tick section Y must stay inside the level height");
            }
            helper.assertTrue(
                    targetTicked,
                    "Expected random ticks to include the active chunk section at Y " + sectionY);
        } finally {
            runtime.removeView(viewId);
            awaitNoTickets(runtime, sectionPos);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void blockTickingOnlyHolderDoesNotBecomeEntityActive(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 4200);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 5;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        long chunkKey = chunkPos.toLong();
        SectionHolder holder = null;
        SectionDistanceManager distanceManager = null;

        try {
            holder = runtime.ensureSection(sectionPos, FullSectionStatus.BLOCK_TICKING);
            holder.acquireReference();
            distanceManager = distanceManager(runtime);
            distanceManager.addTicket(
                    SectionTicketType.ACTIVE,
                    sectionPos,
                    SectionLevel.BLOCK_TICKING_LEVEL,
                    sectionPos);

            runtime.tick();

            helper.assertTrue(
                    holder.isFullStatusAtLeast(FullSectionStatus.BLOCK_TICKING),
                    "Expected the holder to satisfy BLOCK_TICKING, got " + holder.getFullStatus());
            helper.assertFalse(
                    holder.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING),
                    "Expected the test holder to stay below ENTITY_TICKING");
            helper.assertTrue(runtime.isBlockTicking(sectionPos), "Expected the block-only holder to block-tick");
            helper.assertTrue(
                    runtime.isColumnBlockTicking(chunkKey),
                    "Expected the block-only holder to mark its column block-ticking");
            helper.assertFalse(runtime.isActive(sectionPos), "A block-only holder must not be entity-active");
            helper.assertFalse(runtime.isColumnActive(chunkKey), "A block-only column must not be entity-active");
            helper.assertFalse(
                    runtime.getActiveSections().contains(sectionPos),
                    "A block-only holder must not appear in the entity-active section set");

            LevelChunkSection[] sections = runtime.getSectionsForRandomTick(chunk);
            helper.assertTrue(
                    sections.length == 1,
                    "Expected random ticks to use the block-ticking holder section, got " + sections.length);
            helper.assertTrue(
                    sections[0] == chunk.getSection(index),
                    "Expected random ticks to use the block-only chunk section");
            helper.assertTrue(
                    runtime.getRandomTickSectionY(0) == sectionY,
                    "Expected random tick section Y to be " + sectionY
                            + ", got " + runtime.getRandomTickSectionY(0));

            for (int tick = 0; tick < 4; tick++) {
                runtime.tick();
            }
            helper.assertTrue(
                    runtime.isBlockTicking(sectionPos),
                    "Expected the block-only holder to stay block-ticking across subsequent ticks");
            helper.assertTrue(
                    runtime.isColumnBlockTicking(chunkKey),
                    "Expected the block-only column to stay block-ticking across subsequent ticks");
            helper.assertFalse(
                    runtime.isActive(sectionPos),
                    "Expected the block-only holder to stay entity-inactive across subsequent ticks");
        } finally {
            if (holder != null) {
                holder.releaseReference();
            }
            if (distanceManager != null) {
                distanceManager.removeAllTickets(sectionPos);
            }
            for (int tick = 0; tick < 3; tick++) {
                runtime.tick();
            }
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void randomTickChangesBlocksOnlyInBlockTickingSections(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 4300);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int blockTickingSectionY = chunk.getMaxSection() - 10;
        int viewOnlySectionY = blockTickingSectionY + 2;
        long blockTickingSection = SectionPos.asLong(chunkPos.x, blockTickingSectionY, chunkPos.z);
        long viewOnlySection = SectionPos.asLong(chunkPos.x, viewOnlySectionY, chunkPos.z);
        UUID viewId = UUID.randomUUID();

        BlockPos tickingBase = new BlockPos(
                chunk.getPos().getMinBlockX() + 4,
                SectionPos.sectionToBlockCoord(blockTickingSectionY) + 4,
                chunk.getPos().getMinBlockZ() + 4);
        BlockPos viewOnlyBase = new BlockPos(
                chunk.getPos().getMinBlockX() + 9,
                SectionPos.sectionToBlockCoord(viewOnlySectionY) + 4,
                chunk.getPos().getMinBlockZ() + 9);
        BlockPos tickingCane = tickingBase.above();
        BlockPos viewOnlyCane = viewOnlyBase.above();

        try {
            runtime.updateView(
                    viewId,
                    SectionPos.asLong(chunkPos.x, blockTickingSectionY, chunkPos.z),
                    3,
                    0);
            runtime.tick();

            helper.assertTrue(
                    runtime.isBlockTicking(blockTickingSection),
                    "Expected the center section to be block-ticking");
            helper.assertFalse(
                    runtime.isBlockTicking(viewOnlySection),
                    "Expected the +2 section to be view-only, not block-ticking");

            placeSugarCane(level, tickingBase, tickingCane);
            placeSugarCane(level, viewOnlyBase, viewOnlyCane);
            helper.assertTrue(
                    level.getBlockState(tickingCane).is(Blocks.SUGAR_CANE),
                    "Expected the block-ticking sugar cane to be placed");
            helper.assertTrue(
                    level.getBlockState(viewOnlyCane).is(Blocks.SUGAR_CANE),
                    "Expected the view-only sugar cane to be placed");

            level.tickChunk(chunk, 100000);

            helper.assertTrue(
                    level.getBlockState(tickingCane.above()).is(Blocks.SUGAR_CANE),
                    "Expected a real random tick to grow sugar cane in the block-ticking section");
            helper.assertTrue(
                    level.getBlockState(viewOnlyCane).getValue(SugarCaneBlock.AGE) == 0
                            && level.getBlockState(viewOnlyCane.above()).isAir(),
                    "View-only sugar cane must not receive random ticks");
        } finally {
            level.setBlock(tickingBase, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(viewOnlyBase, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(tickingBase.offset(1, 0, 0), Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(viewOnlyBase.offset(1, 0, 0), Blocks.AIR.defaultBlockState(), 3);
            runtime.removeView(viewId);
            awaitNoTickets(runtime, blockTickingSection);
            runtime.getStore().delete(blockTickingSection);
            runtime.getStore().delete(viewOnlySection);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void blockEntityTicksAndPersistsInventoryInBlockTickingSection(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 4400);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 10;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos chestPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 4,
                chunk.getPos().getMinBlockZ() + 8);
        BlockPos hopperPos = chestPos.above();
        UUID viewId = UUID.randomUUID();
        boolean forced = false;

        try {
            forced = level.setChunkForced(chunkPos.x, chunkPos.z, true);
            helper.assertTrue(forced, "Expected the test chunk to be forced");
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            level.setBlock(hopperPos, Blocks.HOPPER.defaultBlockState(), 3);
            BlockEntity hopperEntity = level.getBlockEntity(hopperPos);
            if (!(hopperEntity instanceof HopperBlockEntity hopper)) {
                helper.fail("Expected a hopper block entity at " + hopperPos);
                return;
            }
            hopper.setItem(0, new ItemStack(Items.DIAMOND));

            runtime.updateView(viewId, sectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isBlockTicking(sectionPos), "Expected the hopper section to block-tick");

            helper.runAfterDelay(40, () -> {
                try {
                    helper.assertTrue(
                            hopper.getItem(0).isEmpty(),
                            "Expected the block-ticking hopper to move its item");
                    helper.assertTrue(
                            chestContents(level, chestPos).is(Items.DIAMOND),
                            "Expected the hopper to transfer a diamond into the chest");

                    runtime.removeView(viewId);
                    awaitNoTickets(runtime, sectionPos);
                    runtime.updateView(viewId, sectionPos, 0);
                    runtime.tick();
                    helper.assertTrue(
                            chestContents(level, chestPos).is(Items.DIAMOND),
                            "Expected the chest inventory to survive section unload/reload");
                } finally {
                    level.setBlock(hopperPos, Blocks.AIR.defaultBlockState(), 3);
                    level.setBlock(chestPos, Blocks.AIR.defaultBlockState(), 3);
                    runtime.removeView(viewId);
                    runtime.tick();
                    runtime.getStore().delete(sectionPos);
                    releaseTestChunk(level, chunkPos);
                    level.setChunkForced(chunkPos.x, chunkPos.z, false);
                }

                helper.succeed();
            });
        } catch (RuntimeException exception) {
            level.setBlock(hopperPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(chestPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.removeView(viewId);
            runtime.tick();
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
            if (forced) {
                level.setChunkForced(chunkPos.x, chunkPos.z, false);
            }
            throw exception;
        }
    }

    private static ItemStack chestContents(ServerLevel level, BlockPos pos) {
        BlockEntity entity = level.getBlockEntity(pos);
        if (!(entity instanceof ChestBlockEntity chest)) {
            return ItemStack.EMPTY;
        }

        return chest.getItem(0);
    }

    private static void placeSugarCane(ServerLevel level, BlockPos base, BlockPos cane) {
        level.setBlock(base, Blocks.DIRT.defaultBlockState(), 3);
        level.setBlock(base.offset(1, 0, 0), Blocks.WATER.defaultBlockState(), 3);
        level.setBlock(cane, Blocks.SUGAR_CANE.defaultBlockState(), 3);
    }

    private static void assertBlockTickingSections(
            GameTestHelper helper,
            SectionRuntime runtime,
            LevelChunk chunk,
            LevelChunkSection[] sections) {
        for (int index = 0; index < sections.length; index++) {
            int sectionY = runtime.getRandomTickSectionY(index);
            long sectionPos = SectionPos.asLong(chunk.getPos().x, sectionY, chunk.getPos().z);
            SectionHolder holder = runtime.getSectionHolder(sectionPos);
            helper.assertTrue(
                    holder != null && holder.isFullStatusAtLeast(FullSectionStatus.BLOCK_TICKING),
                    "Random tick section " + sectionY + " must come from a block-ticking holder row");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Random tick section " + sectionY + " must be materialized, not an empty shell");
            int sectionIndex = chunk.getSectionIndexFromSectionY(sectionY);
            helper.assertTrue(
                    sectionIndex >= 0 && sections[index] == chunk.getSection(sectionIndex),
                    "Random ticks must use the live LevelChunkSection at " + sectionY);
        }
    }

    private static SectionDistanceManager distanceManager(SectionRuntime runtime) {
        try {
            Field field = SectionRuntime.class.getDeclaredField("distanceManager");
            field.setAccessible(true);
            return (SectionDistanceManager) field.get(runtime);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Unable to access SectionRuntime.distanceManager", exception);
        }
    }

    private static void awaitNoTickets(SectionRuntime runtime, long sectionPos) {
        for (int attempt = 0; attempt < SectionTicketType.ACCESS.timeout() + 5 && runtime.getTicketCount(sectionPos) > 0; attempt++) {
            runtime.tick();
        }
        runtime.tick();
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
