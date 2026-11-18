package com.maxy.gametest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import javax.annotation.Nullable;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.SectionTicketType;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStorage;
import com.maxy.section.store.SectionStore;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionLoadOnAccessGameTests {
    private SectionLoadOnAccessGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void sugarcaneReadLoadsSupportSection(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!loadOnAccessEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2000);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 20;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        int baseX = chunkPos.getMinBlockX() + 4;
        int baseY = SectionPos.sectionToBlockCoord(sectionY) + 4;
        int baseZ = chunkPos.getMinBlockZ() + 4;
        BlockPos dirtPos = new BlockPos(baseX, baseY, baseZ);
        BlockPos waterPos = dirtPos.east();
        BlockPos canePos = dirtPos.above();
        UUID viewId = UUID.randomUUID();

        try {
            level.setBlock(dirtPos, Blocks.DIRT.defaultBlockState(), 3);
            level.setBlock(
                    waterPos,
                    Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, Boolean.TRUE),
                    3);
            level.setBlock(canePos, Blocks.SUGAR_CANE.defaultBlockState(), 3);

            runtime.updateView(viewId, sectionPos, 0);
            runtime.tick();
            runtime.removeView(viewId);
            awaitNoTickets(runtime, sectionPos);

            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the sugar cane section to be unloaded");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the unloaded section to stay an empty shell");

            BlockState dirt = level.getBlockState(dirtPos);
            BlockState cane = level.getBlockState(canePos);
            helper.assertTrue(dirt.is(Blocks.DIRT), "Expected the block read to restore the dirt support");
            helper.assertTrue(cane.is(Blocks.SUGAR_CANE), "Expected the block read to restore the sugar cane");
            helper.assertTrue(
                    cane.canSurvive(level, canePos),
                    "Expected the sugar cane to survive against the restored dirt/water support");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected reading the unloaded section to load it");
        } finally {
            level.setBlock(canePos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(waterPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(dirtPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.removeView(viewId);
            runtime.tick();
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void ladderAndButtonReadLoadsSupportSection(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!loadOnAccessEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos dormantChunkPos = reserveTestChunk(level, origin, 2100);
        ChunkPos activeChunkPos = new ChunkPos(dormantChunkPos.x + 1, dormantChunkPos.z);
        reserveChunk(level, activeChunkPos);
        LevelChunk dormantChunk = level.getChunk(dormantChunkPos.x, dormantChunkPos.z);
        level.getChunk(activeChunkPos.x, activeChunkPos.z);
        int sectionY = dormantChunk.getMaxSection() - 14;
        int dormantIndex = dormantChunk.getSectionIndexFromSectionY(sectionY);
        long dormantSectionPos = SectionPos.asLong(dormantChunkPos.x, sectionY, dormantChunkPos.z);
        long activeSectionPos = SectionPos.asLong(activeChunkPos.x, sectionY, activeChunkPos.z);
        int baseY = SectionPos.sectionToBlockCoord(sectionY) + 8;
        BlockPos ladderSupportPos = new BlockPos(dormantChunkPos.getMaxBlockX(), baseY, dormantChunkPos.getMinBlockZ() + 4);
        BlockPos buttonSupportPos = new BlockPos(dormantChunkPos.getMaxBlockX(), baseY, dormantChunkPos.getMinBlockZ() + 8);
        BlockPos ladderPos = ladderSupportPos.east();
        BlockPos buttonPos = buttonSupportPos.east();
        UUID viewId = UUID.randomUUID();

        try {
            level.setBlock(ladderSupportPos, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(buttonSupportPos, Blocks.STONE.defaultBlockState(), 3);

            runtime.updateView(viewId, activeSectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isActive(activeSectionPos), "Expected the adjacent section to be active");

            runtime.dematerializeSection(dormantSectionPos);
            helper.assertFalse(
                    runtime.isSectionLoaded(dormantSectionPos),
                    "Expected the support section to be unloaded");
            helper.assertTrue(
                    dormantChunk.getSection(dormantIndex).hasOnlyAir(),
                    "Expected the support section to stay an empty shell");
            helper.assertTrue(
                    runtime.isSectionLoaded(activeSectionPos),
                    "Expected the adjacent section to stay loaded");

            level.setBlock(
                    ladderPos,
                    Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST),
                    3);
            level.setBlock(
                    buttonPos,
                    Blocks.STONE_BUTTON.defaultBlockState().setValue(ButtonBlock.FACING, Direction.EAST),
                    3);

            BlockState ladder = level.getBlockState(ladderPos);
            BlockState button = level.getBlockState(buttonPos);
            helper.assertTrue(
                    level.getBlockState(ladderSupportPos).is(Blocks.STONE),
                    "Expected dormant read-through to expose the ladder support");
            helper.assertTrue(
                    level.getBlockState(buttonSupportPos).is(Blocks.STONE),
                    "Expected dormant read-through to expose the button support");
            helper.assertTrue(ladder.is(Blocks.LADDER), "Expected the ladder to stay placed");
            helper.assertTrue(button.is(Blocks.STONE_BUTTON), "Expected the button to stay placed");
            helper.assertTrue(
                    ladder.canSurvive(level, ladderPos),
                    "Expected the ladder to survive against the dormant support");
            helper.assertTrue(
                    button.canSurvive(level, buttonPos),
                    "Expected the button to survive against the dormant support");
            helper.assertTrue(
                    runtime.isSectionLoaded(dormantSectionPos),
                    "Expected support reads to load the unloaded section");
        } finally {
            level.setBlock(ladderPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(buttonPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(ladderSupportPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(buttonSupportPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.removeView(viewId);
            runtime.tick();
            runtime.getStore().delete(dormantSectionPos);
            runtime.getStore().delete(activeSectionPos);
            releaseTestChunk(level, dormantChunkPos);
            releaseChunk(level, activeChunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void sandDoesNotFallThroughLoadOnAccessSupport(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!loadOnAccessEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2200);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int supportSectionY = chunk.getMaxSection() - 16;
        int sandSectionY = supportSectionY + 1;
        long supportSectionPos = SectionPos.asLong(chunkPos.x, supportSectionY, chunkPos.z);
        long sandSectionPos = SectionPos.asLong(chunkPos.x, sandSectionY, chunkPos.z);
        int x = chunkPos.getMinBlockX() + 8;
        int z = chunkPos.getMinBlockZ() + 8;
        BlockPos supportPos = new BlockPos(x, SectionPos.sectionToBlockCoord(supportSectionY) + 15, z);
        BlockPos sandPos = supportPos.above();
        UUID viewId = UUID.randomUUID();

        level.setBlock(supportPos, Blocks.STONE.defaultBlockState(), 3);
        runtime.updateView(viewId, sandSectionPos, 0);
        runtime.tick();
        helper.assertTrue(runtime.isActive(sandSectionPos), "Expected the sand section to be active");
        helper.assertFalse(runtime.isActive(supportSectionPos), "Expected the support section to stay inactive");
        runtime.dematerializeSection(supportSectionPos);
        helper.assertFalse(
                runtime.isSectionLoaded(supportSectionPos),
                "Expected the support section to be unloaded");
        helper.assertTrue(
                runtime.isSectionLoaded(sandSectionPos),
                "Expected the sand section to stay loaded");
        level.setBlock(sandPos, Blocks.SAND.defaultBlockState(), 3);

        helper.runAfterDelay(10, () -> {
            try {
                helper.assertTrue(
                        level.getBlockState(supportPos).is(Blocks.STONE),
                        "Expected dormant read-through to expose the stone support");
                helper.assertTrue(
                        level.getBlockState(sandPos).is(Blocks.SAND),
                        "Expected the sand to stay on the dormant stone support");
                helper.assertFalse(
                        level.getBlockState(sandPos.below()).isAir(),
                        "Expected the block below the sand to stay non-air");
                helper.assertTrue(
                        runtime.isSectionLoaded(supportSectionPos),
                        "Expected the sand support read to load the unloaded section");
            } finally {
                level.setBlock(sandPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(supportPos, Blocks.AIR.defaultBlockState(), 3);
                runtime.removeView(viewId);
                runtime.tick();
                runtime.getStore().delete(supportSectionPos);
                runtime.getStore().delete(sandSectionPos);
                releaseTestChunk(level, chunkPos);
            }

            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void writeToUnloadedSectionMaterializes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!loadOnAccessEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2300);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 18;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos stonePos = new BlockPos(
                chunkPos.getMinBlockX() + 4,
                SectionPos.sectionToBlockCoord(sectionY) + 4,
                chunkPos.getMinBlockZ() + 4);
        BlockPos dirtPos = stonePos.offset(2, 0, 0);
        int localX = stonePos.getX() & 15;
        int localY = stonePos.getY() & 15;
        int localZ = stonePos.getZ() & 15;
        Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
        Holder<Biome> desert = biomeRegistry.getHolderOrThrow(Biomes.DESERT);
        Holder<Biome> previousBiome = null;

        try {
            level.setBlock(stonePos, Blocks.STONE.defaultBlockState(), 3);
            previousBiome = setSectionBiome(
                    chunk.getSection(index), localX >> 2, localY >> 2, localZ >> 2, desert);
            runtime.dematerializeSection(sectionPos);
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the test section to be unloaded before writing");

            SectionData stored = runtime.getStore().get(sectionPos);
            if (stored == null || stored.getSection() == null) {
                helper.fail("Expected the unloaded section to keep its stored payload");
                return;
            }

            helper.assertTrue(stored.getAccess() == null, "Unloaded section data must not keep a live access");
            helper.assertTrue(
                    stored.getSection().getBlockState(localX, localY, localZ).is(Blocks.STONE),
                    "Expected the stored section to keep the stone");
            helper.assertTrue(
                    stored.getSection()
                            .getNoiseBiome(localX >> 2, localY >> 2, localZ >> 2)
                            .is(Biomes.DESERT),
                    "Expected the stored section to keep the biome");

            level.setBlock(dirtPos, Blocks.DIRT.defaultBlockState(), 3);

            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected writing to load the unloaded section");
            helper.assertFalse(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the loaded section to hold real blocks");
            helper.assertTrue(
                    level.getBlockState(stonePos).is(Blocks.STONE),
                    "Expected the stored stone to survive loading");
            helper.assertTrue(
                    level.getBlockState(dirtPos).is(Blocks.DIRT),
                    "Expected the new dirt write to land in the loaded section");
            helper.assertTrue(
                    level.getNoiseBiome(
                            QuartPos.fromBlock(stonePos.getX()),
                            QuartPos.fromBlock(stonePos.getY()),
                            QuartPos.fromBlock(stonePos.getZ()))
                            .is(Biomes.DESERT),
                    "Expected loading to keep the stored biome");

            SectionData data = runtime.getStore().get(sectionPos);
            if (data == null) {
                helper.fail("Expected SectionStore to keep data for the loaded section");
                return;
            }

            helper.assertTrue(data.getAccess() != null, "Expected the loaded section to have a live access");
            helper.assertTrue(data.getSection() != null, "Expected the section data to keep its block payload");

            runtime.dematerializeSection(sectionPos);
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the section to unload again");
            helper.assertTrue(
                    level.getBlockState(stonePos).is(Blocks.STONE),
                    "Expected reading to keep the stone after re-unloading");
            helper.assertTrue(
                    level.getBlockState(dirtPos).is(Blocks.DIRT),
                    "Expected reading to keep the dirt after re-unloading");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected rereading to load the section again");
        } finally {
            level.setBlock(stonePos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(dirtPos, Blocks.AIR.defaultBlockState(), 3);
            if (previousBiome != null) {
                setSectionBiome(
                        chunk.getSection(index), localX >> 2, localY >> 2, localZ >> 2, previousBiome);
            }
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void loadOnAccessSurvivesStoreReload(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!loadOnAccessEnabled()) {
            helper.succeed();
            return;
        }

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2400);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 19;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos stonePos = new BlockPos(
                chunkPos.getMinBlockX() + 4,
                SectionPos.sectionToBlockCoord(sectionY) + 4,
                chunkPos.getMinBlockZ() + 4);
        BlockPos dirtPos = stonePos.offset(2, 0, 0);
        Path file = storage.fileFor(sectionPos);

        try {
            level.setBlock(stonePos, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(dirtPos, Blocks.DIRT.defaultBlockState(), 3);
            runtime.dematerializeSection(sectionPos);

            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the test section to be unloaded before saving");
            helper.assertTrue(
                    runtime.saveSectionsForChunk(chunk) > 0,
                    "Expected saveSectionsForChunk to persist the unloaded section");
            runtime.getStore().flush();
            helper.assertTrue(Files.isRegularFile(file), "Expected the unloaded section file at " + file);

            runtime.getStore().remove(sectionPos);
            helper.assertTrue(
                    runtime.getStore().get(sectionPos) == null,
                    "Expected the in-memory section entry to be dropped before reading");
            long loadsBefore = runtime.getStore().getStorageLoadCount();

            helper.assertTrue(
                    level.getBlockState(stonePos).is(Blocks.STONE),
                    "Expected the block read to load the stone from disk");
            helper.assertTrue(
                    level.getBlockState(dirtPos).is(Blocks.DIRT),
                    "Expected the block read to load the dirt from disk");

            SectionData loaded = runtime.getStore().get(sectionPos);
            if (loaded == null) {
                helper.fail("Expected the read to reload the section into SectionStore");
                return;
            }

            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the block read to load the file-backed section");
            helper.assertTrue(
                    runtime.getStore().getStorageLoadCount() == loadsBefore + 1,
                    "Expected the block read to load the section once from disk, got "
                            + (runtime.getStore().getStorageLoadCount() - loadsBefore) + " loads");
            helper.assertTrue(
                    loaded.getAccess() != null,
                    "Block reads must attach a live access to a file-loaded section");
            helper.assertTrue(
                    loaded.getSection() != null,
                    "Expected the file-loaded section to keep its block payload");
        } finally {
            level.setBlock(stonePos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(dirtPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void blockEntityReadFromUnloadedSectionMaterializes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!loadOnAccessEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2500);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 13;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos chestPos = new BlockPos(
                chunkPos.getMinBlockX() + 4,
                SectionPos.sectionToBlockCoord(sectionY) + 4,
                chunkPos.getMinBlockZ() + 4);

        try {
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            BlockEntity placed = chunk.getBlockEntity(chestPos);
            if (!(placed instanceof ChestBlockEntity chest)) {
                helper.fail("Expected a chest block entity at " + chestPos + ", got " + placed);
                return;
            }

            chest.setItem(0, new ItemStack(Items.DIAMOND, 5));
            chest.setChanged();

            runtime.dematerializeSection(sectionPos);
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the chest section to be unloaded");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the unloaded chest section to stay an empty shell");
            helper.assertFalse(
                    chunk.getBlockEntities().containsKey(chestPos),
                    "Expected dematerialization to move the chest out of the chunk");

            BlockEntity materialized = level.getBlockEntity(chestPos);
            if (!(materialized instanceof ChestBlockEntity materializedChest)) {
                helper.fail("Expected getBlockEntity to load the unloaded chest, got " + materialized);
                return;
            }

            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected getBlockEntity to load the unloaded section");
            helper.assertFalse(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the loaded section to hold the chest block");
            helper.assertTrue(
                    level.getBlockState(chestPos).is(Blocks.CHEST),
                    "Expected the block state and block entity to agree after loading");

            ItemStack stack = materializedChest.getItem(0);
            helper.assertTrue(
                    stack.is(Items.DIAMOND) && stack.getCount() == 5,
                    "Expected 5 diamonds after loading the unloaded chest, got " + stack);
        } finally {
            level.setBlock(chestPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void sugarcaneScheduledTickSurvivesReloadedSupport(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!loadOnAccessEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2600);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int supportSectionY = chunk.getMaxSection() - 16;
        int caneSectionY = supportSectionY + 1;
        long supportSectionPos = SectionPos.asLong(chunkPos.x, supportSectionY, chunkPos.z);
        long caneSectionPos = SectionPos.asLong(chunkPos.x, caneSectionY, chunkPos.z);
        int x = chunkPos.getMinBlockX() + 4;
        int z = chunkPos.getMinBlockZ() + 4;
        BlockPos dirtPos = new BlockPos(x, SectionPos.sectionToBlockCoord(supportSectionY) + 15, z);
        BlockPos waterPos = dirtPos.east();
        BlockPos canePos = dirtPos.above();
        UUID viewId = UUID.randomUUID();

        try {
            level.setBlock(dirtPos, Blocks.DIRT.defaultBlockState(), 3);
            level.setBlock(waterPos, Blocks.WATER.defaultBlockState(), 3);
            level.setBlock(canePos, Blocks.SUGAR_CANE.defaultBlockState(), 3);

            runtime.updateView(viewId, caneSectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isActive(caneSectionPos), "Expected the sugar cane section to be active");
            helper.assertFalse(runtime.isActive(supportSectionPos), "Expected the support section to stay inactive");

            runtime.dematerializeSection(supportSectionPos);
            helper.assertFalse(
                    runtime.isSectionLoaded(supportSectionPos),
                    "Expected the sugar cane support section to be unloaded");
            helper.assertTrue(
                    chunk.getSection(chunk.getSectionIndexFromSectionY(supportSectionY)).hasOnlyAir(),
                    "Expected the unloaded support section to stay an empty shell");

            BlockState cane = level.getBlockState(canePos);
            helper.assertTrue(cane.is(Blocks.SUGAR_CANE), "Expected the sugar cane to stay placed");
            helper.assertTrue(
                    level.getBlockState(dirtPos).is(Blocks.DIRT),
                    "Expected the block read to restore the dirt support");
            helper.assertTrue(
                    runtime.isSectionLoaded(supportSectionPos),
                    "Expected support reads to load the unloaded section");
            FluidState water = level.getFluidState(waterPos);
            helper.assertTrue(
                    water.is(Fluids.WATER) && water.isSource(),
                    "Expected the fluid read to restore the water source, got " + water);
            helper.assertTrue(
                    cane.canSurvive(level, canePos),
                    "Expected the sugar cane to survive against the restored dirt/water support");

            cane.tick(level, canePos, level.getRandom());

            helper.assertTrue(
                    level.getBlockState(canePos).is(Blocks.SUGAR_CANE),
                    "Expected the scheduled sugar cane tick to keep the cane alive");
            helper.assertTrue(
                    level.getBlockState(dirtPos).is(Blocks.DIRT),
                    "Expected the restored dirt support to survive the scheduled tick");
        } finally {
            level.setBlock(canePos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(waterPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(dirtPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.removeView(viewId);
            runtime.tick();
            runtime.getStore().delete(supportSectionPos);
            runtime.getStore().delete(caneSectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void redstoneAndFluidReadLoadsSupport(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!loadOnAccessEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2700);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int dormantSectionY = chunk.getMaxSection() - 17;
        int activeSectionY = dormantSectionY + 1;
        long dormantSectionPos = SectionPos.asLong(chunkPos.x, dormantSectionY, chunkPos.z);
        long activeSectionPos = SectionPos.asLong(chunkPos.x, activeSectionY, chunkPos.z);
        int x = chunkPos.getMinBlockX() + 6;
        int z = chunkPos.getMinBlockZ() + 6;
        BlockPos redstonePos = new BlockPos(x, SectionPos.sectionToBlockCoord(dormantSectionY) + 12, z);
        BlockPos waterPos = redstonePos.offset(2, 0, 0);
        BlockPos lampPos = new BlockPos(x, SectionPos.sectionToBlockCoord(activeSectionY) + 4, z);
        UUID viewId = UUID.randomUUID();

        try {
            level.setBlock(redstonePos, Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
            level.setBlock(waterPos, Blocks.WATER.defaultBlockState(), 3);
            level.setBlock(lampPos, Blocks.REDSTONE_LAMP.defaultBlockState(), 3);

            runtime.updateView(viewId, activeSectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isActive(activeSectionPos), "Expected the adjacent section to be active");
            helper.assertFalse(runtime.isActive(dormantSectionPos), "Expected the support section to stay inactive");

            runtime.dematerializeSection(dormantSectionPos);
            int dormantIndex = chunk.getSectionIndexFromSectionY(dormantSectionY);
            helper.assertFalse(
                    runtime.isSectionLoaded(dormantSectionPos),
                    "Expected the redstone/fluid section to be unloaded");
            helper.assertTrue(
                    chunk.getSection(dormantIndex).hasOnlyAir(),
                    "Expected the unloaded redstone/fluid section to stay an empty shell");

            BlockState redstone = level.getBlockState(redstonePos);
            helper.assertTrue(redstone.is(Blocks.REDSTONE_BLOCK), "Expected the block read to restore redstone");
            helper.assertTrue(redstone.isSignalSource(), "Expected the restored redstone block to stay a signal source");
            helper.assertTrue(
                    runtime.isSectionLoaded(dormantSectionPos),
                    "Expected the redstone read to load the unloaded section");

            FluidState fluid = level.getFluidState(waterPos);
            helper.assertTrue(
                    fluid.is(Fluids.WATER) && fluid.isSource(),
                    "Expected the fluid read to restore the water source, got " + fluid);
            helper.assertTrue(
                    level.getBlockState(waterPos).getFluidState().is(Fluids.WATER),
                    "Expected the restored water block state to keep its fluid state");
            helper.assertTrue(
                    level.getBlockState(lampPos).is(Blocks.REDSTONE_LAMP),
                    "Expected the adjacent active section to keep the lamp");
        } finally {
            level.setBlock(lampPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(waterPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(redstonePos, Blocks.AIR.defaultBlockState(), 3);
            runtime.removeView(viewId);
            runtime.tick();
            runtime.getStore().delete(dormantSectionPos);
            runtime.getStore().delete(activeSectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void heightmapMatchesLoadOnAccess(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!loadOnAccessEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2800);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 3;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        int x = chunkPos.getMinBlockX() + 10;
        int z = chunkPos.getMinBlockZ() + 10;
        BlockPos stonePos = new BlockPos(x, SectionPos.sectionToBlockCoord(sectionY) + 8, z);

        try {
            level.setBlock(stonePos, Blocks.STONE.defaultBlockState(), 3);

            int expectedHeight = stonePos.getY() + 1;
            int placedHeight = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            helper.assertTrue(
                    placedHeight == expectedHeight,
                    "Expected WORLD_SURFACE height " + expectedHeight + " after placing stone, got " + placedHeight);
            helper.assertTrue(
                    level.getBlockState(new BlockPos(x, placedHeight - 1, z)).is(Blocks.STONE),
                    "Expected the placed heightmap top to expose the stone");

            runtime.dematerializeSection(sectionPos);
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the heightmap test section to be unloaded");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the unloaded heightmap section to stay an empty shell");

            int unloadedHeight = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            helper.assertTrue(
                    unloadedHeight == expectedHeight,
                    "Expected unloaded WORLD_SURFACE height " + expectedHeight + ", got " + unloadedHeight);
            helper.assertTrue(
                    level.getBlockState(new BlockPos(x, unloadedHeight - 1, z)).is(Blocks.STONE),
                    "Expected the block read to restore the heightmap top stone");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the heightmap block read to load the section");
            helper.assertFalse(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the loaded heightmap section to hold the stone");

            int materializedHeight = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            helper.assertTrue(
                    materializedHeight == expectedHeight,
                    "Expected loaded WORLD_SURFACE height " + expectedHeight + ", got " + materializedHeight);
            helper.assertTrue(
                    level.getBlockState(new BlockPos(x, materializedHeight - 1, z)).is(Blocks.STONE),
                    "Expected the loaded section to keep the heightmap top stone");
        } finally {
            level.setBlock(stonePos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void missingSectionNegativeCache(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        SectionStore store = new SectionStore(storage);
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        long sectionPos = SectionPos.asLong(
                SectionPos.blockToSectionCoord(origin.getX()) + 9000,
                level.getMinSection() + 1,
                SectionPos.blockToSectionCoord(origin.getZ()) + 9000);

        try {
            helper.assertTrue(storage.delete(sectionPos), "Expected the stale section file cleanup to succeed");
            helper.assertFalse(
                    store.isKnownMissing(sectionPos),
                    "Expected a fresh SectionStore to start without negative cache entries");

            long loadsBefore = store.getStorageLoadCount();
            helper.assertTrue(store.load(sectionPos) == null, "Expected a missing section to load as null");
            long loadsAfterFirstMiss = store.getStorageLoadCount();
            helper.assertTrue(
                    loadsAfterFirstMiss == loadsBefore + 1,
                    "Expected the first miss to query storage, got "
                            + (loadsAfterFirstMiss - loadsBefore) + " queries");
            helper.assertTrue(store.load(sectionPos) == null, "Expected the cached miss to stay null");
            helper.assertTrue(
                    store.getStorageLoadCount() == loadsAfterFirstMiss,
                    "Expected the second miss to skip storage, got loads "
                            + loadsAfterFirstMiss + " -> " + store.getStorageLoadCount());

            LevelChunkSection section = new LevelChunkSection(biomes);
            section.setBlockState(1, 1, 1, Blocks.STONE.defaultBlockState());
            SectionData data = new SectionData(sectionPos, SectionStatus.FULL);
            data.setSection(section);
            store.put(data);
            helper.assertFalse(
                    store.isKnownMissing(sectionPos),
                    "Expected put to invalidate the negative cache entry");
            helper.assertTrue(store.save(sectionPos, true), "Expected the seeded section to save");
            helper.assertFalse(
                    store.isKnownMissing(sectionPos),
                    "Expected save to invalidate the negative cache entry");

            store.remove(sectionPos);
            SectionData loaded = store.load(sectionPos);
            if (loaded == null || loaded.getSection() == null) {
                helper.fail("Expected the saved section to load after the negative cache entry was cleared");
                return;
            }

            helper.assertTrue(
                    loaded.getSection().getBlockState(1, 1, 1).is(Blocks.STONE),
                    "Expected the reloaded section to contain the seeded stone");
            helper.assertFalse(
                    store.isKnownMissing(sectionPos),
                    "Expected a successful load to clear the negative cache entry");

            helper.assertTrue(store.delete(sectionPos), "Expected the seeded section file to delete");
            helper.assertTrue(
                    store.isKnownMissing(sectionPos),
                    "Expected delete to re-add the negative cache entry");
            helper.assertTrue(
                    store.load(sectionPos) == null,
                    "Expected a deleted section to load as null without querying storage");
        } finally {
            store.delete(sectionPos);
        }

        helper.succeed();
    }

    @Nullable
    private static Holder<Biome> setSectionBiome(
            LevelChunkSection section, int x, int y, int z, Holder<Biome> biome) {
        if (section.getBiomes() instanceof PalettedContainer<Holder<Biome>> container) {
            Holder<Biome> previous = container.get(x, y, z);
            container.set(x, y, z, biome);
            return previous;
        }

        return null;
    }

    private static boolean loadOnAccessEnabled() {
        return Config.SECTION_LIFECYCLE_ENABLED.get() && Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get();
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
        reserveChunk(level, chunkPos);
        return chunkPos;
    }

    private static void reserveChunk(ServerLevel level, ChunkPos chunkPos) {
        level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
        level.getChunk(chunkPos.x, chunkPos.z);
    }

    private static void releaseTestChunk(ServerLevel level, ChunkPos chunkPos) {
        releaseChunk(level, chunkPos);
    }

    private static void releaseChunk(ServerLevel level, ChunkPos chunkPos) {
        level.getChunkSource().removeRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
    }
}
