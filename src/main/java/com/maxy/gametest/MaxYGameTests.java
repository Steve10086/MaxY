package com.maxy.gametest;

import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ServerLevelAccessor;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionLevel;
import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class MaxYGameTests {
    private static final ResourceKey<Level> TALL_DIMENSION = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("maxy", "maxy_tall"));

    private MaxYGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void tallDimensionExists(GameTestHelper helper) {
        ServerLevel tall = helper.getLevel().getServer().getLevel(TALL_DIMENSION);
        if (tall != null) {
            helper.assertTrue(tall.getHeight() == 1024, "Expected maxy_tall height 1024, got " + tall.getHeight());
            helper.assertTrue(
                    tall.getMinBuildHeight() == -64,
                    "Expected maxy_tall min build height -64, got " + tall.getMinBuildHeight());
            helper.succeed();
            return;
        }

        DimensionType dimensionType = helper.getLevel()
                .getServer()
                .registryAccess()
                .registryOrThrow(Registries.DIMENSION_TYPE)
                .get(ResourceLocation.fromNamespaceAndPath("maxy", "maxy_tall"));
        if (dimensionType == null) {
            helper.fail("Dimension type maxy:maxy_tall is missing");
            return;
        }

        helper.assertTrue(
                dimensionType.height() == 1024,
                "Expected maxy_tall height 1024, got " + dimensionType.height());
        helper.assertTrue(
                dimensionType.minY() == -64,
                "Expected maxy_tall min build height -64, got " + dimensionType.minY());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void runtimeTracksActiveSections(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        int radiusXZ = Config.SECTION_ACTIVATION_RADIUS_XZ.get();
        int radiusY = Config.SECTION_ACTIVATION_RADIUS_Y.get();
        long expected = (2L * radiusXZ + 1L) * (2L * radiusXZ + 1L) * (2L * radiusY + 1L);
        UUID playerId = UUID.randomUUID();

        runtime.updateView(playerId, SectionPos.asLong(0, 4, 0));
        runtime.tick();
        helper.assertTrue(
                runtime.getActiveSectionCount() == expected,
                "Expected " + expected + " active sections, got " + runtime.getActiveSectionCount());
        helper.assertTrue(
                runtime.snapshot().holders() > 0,
                "Expected holders to be created for active sections");

        runtime.removeView(playerId);
        runtime.tick();
        helper.assertTrue(
                runtime.getActiveSectionCount() == 0,
                "Expected no active sections after removeView, got " + runtime.getActiveSectionCount());
        helper.assertTrue(
                runtime.snapshot().visibleHolders() == 0,
                "Expected no visible holders after removeView, got " + runtime.snapshot().visibleHolders());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void sectionBlockDataRoundTripsThroughStore(GameTestHelper helper) {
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
        int chunkX = SectionPos.blockToSectionCoord(origin.getX());
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ());
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int sectionY = chunk.getMaxSection() - 3;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        BlockPos blockPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);

        helper.assertTrue(
                !runtime.isActive(sectionPos),
                "Test section should start inactive: " + sectionPos);

        level.setBlock(blockPos, Blocks.STONE.defaultBlockState(), 3);
        LevelChunkSection placed = chunk.getSection(index);
        helper.assertTrue(
                placed != null && !placed.hasOnlyAir(),
                "Expected the placed stone to be visible before activation");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Expected stone at " + blockPos);

        UUID playerId = UUID.randomUUID();
        runtime.updateView(playerId, sectionPos);
        runtime.tick();

        LevelChunkSection active = chunk.getSection(index);
        helper.assertTrue(
                active != null && !active.hasOnlyAir(),
                "Expected the active section to be materialized");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Materialized section lost the placed stone");

        runtime.removeView(playerId);
        runtime.tick();

        LevelChunkSection dormant = chunk.getSection(index);
        helper.assertTrue(
                dormant != null && dormant.hasOnlyAir(),
                "Expected the inactive section to be dematerialized into SectionStore");
        helper.assertTrue(
                level.getBlockState(blockPos).isAir(),
                "Expected the inactive section to read as air");

        runtime.updateView(playerId, sectionPos);
        runtime.tick();
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Expected SectionStore to restore the placed stone");

        level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3);
        runtime.removeView(playerId);
        runtime.tick();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void blockEntityRoundTripsThroughStore(GameTestHelper helper) {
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
        int chunkX = SectionPos.blockToSectionCoord(origin.getX());
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ());
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int sectionY = chunk.getMaxSection() - 12;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        BlockPos blockPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);

        helper.assertTrue(
                !runtime.isActive(sectionPos),
                "Test section should start inactive: " + sectionPos);

        level.setBlock(blockPos, Blocks.CHEST.defaultBlockState(), 3);
        BlockEntity placed = chunk.getBlockEntity(blockPos);
        if (!(placed instanceof ChestBlockEntity chest)) {
            helper.fail("Expected a chest block entity at " + blockPos + ", got " + placed);
            return;
        }

        chest.setItem(0, new ItemStack(Items.DIAMOND, 3));
        chest.setChanged();
        CompoundTag saved = chest.saveWithFullMetadata(level.registryAccess());
        String savedId = saved.getString("id");
        helper.assertTrue(
                chunk.getBlockEntities().containsKey(blockPos),
                "Expected the chest to be registered in the chunk before activation");

        UUID playerId = UUID.randomUUID();
        runtime.updateView(playerId, sectionPos);
        runtime.tick();
        helper.assertTrue(
                chunk.getBlockEntity(blockPos) instanceof ChestBlockEntity,
                "Expected the chest to stay materialized while the section is active");

        runtime.removeView(playerId);
        runtime.tick();
        helper.assertTrue(
                chunk.getBlockEntity(blockPos) == null,
                "Expected the chest to be moved out of the chunk when the section becomes inactive");
        helper.assertTrue(
                level.getBlockState(blockPos).isAir(),
                "Expected the inactive section to be an empty shell");

        runtime.updateView(playerId, sectionPos);
        runtime.tick();
        BlockEntity restored = chunk.getBlockEntity(blockPos);
        if (!(restored instanceof ChestBlockEntity restoredChest)) {
            helper.fail("Expected the chest to be restored from SectionStore, got " + restored);
            return;
        }

        ItemStack stack = restoredChest.getItem(0);
        helper.assertTrue(
                stack.is(Items.DIAMOND) && stack.getCount() == 3,
                "Expected 3 diamonds after the block entity round trip, got " + stack);
        CompoundTag restoredTag = restoredChest.saveWithFullMetadata(level.registryAccess());
        helper.assertTrue(
                savedId.equals(restoredTag.getString("id")),
                "Expected block entity id " + savedId + ", got " + restoredTag.getString("id"));

        level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3);
        runtime.removeView(playerId);
        runtime.tick();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void entityRoundTripsThroughStore(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_ENTITY_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int chunkX = SectionPos.blockToSectionCoord(origin.getX());
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ());
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int sectionY = chunk.getMaxSection() - 14;
        long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        BlockPos spawnPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);

        helper.assertTrue(
                !runtime.isActive(sectionPos),
                "Test section should start inactive: " + sectionPos);

        Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) {
            helper.fail("Expected EntityType.ZOMBIE to create a test zombie");
            return;
        }

        zombie.setPos(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D);
        zombie.setCustomName(Component.literal("maxy-test-zombie"));
        zombie.setPersistenceRequired();
        zombie.setNoAi(true);
        zombie.setNoGravity(true);
        UUID zombieId = zombie.getUUID();

        helper.assertTrue(
                level.addFreshEntity(zombie),
                "Expected the test zombie to be added to the level");
        PersistentEntitySectionManager<Entity> manager = ((ServerLevelAccessor) level).maxy$getEntityManager();
        helper.assertTrue(
                manager.isLoaded(zombieId),
                "Expected the test zombie to be registered in the entity manager");

        UUID playerId = UUID.randomUUID();
        helper.runAfterDelay(2, () -> {
            for (int i = 0; i < 5 && manager.isLoaded(zombieId); i++) {
                runtime.tick();
            }

            helper.assertFalse(
                    manager.isLoaded(zombieId),
                    "Expected the inactive section zombie to be extracted into SectionStore");
            helper.assertTrue(
                    zombie.isRemoved(),
                    "Expected the extracted zombie to use RemovedReason.UNLOADED_TO_CHUNK");
            helper.assertTrue(
                    level.getEntity(zombieId) == null,
                    "Expected the extracted zombie to be absent from the level");

            runtime.updateView(playerId, sectionPos);
            runtime.tick();

            Entity restored = level.getEntity(zombieId);
            if (!(restored instanceof Zombie)) {
                helper.fail("Expected the zombie to be restored from SectionStore, got " + restored);
                return;
            }

            Component restoredName = restored.getCustomName();
            helper.assertTrue(
                    restoredName != null && "maxy-test-zombie".equals(restoredName.getString()),
                    "Expected the restored zombie name to round trip, got " + restoredName);

            restored.discard();
            runtime.removeView(playerId);
            runtime.tick();
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void contractsMirrorVanilla(GameTestHelper helper) {
        helper.assertTrue(
                SectionLevel.MAX_LEVEL == ChunkLevel.MAX_LEVEL,
                "MAX_LEVEL mismatch: maxy=" + SectionLevel.MAX_LEVEL + ", vanilla=" + ChunkLevel.MAX_LEVEL);
        helper.assertTrue(SectionLevel.FULL_SECTION_LEVEL == 33, "FULL_SECTION_LEVEL must be 33");
        helper.assertTrue(SectionLevel.MAX_LEVEL < 254, "MAX_LEVEL must stay below the 254 sentinel");

        helper.assertTrue(
                ChunkLevel.fullStatus(SectionLevel.FULL_SECTION_LEVEL) == FullChunkStatus.FULL,
                "Vanilla FULL boundary changed");
        helper.assertTrue(
                ChunkLevel.fullStatus(SectionLevel.BLOCK_TICKING_LEVEL) == FullChunkStatus.BLOCK_TICKING,
                "Vanilla BLOCK_TICKING boundary changed");
        helper.assertTrue(
                ChunkLevel.fullStatus(SectionLevel.ENTITY_TICKING_LEVEL) == FullChunkStatus.ENTITY_TICKING,
                "Vanilla ENTITY_TICKING boundary changed");
        helper.assertTrue(
                ChunkLevel.fullStatus(SectionLevel.FULL_SECTION_LEVEL + 1) == FullChunkStatus.INACCESSIBLE,
                "Vanilla INACCESSIBLE boundary changed");
        helper.assertTrue(ChunkLevel.isLoaded(ChunkLevel.MAX_LEVEL), "Vanilla MAX_LEVEL should be loaded");
        helper.assertTrue(!ChunkLevel.isLoaded(ChunkLevel.MAX_LEVEL + 1), "Vanilla MAX_LEVEL + 1 should not be loaded");

        helper.assertTrue(
                ChunkStatus.getStatusList().size() == SectionStatus.getStatusList().size(),
                "Status count mismatch: vanilla=" + ChunkStatus.getStatusList().size()
                        + ", maxy=" + SectionStatus.getStatusList().size());

        for (ChunkStatus chunkStatus : ChunkStatus.getStatusList()) {
            SectionStatus sectionStatus = SectionStatus.byName(chunkStatus.getName());
            if (sectionStatus == null) {
                helper.fail("No SectionStatus mirrors " + chunkStatus.getName());
                return;
            }

            helper.assertTrue(
                    sectionStatus.getIndex() == chunkStatus.getIndex(),
                    "Index mismatch for " + chunkStatus.getName() + ": maxy=" + sectionStatus.getIndex()
                            + ", vanilla=" + chunkStatus.getIndex());
            helper.assertTrue(
                    sectionStatus.getName().equals(path(chunkStatus.getName())),
                    "Name mismatch: maxy=" + sectionStatus.getName() + ", vanilla=" + chunkStatus.getName());
            helper.assertTrue(
                    SectionLevel.byStatus(sectionStatus) == ChunkLevel.byStatus(chunkStatus),
                    "byStatus mismatch for " + chunkStatus.getName() + ": maxy="
                            + SectionLevel.byStatus(sectionStatus) + ", vanilla=" + ChunkLevel.byStatus(chunkStatus));
        }

        for (int level = 0; level <= SectionLevel.MAX_LEVEL + 2; level++) {
            ChunkStatus vanillaStatus = ChunkLevel.generationStatus(level);
            SectionStatus sectionStatus = SectionLevel.generationStatus(level);
            if (vanillaStatus == null) {
                helper.assertTrue(
                        sectionStatus == SectionStatus.EMPTY,
                        "Expected EMPTY fallback above MAX_LEVEL at level " + level + ", got " + sectionStatus);
            } else {
                helper.assertTrue(
                        sectionStatus.getName().equals(path(vanillaStatus.getName())),
                        "generationStatus mismatch at level " + level + ": maxy=" + sectionStatus.getName()
                                + ", vanilla=" + vanillaStatus.getName());
            }
        }

        for (int level = 0; level <= SectionLevel.MAX_LEVEL + 2; level++) {
            String vanillaFull = ChunkLevel.fullStatus(level).name();
            String sectionFull = SectionLevel.fullStatus(level).name();
            helper.assertTrue(
                    sectionFull.equals(vanillaFull),
                    "fullStatus mismatch at level " + level + ": maxy=" + sectionFull + ", vanilla=" + vanillaFull);
        }

        for (FullChunkStatus vanillaFull : FullChunkStatus.values()) {
            FullSectionStatus sectionFull = FullSectionStatus.valueOf(vanillaFull.name());
            helper.assertTrue(
                    SectionLevel.byStatus(sectionFull) == ChunkLevel.byStatus(vanillaFull),
                    "byStatus(FullStatus) mismatch for " + vanillaFull.name() + ": maxy="
                            + SectionLevel.byStatus(sectionFull) + ", vanilla=" + ChunkLevel.byStatus(vanillaFull));
        }

        int[][] sectionSamples = {
                {0, 0, 0},
                {1, 2, 3},
                {-1, -2, -3},
                {-2097152, -524288, -2097152},
                {2097151, 524287, 2097151},
                {123456, -7890, -654321},
                {-1, 524287, 1}
        };
        for (int[] sample : sectionSamples) {
            int x = sample[0];
            int y = sample[1];
            int z = sample[2];
            long vanillaKey = SectionPos.asLong(x, y, z);
            long sectionKey = SectionPosKey.asLong(x, y, z);

            helper.assertTrue(
                    sectionKey == vanillaKey,
                    "SectionPosKey.asLong mismatch for " + x + "," + y + "," + z + ": maxy=" + sectionKey
                            + ", vanilla=" + vanillaKey);
            helper.assertTrue(
                    SectionPosKey.x(sectionKey) == SectionPos.x(vanillaKey),
                    "SectionPosKey.x mismatch for " + x + "," + y + "," + z);
            helper.assertTrue(
                    SectionPosKey.y(sectionKey) == SectionPos.y(vanillaKey),
                    "SectionPosKey.y mismatch for " + x + "," + y + "," + z);
            helper.assertTrue(
                    SectionPosKey.z(sectionKey) == SectionPos.z(vanillaKey),
                    "SectionPosKey.z mismatch for " + x + "," + y + "," + z);
            helper.assertTrue(
                    SectionPosKey.chunkKey(sectionKey) == ChunkPos.asLong(x, z),
                    "SectionPosKey.chunkKey mismatch for " + x + "," + y + "," + z + ": maxy="
                            + SectionPosKey.chunkKey(sectionKey) + ", vanilla=" + ChunkPos.asLong(x, z));
        }

        helper.succeed();
    }

    private static String path(String resourceName) {
        int colon = resourceName.indexOf(':');
        return colon >= 0 ? resourceName.substring(colon + 1) : resourceName;
    }
}
