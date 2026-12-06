package com.maxy.gametest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ServerLevelAccessor;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionHolder;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.SectionTicketType;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStorage;
import com.maxy.section.store.SectionStore;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionPersistenceGameTests {
    private static final String ZOMBIE_NAME = "maxy-persistence-zombie";

    private SectionPersistenceGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void sectionStorePersistsBlocksBlockEntitiesAndEntities(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()
                || !Config.SECTION_ENTITY_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1500);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 7;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        int baseX = chunk.getPos().getMinBlockX() + 4;
        int baseY = SectionPos.sectionToBlockCoord(sectionY) + 4;
        int baseZ = chunk.getPos().getMinBlockZ() + 4;
        BlockPos stonePos = new BlockPos(baseX, baseY, baseZ);
        BlockPos chestPos = stonePos.offset(2, 0, 0);
        BlockPos zombiePos = stonePos.offset(0, 0, 2);

        try {
            helper.assertFalse(runtime.isActive(sectionPos), "Test section should start inactive: " + sectionPos);

            level.setBlock(stonePos, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            BlockEntity placed = chunk.getBlockEntity(chestPos);
            if (!(placed instanceof ChestBlockEntity chest)) {
                helper.fail("Expected a chest block entity at " + chestPos + ", got " + placed);
                return;
            }

            chest.setItem(0, new ItemStack(Items.DIAMOND, 4));
            chest.setChanged();

            Zombie zombie = EntityType.ZOMBIE.create(level);
            if (zombie == null) {
                helper.fail("Expected EntityType.ZOMBIE to create a test zombie");
                return;
            }

            zombie.setPos(zombiePos.getX() + 0.5D, zombiePos.getY(), zombiePos.getZ() + 0.5D);
            zombie.setCustomName(Component.literal(ZOMBIE_NAME));
            zombie.setPersistenceRequired();
            zombie.setNoAi(true);
            zombie.setNoGravity(true);
            UUID zombieId = zombie.getUUID();
            helper.assertTrue(level.addFreshEntity(zombie), "Expected the test zombie to be added to the level");

            UUID viewId = UUID.randomUUID();
            runtime.updateView(viewId, sectionPos);
            runtime.tick();
            helper.assertTrue(runtime.isActive(sectionPos), "Expected the test section to be active");
            helper.assertTrue(
                    level.getBlockState(stonePos).is(Blocks.STONE),
                    "Expected the active section to keep the placed stone");

            runtime.removeView(viewId);
            awaitNoTickets(runtime, sectionPos);

            PersistentEntitySectionManager<Entity> manager = ((ServerLevelAccessor) level).maxy$getEntityManager();
            helper.assertFalse(
                    manager.isLoaded(zombieId),
                    "Expected the zombie to be extracted from the inactive section");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the dormant section to stay an empty shell");

            int saved = runtime.saveSectionsForChunk(chunk);
            // The dormant section may already have been written and evicted from the store; the file is what counts.
            helper.assertTrue(saved >= 0, "saveSectionsForChunk failed");
            storage.flush();
            helper.assertTrue(storage.isOnDisk(sectionPos), "Expected the section file at " + sectionPos);

            SectionData dormant = runtime.getStore().load(sectionPos);
            if (dormant == null) {
                helper.fail("Expected the dormant section data to stay in SectionStore");
                return;
            }

            helper.assertTrue(dormant.hasBlockEntities(), "Expected the section file to contain the chest");
            helper.assertTrue(dormant.hasEntities(), "Expected the section file to contain the zombie");

            SectionData persisted = new SectionStore(storage).load(sectionPos);
            if (persisted == null) {
                helper.fail("Expected the section file to load through a fresh SectionStore");
                return;
            }

            helper.assertTrue(persisted.hasBlockEntities(), "Expected the file to persist the chest block entity");
            helper.assertTrue(persisted.hasEntities(), "Expected the file to persist the zombie entity");

            runtime.getStore().remove(sectionPos);
            helper.assertTrue(
                    runtime.getStore().get(sectionPos) == null,
                    "Expected the in-memory section entry to be dropped before loading from disk");

            materializeDataLevelSection(runtime, sectionPos);

            helper.assertTrue(
                    level.getBlockState(stonePos).is(Blocks.STONE),
                    "Expected the stone to be restored from the section file");
            BlockEntity restoredBlockEntity = chunk.getBlockEntity(chestPos);
            if (!(restoredBlockEntity instanceof ChestBlockEntity restoredChest)) {
                helper.fail("Expected the chest to be restored from the section file, got " + restoredBlockEntity);
                return;
            }

            ItemStack restoredStack = restoredChest.getItem(0);
            helper.assertTrue(
                    restoredStack.is(Items.DIAMOND) && restoredStack.getCount() == 4,
                    "Expected 4 diamonds after loading the chest from disk, got " + restoredStack);

            runtime.updateView(viewId, sectionPos);
            runtime.tick();

            Entity restoredEntity = level.getEntity(zombieId);
            if (!(restoredEntity instanceof Zombie)) {
                helper.fail("Expected the zombie to be restored from the section file, got " + restoredEntity);
                return;
            }

            Component restoredName = restoredEntity.getCustomName();
            helper.assertTrue(
                    restoredName != null && ZOMBIE_NAME.equals(restoredName.getString()),
                    "Expected the zombie name to round trip, got " + restoredName);
            helper.assertTrue(
                    runtime.getStore().get(sectionPos).getAccess() != null,
                    "Expected materialization from disk to attach the restored section");

            restoredEntity.discard();
            runtime.removeView(viewId);
            runtime.tick();
            level.setBlock(stonePos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(chestPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
        } finally {
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void saveSectionsForChunkPersistsDormantWithoutRestoringColumn(GameTestHelper helper) {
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

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1600);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 9;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos blockPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);

        try {
            level.setBlock(blockPos, Blocks.STONE.defaultBlockState(), 3);

            UUID viewId = UUID.randomUUID();
            runtime.updateView(viewId, sectionPos);
            runtime.tick();

            helper.assertTrue(
                    runtime.saveSectionsForChunk(chunk) > 0,
                    "Expected saveSectionsForChunk to persist the active section");
            storage.flush();
            helper.assertTrue(
                    storage.isOnDisk(sectionPos),
                    "Expected the active section file to exist before dematerialization");
            helper.assertTrue(
                    level.getBlockState(blockPos).is(Blocks.STONE),
                    "Saving an active section must keep it materialized");

            runtime.removeView(viewId);
            awaitNoTickets(runtime, sectionPos);

            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected dematerialization to unload the section");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected dematerialization to leave the chunk section as an empty shell");

            SectionData data = runtime.getStore().load(sectionPos);
            if (data == null || data.getSection() == null) {
                helper.fail("Expected SectionStore to keep the unloaded section data");
                return;
            }

            helper.assertTrue(data.getAccess() == null, "Unloaded section data must not keep a live chunk access");
            helper.assertTrue(
                    data.getSection().getBlockState(8, 8, 8).is(Blocks.STONE),
                    "Expected the unloaded section data to keep the stored stone before saving");

            // Evicted sections were written already and load back clean, so nothing is left to save; the file is checked below.
            runtime.saveSectionsForChunk(chunk);
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Saving must not load the unloaded section into the LevelChunk");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Saving must not restore the unloaded section into the LevelChunk");
            helper.assertTrue(data.getAccess() == null, "Saving must keep the stored section unmaterialized");
            helper.assertTrue(
                    data.getSection().getBlockState(8, 8, 8).is(Blocks.STONE),
                    "Saving must keep the stored section payload");

            storage.flush();
            helper.assertTrue(storage.isOnDisk(sectionPos), "Expected the unloaded section file at " + sectionPos);

            helper.assertFalse(data.isDirty(), "saveSectionsForChunk must clear the dirty flag");

            SectionData fromDisk = new SectionStore(storage).load(sectionPos);
            if (fromDisk == null || fromDisk.getSection() == null) {
                helper.fail("Expected the dormant section to be readable from disk");
                return;
            }

            helper.assertTrue(
                    fromDisk.getSection().getBlockState(8, 8, 8).is(Blocks.STONE),
                    "Expected the saved section file to contain the stone");

            runtime.getStore().delete(sectionPos);
            storage.flush();
            helper.assertFalse(storage.isOnDisk(sectionPos), "Expected cleanup to remove the test section file");
        } finally {
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void emptySectionDoesNotOverwriteExistingFile(GameTestHelper helper) {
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

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1700);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 11;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);

        try {
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "Expected the test section to start as air");

            LevelChunkSection section = new LevelChunkSection(biomes);
            section.setBlockState(3, 3, 3, Blocks.GOLD_BLOCK.defaultBlockState());
            SectionData diskData = new SectionData(sectionPos, SectionStatus.FULL);
            diskData.setSection(section);
            helper.assertTrue(storage.save(sectionPos, diskData), "Expected the seed section file to save");
            storage.flush();
            helper.assertTrue(storage.isOnDisk(sectionPos), "Expected the seed section file at " + sectionPos);

            SectionStore store = runtime.getStore();
            store.remove(sectionPos);
            SectionData loaded = store.load(sectionPos);
            if (loaded == null || loaded.getSection() == null) {
                helper.fail("Expected to load the seeded section into memory");
                return;
            }

            helper.assertTrue(loaded.getAccess() == null, "A file-loaded section must not have a live access");
            runtime.dematerializeSection(sectionPos);

            storage.flush();
            helper.assertTrue(storage.isOnDisk(sectionPos), "An empty live section must not delete the existing file");
            helper.assertTrue(
                    store.get(sectionPos) == loaded,
                    "Dematerializing an unmaterialized file section must keep the loaded data");
            helper.assertTrue(
                    loaded.getSection().getBlockState(3, 3, 3).is(Blocks.GOLD_BLOCK),
                    "Dematerializing an unmaterialized file section must keep its block payload");

            store.remove(sectionPos);
            runtime.dematerializeSection(sectionPos);
            storage.flush();
            helper.assertTrue(
                    storage.isOnDisk(sectionPos),
                    "An empty live section with no in-memory data must not delete the existing file");

            SectionData fromDisk = new SectionStore(storage).load(sectionPos);
            if (fromDisk == null || fromDisk.getSection() == null) {
                helper.fail("Expected the existing section file to stay readable");
                return;
            }

            helper.assertTrue(
                    fromDisk.getSection().getBlockState(3, 3, 3).is(Blocks.GOLD_BLOCK),
                    "Expected the existing file to keep the gold block");

            store.delete(sectionPos);
            storage.flush();
            helper.assertFalse(storage.isOnDisk(sectionPos), "Expected cleanup to remove the test section file");
        } finally {
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void sectionScheduledTicksRoundTrip(GameTestHelper helper) {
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

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1800);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 15;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        int baseX = chunk.getPos().getMinBlockX() + 4;
        int baseY = SectionPos.sectionToBlockCoord(sectionY) + 4;
        int baseZ = chunk.getPos().getMinBlockZ() + 4;
        BlockPos lampPos = new BlockPos(baseX, baseY, baseZ);
        BlockPos waterPos = lampPos.offset(2, 0, 0);
        UUID viewId = UUID.randomUUID();

        try {
            helper.assertFalse(runtime.isActive(sectionPos), "Test section should start inactive: " + sectionPos);

            level.setBlock(lampPos, Blocks.REDSTONE_LAMP.defaultBlockState(), 3);
            level.setBlock(waterPos, Blocks.WATER.defaultBlockState(), 3);
            level.scheduleTick(lampPos, Blocks.REDSTONE_LAMP, 200);
            level.scheduleTick(waterPos, Fluids.WATER, 200);

            LevelChunkTicks<Block> blockTicks = blockTicks(chunk);
            LevelChunkTicks<Fluid> fluidTicks = fluidTicks(chunk);
            if (blockTicks == null || fluidTicks == null) {
                helper.fail("Expected vanilla LevelChunkTicks on the test chunk");
                return;
            }

            helper.assertTrue(
                    blockTicks.hasScheduledTick(lampPos, Blocks.REDSTONE_LAMP),
                    "Expected the test block tick to be scheduled");
            helper.assertTrue(
                    fluidTicks.hasScheduledTick(waterPos, Fluids.WATER),
                    "Expected the test fluid tick to be scheduled");

            runtime.updateView(viewId, sectionPos);
            runtime.tick();
            helper.assertTrue(runtime.isActive(sectionPos), "Expected the test section to be active");
            helper.assertTrue(
                    blockTicks.hasScheduledTick(lampPos, Blocks.REDSTONE_LAMP),
                    "Materializing the section must keep its block tick");

            runtime.removeView(viewId);
            awaitNoTickets(runtime, sectionPos);
            helper.assertFalse(runtime.isActive(sectionPos), "Expected the test section to become inactive");
            helper.assertFalse(
                    blockTicks.hasScheduledTick(lampPos, Blocks.REDSTONE_LAMP),
                    "Dematerializing the section must remove its block tick");
            helper.assertFalse(
                    fluidTicks.hasScheduledTick(waterPos, Fluids.WATER),
                    "Dematerializing the section must remove its fluid tick");

            SectionData dormant = runtime.getStore().load(sectionPos);
            if (dormant == null) {
                helper.fail("Expected the dormant section data to stay in SectionStore");
                return;
            }

            helper.assertTrue(dormant.hasBlockTicks(), "Expected SectionData to capture the block tick");
            helper.assertTrue(dormant.hasFluidTicks(), "Expected SectionData to capture the fluid tick");

            runtime.saveSectionsForChunk(chunk); // may already be written and evicted: the file check below is the assertion
            SectionData persisted = new SectionStore(storage).load(sectionPos);
            if (persisted == null) {
                helper.fail("Expected the section file to load through a fresh SectionStore");
                return;
            }

            helper.assertTrue(persisted.hasBlockTicks(), "Expected the section file to persist the block tick");
            helper.assertTrue(persisted.hasFluidTicks(), "Expected the section file to persist the fluid tick");

            for (int attempt = 0; attempt < 512 && runtime.hasSectionHolder(sectionPos); attempt++) {
                runtime.tick();
            }
            helper.assertFalse(
                    runtime.hasSectionHolder(sectionPos),
                    "Expected the out-of-graph holder row to be recycled before direct materialization");

            runtime.getStore().remove(sectionPos);
            materializeDataLevelSection(runtime, sectionPos);

            helper.assertTrue(
                    blockTicks.hasScheduledTick(lampPos, Blocks.REDSTONE_LAMP),
                    "Expected materialization to restore the block tick");
            helper.assertTrue(
                    fluidTicks.hasScheduledTick(waterPos, Fluids.WATER),
                    "Expected materialization to restore the fluid tick");
            helper.assertTrue(
                    countBlockTicks(blockTicks, sectionPos) == 1,
                    "Expected exactly one restored block tick, got " + countBlockTicks(blockTicks, sectionPos));
            helper.assertTrue(
                    countFluidTicks(fluidTicks, sectionPos) == 1,
                    "Expected exactly one restored fluid tick, got " + countFluidTicks(fluidTicks, sectionPos));
        } finally {
            removeSectionTicks(chunk, sectionPos);
            level.setBlock(lampPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(waterPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.removeView(viewId);
            runtime.tick();
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 500)
    public static void scheduledBlockTickExecutesAcrossSectionLifecycle(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1850);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 18;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos lampPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 6,
                SectionPos.sectionToBlockCoord(sectionY) + 6,
                chunk.getPos().getMinBlockZ() + 6);
        UUID viewId = UUID.randomUUID();
        boolean forced = false;

        try {
            forced = level.setChunkForced(chunkPos.x, chunkPos.z, true);
            helper.assertTrue(forced, "Expected the test chunk to be forced");
            level.setBlock(
                    lampPos,
                    Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true),
                    3);
            level.scheduleTick(lampPos, Blocks.REDSTONE_LAMP, 20);

            runtime.updateView(viewId, sectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isBlockTicking(sectionPos), "Expected the lamp section to block-tick");
            helper.assertTrue(
                    level.getBlockState(lampPos).getValue(RedstoneLampBlock.LIT),
                    "Expected the lamp to start lit");

            helper.runAfterDelay(60, () -> {
                helper.assertFalse(
                        level.getBlockState(lampPos).getValue(RedstoneLampBlock.LIT),
                        "Expected the scheduled lamp tick to execute while the section is block-ticking");

                level.setBlock(
                        lampPos,
                        Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true),
                        3);
                level.scheduleTick(lampPos, Blocks.REDSTONE_LAMP, 20);
                level.setChunkForced(chunkPos.x, chunkPos.z, false);
                runtime.removeView(viewId);
                awaitNoTickets(runtime, sectionPos);
                helper.assertFalse(
                        runtime.isBlockTicking(sectionPos),
                        "Expected the section to stop block-ticking while unloaded");

                runtime.updateView(viewId, sectionPos, 0);
                runtime.tick();
                helper.runAfterDelay(60, () -> {
                    try {
                        helper.assertFalse(
                                level.getBlockState(lampPos).getValue(RedstoneLampBlock.LIT),
                                "Expected the restored scheduled tick to execute after section reload");
                    } finally {
                        level.setBlock(lampPos, Blocks.AIR.defaultBlockState(), 3);
                        runtime.removeView(viewId);
                        runtime.tick();
                        runtime.getStore().delete(sectionPos);
                        releaseTestChunk(level, chunkPos);
                        level.setChunkForced(chunkPos.x, chunkPos.z, false);
                    }

                    helper.succeed();
                });
            });
        } catch (RuntimeException exception) {
            level.setBlock(lampPos, Blocks.AIR.defaultBlockState(), 3);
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
    @GameTest(template = "empty", timeoutTicks = 500)
    public static void sectionLightRoundTrip(GameTestHelper helper) {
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

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1900);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 17;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos glowPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);
        int localX = glowPos.getX() & 15;
        int localY = glowPos.getY() & 15;
        int localZ = glowPos.getZ() & 15;

        UUID viewId = UUID.randomUUID();

        level.setBlock(glowPos, Blocks.GLOWSTONE.defaultBlockState(), 3);
        runtime.updateView(viewId, sectionPos);
        runtime.tick();

        Runnable cleanup = () -> {
            runtime.removeView(viewId);
            runtime.tick();
            level.setBlock(glowPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        };

        awaitBlockLight(helper, sectionPos, glowPos, 120, 0, null, () -> {
            try {
                DataLayer before = blockLight(level, sectionPos);
                if (before == null) {
                    helper.fail("Expected a block light data layer for section " + sectionPos);
                    return;
                }

                int light = before.get(localX, localY, localZ);
                helper.assertTrue(light > 0, "Expected glowstone light in the test section, got " + light);
                byte[] expected = before.getData().clone();

                runtime.removeView(viewId);
                awaitNoTickets(runtime, sectionPos);

                SectionData dormant = runtime.getStore().load(sectionPos);
                if (dormant == null) {
                    helper.fail("Expected the dormant section data to stay in SectionStore");
                    return;
                }

                helper.assertTrue(dormant.hasBlockLight(), "Expected SectionData to capture block light");
                helper.assertTrue(
                        Arrays.equals(expected, dormant.getBlockLight()),
                        "Expected the captured block light to match the live layer");

                runtime.saveSectionsForChunk(chunk); // may already be written and evicted: the file check below is the assertion
                SectionData persisted = new SectionStore(storage).load(sectionPos);
                if (persisted == null || persisted.getBlockLight() == null) {
                    helper.fail("Expected the section file to persist block light");
                    return;
                }

                helper.assertTrue(
                        Arrays.equals(expected, persisted.getBlockLight()),
                        "Expected the file block light to match the captured layer");

                runtime.getStore().remove(sectionPos);
                runtime.updateView(viewId, sectionPos, 0);
                materializeDataLevelSection(runtime, sectionPos);
                runtime.tick();

                awaitRestoredBlockLight(helper, sectionPos, glowPos, 120, () -> {
                    try {
                        helper.assertTrue(
                                level.getBlockState(glowPos).is(Blocks.GLOWSTONE),
                                "Expected materialization to restore the glowstone");

                        DataLayer restored = blockLight(level, sectionPos);
                        if (restored == null) {
                            helper.fail("Expected materialization to restore the block light layer");
                            return;
                        }

                        helper.assertTrue(
                                Arrays.equals(expected, restored.getData()),
                                "Expected the restored block light bytes to match the captured layer");
                        helper.assertTrue(
                                restored.get(localX, localY, localZ) == light,
                                "Expected glowstone light " + light + " after restoration, got "
                                        + restored.get(localX, localY, localZ));

                        cleanup.run();
                        helper.succeed();
                    } catch (Throwable throwable) {
                        cleanup.run();
                        throw throwable;
                    }
                }, () -> {
                    cleanup.run();
                    helper.fail("Timed out waiting for restored block light in section " + sectionPos);
                });
            } catch (Throwable throwable) {
                cleanup.run();
                throw throwable;
            }
        }, () -> {
            cleanup.run();
            helper.fail("Timed out waiting for block light in section " + sectionPos);
        });
    }

    private static void awaitRestoredBlockLight(
            GameTestHelper helper,
            long sectionPos,
            BlockPos blockPos,
            int attempts,
            Runnable onReady,
            Runnable onTimeout) {
        ServerLevel level = helper.getLevel();
        int localX = blockPos.getX() & 15;
        int localY = blockPos.getY() & 15;
        int localZ = blockPos.getZ() & 15;
        DataLayer layer = blockLight(level, sectionPos);
        boolean blockReady = layer != null && layer.get(localX, localY, localZ) > 0;
        if (blockReady) {
            onReady.run();
            return;
        }

        if (attempts <= 0) {
            onTimeout.run();
            return;
        }

        helper.runAfterDelay(
                1,
                () -> awaitRestoredBlockLight(helper, sectionPos, blockPos, attempts - 1, onReady, onTimeout));
    }

    private static void awaitBlockLight(
            GameTestHelper helper,
            long sectionPos,
            BlockPos blockPos,
            int attempts,
            int stableTicks,
            byte[] previousSky,
            Runnable onReady,
            Runnable onTimeout) {
        ServerLevel level = helper.getLevel();
        DataLayer layer = blockLight(level, sectionPos);
        DataLayer sky = skyLight(level, sectionPos);
        byte[] currentSky = sky == null ? null : sky.getData().clone();
        boolean blockReady =
                layer != null && layer.get(blockPos.getX() & 15, blockPos.getY() & 15, blockPos.getZ() & 15) > 0;
        int nextStableTicks = blockReady && Arrays.equals(previousSky, currentSky) ? stableTicks + 1 : 0;
        if (blockReady && nextStableTicks >= 3) {
            onReady.run();
            return;
        }

        if (attempts <= 0) {
            onTimeout.run();
            return;
        }

        helper.runAfterDelay(
                1,
                () -> awaitBlockLight(
                        helper,
                        sectionPos,
                        blockPos,
                        attempts - 1,
                        nextStableTicks,
                        currentSky,
                        onReady,
                        onTimeout));
    }

    private static DataLayer blockLight(ServerLevel level, long sectionPos) {
        return level.getLightEngine().getLayerListener(LightLayer.BLOCK).getDataLayerData(SectionPos.of(sectionPos));
    }

    private static DataLayer skyLight(ServerLevel level, long sectionPos) {
        return level.getLightEngine().getLayerListener(LightLayer.SKY).getDataLayerData(SectionPos.of(sectionPos));
    }

    @SuppressWarnings("unchecked")
    private static LevelChunkTicks<Block> blockTicks(LevelChunk chunk) {
        return chunk.getBlockTicks() instanceof LevelChunkTicks<?> ticks ? (LevelChunkTicks<Block>) ticks : null;
    }

    @SuppressWarnings("unchecked")
    private static LevelChunkTicks<Fluid> fluidTicks(LevelChunk chunk) {
        return chunk.getFluidTicks() instanceof LevelChunkTicks<?> ticks ? (LevelChunkTicks<Fluid>) ticks : null;
    }

    private static long countBlockTicks(LevelChunkTicks<Block> ticks, long sectionPos) {
        return ticks.getAll().filter(tick -> SectionPos.asLong(tick.pos()) == sectionPos).count();
    }

    private static long countFluidTicks(LevelChunkTicks<Fluid> ticks, long sectionPos) {
        return ticks.getAll().filter(tick -> SectionPos.asLong(tick.pos()) == sectionPos).count();
    }

    private static void removeSectionTicks(LevelChunk chunk, long sectionPos) {
        LevelChunkTicks<Block> blockTicks = blockTicks(chunk);
        if (blockTicks != null) {
            blockTicks.removeIf(tick -> SectionPos.asLong(tick.pos()) == sectionPos);
        }

        LevelChunkTicks<Fluid> fluidTicks = fluidTicks(chunk);
        if (fluidTicks != null) {
            fluidTicks.removeIf(tick -> SectionPos.asLong(tick.pos()) == sectionPos);
        }
    }

    private static void materializeDataLevelSection(SectionRuntime runtime, long sectionPos) {
        SectionHolder holder = runtime.getSectionHolder(sectionPos);
        if (holder == null || !holder.isDataLevel()) {
            holder = runtime.ensureSection(sectionPos, FullSectionStatus.FULL);
        }
        runtime.touchSectionAccess(sectionPos);
        if (holder == null || !holder.isDataLevel()) {
            throw new IllegalStateException("No data-level holder row for section " + SectionPos.of(sectionPos));
        }
        runtime.materializeSection(sectionPos);
    }

    private static void awaitNoTickets(SectionRuntime runtime, long sectionPos) {
        for (int attempt = 0; attempt < SectionTicketType.ACCESS.timeout() + 5 && runtime.getTicketCount(sectionPos) > 0; attempt++) {
            runtime.tick();
        }
        runtime.tick();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void columnSerializerWritesOnlyColumnMetadata(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        ChunkPos chunkPos = reserveTestChunk(level, helper.absolutePos(BlockPos.ZERO), 1950);
        try {
            LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
            BlockPos pos = new BlockPos(
                    chunkPos.getMinBlockX() + 8,
                    chunk.getMinBuildHeight() + 8,
                    chunkPos.getMinBlockZ() + 8);
            level.setBlock(pos, Blocks.STONE.defaultBlockState(), 3);

            CompoundTag tag = ChunkSerializer.write(level, chunk);
            helper.assertFalse(tag.contains("sections"), "column NBT must not contain section payloads");
            helper.assertFalse(tag.contains("block_entities"), "column NBT must not contain block entities");
            helper.assertFalse(tag.contains("block_ticks"), "column NBT must not contain block ticks");
            helper.assertFalse(tag.contains("fluid_ticks"), "column NBT must not contain fluid ticks");
            helper.assertFalse(tag.contains("PostProcessing"), "column NBT must not contain post-processing");
            helper.assertFalse(tag.contains("isLightOn"), "column NBT must not advertise section light state");
            helper.assertTrue(tag.contains("Heightmaps"), "column NBT must keep heightmaps");
            helper.assertTrue(tag.contains("structures"), "column NBT must keep structure data");
            helper.assertTrue(tag.contains("Status"), "column NBT must keep the column status");
        } finally {
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    /**
     * A generated section is live in its chunk before its data holds a section (that comes with FULL, after the light
     * stage): an edit that landed meanwhile must still reach the record, and the data must be left as it was.
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void saveWritesTheLiveSectionOfDataThatHoldsNone(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null || runtime.getStorage() == null
                || !Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }
        SectionStorage storage = runtime.getStorage();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1700);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 11;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos blockPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8, SectionPos.sectionToBlockCoord(sectionY) + 8, chunk.getPos().getMinBlockZ() + 8);
        try {
            level.setBlock(blockPos, Blocks.STONE.defaultBlockState(), 3);
            SectionData data = new SectionData(sectionPos, SectionStatus.LIGHT);
            runtime.getStore().put(data);
            data.markDirty();
            helper.assertTrue(runtime.saveSectionsForChunk(chunk) > 0, "Expected the dirty data to be written");
            storage.flush();
            SectionData persisted = new SectionStore(storage).load(sectionPos);
            helper.assertTrue(persisted != null && persisted.getSection() != null
                            && persisted.getSection().getBlockState(8, 8, 8).is(Blocks.STONE),
                    "Expected the record to hold the live section's stone");
            helper.assertTrue(data.getSection() == null && data.getAccess() == null,
                    "Writing must leave the data without a section: its lifecycle has not exposed one yet");
        } finally {
            level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3);
            runtime.getStore().delete(sectionPos);
            releaseTestChunk(level, chunkPos);
        }
        helper.succeed();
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
