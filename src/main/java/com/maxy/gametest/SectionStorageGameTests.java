package com.maxy.gametest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

import com.maxy.MaxYMod;
import com.maxy.section.SectionStatus;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionSerializer;
import com.maxy.section.store.SectionStorage;
import com.maxy.section.store.SectionStore;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionStorageGameTests {
    private static final ResourceKey<Level> STORAGE_DIMENSION = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("maxy", "storage_test"));
    private static final ResourceKey<Level> EMPTY_DIMENSION = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("maxy", "empty_test"));

    private SectionStorageGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void serializerRoundTripsSectionData(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        long sectionPos = SectionPos.asLong(12, -3, 34);
        int baseX = SectionPos.sectionToBlockCoord(SectionPos.x(sectionPos));
        int baseY = SectionPos.sectionToBlockCoord(SectionPos.y(sectionPos));
        int baseZ = SectionPos.sectionToBlockCoord(SectionPos.z(sectionPos));

        LevelChunkSection section = new LevelChunkSection(biomes);
        section.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
        section.setBlockState(1, 2, 3, Blocks.DIRT.defaultBlockState());
        Holder<Biome> desert = biomes.getHolderOrThrow(Biomes.DESERT);
        section.fillBiomesFromNoise((x, y, z, sampler) -> desert, null, 0, 0, 0);

        SectionData data = new SectionData(sectionPos, SectionStatus.FULL);
        data.setSection(section);
        data.setLastAccessTick(4321L);

        BlockPos blockEntityPos = new BlockPos(baseX + 4, baseY + 5, baseZ + 6);
        CompoundTag blockEntityTag = new CompoundTag();
        blockEntityTag.putString("id", "minecraft:chest");
        blockEntityTag.putInt("maxy_test_value", 7);
        data.putBlockEntity(blockEntityPos, blockEntityTag);

        UUID entityId = UUID.randomUUID();
        CompoundTag entityTag = new CompoundTag();
        entityTag.putString("id", "minecraft:zombie");
        entityTag.putUUID("UUID", entityId);
        entityTag.putString("CustomName", "maxy-storage-test");
        data.putEntity(entityId, entityTag);

        BlockPos tickPos = new BlockPos(baseX + 7, baseY + 8, baseZ + 9);
        data.addBlockTick(SavedTick.saveTick(
                new ScheduledTick<>(Blocks.STONE, tickPos, 200L, TickPriority.HIGH, 0L),
                block -> BuiltInRegistries.BLOCK.getKey(block).toString(),
                100L));
        data.addFluidTick(SavedTick.saveTick(
                new ScheduledTick<>(Fluids.WATER, tickPos, 150L, TickPriority.NORMAL, 0L),
                fluid -> BuiltInRegistries.FLUID.getKey(fluid).toString(),
                100L));

        byte[] blockLight = new byte[DataLayer.SIZE];
        blockLight[0] = 0x12;
        blockLight[1] = (byte) 0x80;
        blockLight[DataLayer.SIZE - 1] = 0x0F;
        data.setBlockLight(blockLight);

        short[] postProcessing = {1, 0x7FFF, -1, 0x1234, 42};
        for (short position : postProcessing) {
            data.addPostProcessing(position);
        }

        CompoundTag attachments = new CompoundTag();
        attachments.putString("maxy:test", "kept");
        attachments.putInt("maxy:count", 7);
        data.setAttachments(attachments);

        CompoundTag saved = SectionSerializer.save(data, level.registryAccess());
        SectionData loaded = SectionSerializer.load(sectionPos, saved, biomes, level.registryAccess());

        helper.assertTrue(loaded.getPos() == sectionPos, "Section position did not round trip");
        helper.assertTrue(
                loaded.getStatus() == SectionStatus.FULL,
                "Expected FULL status, got " + loaded.getStatus());
        helper.assertTrue(
                loaded.getLastAccessTick() == 4321L,
                "Expected last access tick 4321, got " + loaded.getLastAccessTick());
        helper.assertFalse(loaded.isDirty(), "Loaded section data must not be dirty");

        LevelChunkSection loadedSection = loaded.getSection();
        if (loadedSection == null) {
            helper.fail("Loaded section data has no block/biome payload");
            return;
        }

        helper.assertTrue(
                loadedSection.getBlockState(0, 0, 0).is(Blocks.STONE),
                "Expected stone at 0,0,0 after the section round trip");
        helper.assertTrue(
                loadedSection.getBlockState(1, 2, 3).is(Blocks.DIRT),
                "Expected dirt at 1,2,3 after the section round trip");
        helper.assertTrue(
                loadedSection.getBlockState(2, 2, 2).isAir(),
                "Expected air at 2,2,2 after the section round trip");
        helper.assertTrue(
                loadedSection.getNoiseBiome(0, 0, 0).is(Biomes.DESERT),
                "Expected the desert biome to round trip");
        helper.assertTrue(
                loadedSection.getNoiseBiome(3, 3, 3).is(Biomes.DESERT),
                "Expected the desert biome at 3,3,3 to round trip");

        CompoundTag loadedBlockEntity = loaded.getBlockEntities().get(blockEntityPos);
        if (loadedBlockEntity == null) {
            helper.fail("Block entity at " + blockEntityPos + " did not round trip");
            return;
        }

        helper.assertTrue(
                "minecraft:chest".equals(loadedBlockEntity.getString("id")),
                "Expected the chest block entity id to round trip");
        helper.assertTrue(
                loadedBlockEntity.getInt("maxy_test_value") == 7,
                "Expected the block entity payload to round trip");
        helper.assertTrue(
                loadedBlockEntity.getInt("x") == blockEntityPos.getX()
                        && loadedBlockEntity.getInt("y") == blockEntityPos.getY()
                        && loadedBlockEntity.getInt("z") == blockEntityPos.getZ(),
                "Expected the block entity position to round trip");

        CompoundTag loadedEntity = loaded.getEntities().get(entityId);
        if (loadedEntity == null) {
            helper.fail("Entity " + entityId + " did not round trip");
            return;
        }

        helper.assertTrue(
                "minecraft:zombie".equals(loadedEntity.getString("id")),
                "Expected the zombie entity id to round trip");
        helper.assertTrue(
                "maxy-storage-test".equals(loadedEntity.getString("CustomName")),
                "Expected the entity custom name to round trip");

        helper.assertTrue(
                loaded.getBlockTicks().size() == 1,
                "Expected one block tick after the round trip, got " + loaded.getBlockTicks().size());
        helper.assertTrue(
                "minecraft:stone".equals(loaded.getBlockTicks().get(0).getString("i")),
                "Expected the block tick id to round trip");
        helper.assertTrue(
                loaded.getBlockTicks().get(0).getInt("t") == 100,
                "Expected the block tick delay to round trip");
        helper.assertTrue(
                loaded.getFluidTicks().size() == 1,
                "Expected one fluid tick after the round trip, got " + loaded.getFluidTicks().size());
        helper.assertTrue(
                "minecraft:water".equals(loaded.getFluidTicks().get(0).getString("i")),
                "Expected the fluid tick id to round trip");

        helper.assertTrue(
                Arrays.equals(blockLight, loaded.getBlockLight()),
                "Block light did not round trip");

        helper.assertTrue(
                loaded.getPostProcessing().size() == postProcessing.length,
                "Expected " + postProcessing.length + " postprocessing entries, got "
                        + loaded.getPostProcessing().size());
        for (int index = 0; index < postProcessing.length; index++) {
            helper.assertTrue(
                    loaded.getPostProcessing().get(index) == postProcessing[index],
                    "Postprocessing entry " + index + " did not round trip");
        }

        helper.assertTrue(
                "kept".equals(loaded.getAttachments().getString("maxy:test")),
                "Expected the string attachment to round trip");
        helper.assertTrue(
                loaded.getAttachments().getInt("maxy:count") == 7,
                "Expected the int attachment to round trip");

        helper.succeed();
    }

    /**
     * Distant Horizons reads saved columns on threads it interrupts to cancel them. An interrupted read must not close
     * the region file under the writer: the writes after it (the shutdown flush) still land.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void interruptedColumnReadKeepsWritesWorking(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        Path temp = createTempDirectory(helper);
        if (temp == null) {
            return;
        }
        SectionStorage storage = new SectionStorage(temp, STORAGE_DIMENSION, biomes, level.registryAccess());
        long first = SectionPos.asLong(2, 0, -3);
        long second = SectionPos.asLong(3, 0, -3); // same region file
        helper.assertTrue(storage.save(first, createData(first, Blocks.STONE, biomes)), "Expected the first save");
        storage.flush();

        java.util.List<?>[] read = new java.util.List<?>[1];
        Thread reader = new Thread(() -> {
            Thread.currentThread().interrupt();
            read[0] = storage.loadColumn(2, -3, 0, 1);
        });
        reader.start();
        try {
            reader.join();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        helper.assertTrue(read[0] != null && read[0].size() == 1, "Expected the interrupted read to return the section");

        helper.assertTrue(storage.save(second, createData(second, Blocks.DIRT, biomes)), "Expected the second save");
        storage.flush();
        helper.assertTrue(storage.isOnDisk(second), "The write after an interrupted read was lost");
        storage.close();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void storageReadsOnlyTargetSectionFile(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        Path temp = createTempDirectory(helper);
        if (temp == null) {
            return;
        }

        try {
            SectionStorage storage = new SectionStorage(
                    temp,
                    STORAGE_DIMENSION,
                    biomes,
                    level.registryAccess());
            long posA = SectionPos.asLong(2, 0, -3);
            long posB = SectionPos.asLong(2, 1, -3);
            // Region layout: one folder per section Y, 32x32 sections per vanilla region file.
            Path dimensionRoot = temp.resolve(SectionStorage.DIRECTORY_NAME)
                    .resolve(STORAGE_DIMENSION.location().getNamespace())
                    .resolve(STORAGE_DIMENSION.location().getPath());
            Path fileA = dimensionRoot.resolve("0").resolve("r.0.-1.mca");
            Path fileB = dimensionRoot.resolve("1").resolve("r.0.-1.mca");

            SectionData dataA = createData(posA, Blocks.STONE, biomes);
            SectionData dataB = createData(posB, Blocks.DIRT, biomes);
            helper.assertTrue(storage.save(posA, dataA), "Expected section A to save");
            helper.assertTrue(storage.save(posB, dataB), "Expected section B to save");
            storage.flush();
            helper.assertTrue(Files.isRegularFile(fileA), "Expected the y=0 region file at " + fileA);
            helper.assertTrue(Files.isRegularFile(fileB), "Expected the y=1 region file at " + fileB);
            helper.assertTrue(storage.isOnDisk(posA) && storage.isOnDisk(posB), "Expected both sections on disk");

            SectionData loadedA = storage.load(posA).orElse(null);
            if (loadedA == null || loadedA.getSection() == null) {
                helper.fail("Expected section A to load from " + fileA);
                return;
            }

            helper.assertTrue(
                    loadedA.getSection().getBlockState(1, 1, 1).is(Blocks.STONE),
                    "Expected section A stone to round trip");

            // Region files stay open: close before touching them on disk, then reopen.
            storage.close();
            if (!writeBytes(helper, fileB, new byte[] {1, 2, 3})) {
                return;
            }
            storage = new SectionStorage(temp, STORAGE_DIMENSION, biomes, level.registryAccess());

            SectionData loadedAWithBadSibling = storage.load(posA).orElse(null);
            helper.assertTrue(
                    loadedAWithBadSibling != null && loadedAWithBadSibling.getSection() != null,
                    "Loading section A must not depend on the sibling Y layer");
            helper.assertTrue(
                    loadedAWithBadSibling.getSection().getBlockState(1, 1, 1).is(Blocks.STONE),
                    "Section A content changed while the sibling Y layer was invalid");

            storage.close();
            if (!deleteFile(helper, fileB)) {
                return;
            }
            storage = new SectionStorage(temp, STORAGE_DIMENSION, biomes, level.registryAccess());

            SectionData loadedAWithMissingSibling = storage.load(posA).orElse(null);
            helper.assertTrue(
                    loadedAWithMissingSibling != null && loadedAWithMissingSibling.getSection() != null,
                    "Loading section A must not require the sibling Y layer");
            helper.assertTrue(
                    loadedAWithMissingSibling.getSection().getBlockState(1, 1, 1).is(Blocks.STONE),
                    "Section A content changed while the sibling Y layer was missing");
            helper.assertTrue(
                    storage.load(posB).isEmpty(),
                    "Expected section B to be absent after its region file was removed");
            helper.assertFalse(
                    Files.exists(fileB),
                    "Loading section A or B recreated the sibling Y region file");

            dataA.getSection().setBlockState(1, 1, 1, Blocks.GRAVEL.defaultBlockState());
            helper.assertTrue(storage.save(posA, dataA), "Expected section A to overwrite");
            SectionData overwrittenA = storage.load(posA).orElse(null);
            helper.assertTrue(
                    overwrittenA != null
                            && overwrittenA.getSection() != null
                            && overwrittenA.getSection().getBlockState(1, 1, 1).is(Blocks.GRAVEL),
                    "Expected section A to contain the overwritten gravel");

            helper.assertTrue(storage.save(posB, dataB), "Expected section B to save again");
            storage.flush();
            helper.assertTrue(storage.isOnDisk(posB), "Expected section B to be written again");
            helper.assertTrue(storage.flush(), "Expected storage flush to succeed");

            SectionStore store = new SectionStore(storage);
            SectionData storeData = createData(posA, Blocks.GOLD_BLOCK, biomes);
            storeData.markDirty();
            store.put(storeData);
            helper.assertTrue(store.save(posA), "Expected SectionStore.save to write the dirty section");
            helper.assertFalse(storeData.isDirty(), "SectionStore.save must clear the dirty flag");
            helper.assertFalse(store.save(posA), "SectionStore.save must skip clean sections");

            store.remove(posA);
            helper.assertTrue(store.get(posA) == null, "Expected removal to drop the in-memory entry");
            SectionData diskData = store.load(posA);
            if (diskData == null || diskData.getSection() == null) {
                helper.fail("Expected SectionStore.load to read section A from storage");
                return;
            }

            helper.assertTrue(
                    diskData.getSection().getBlockState(1, 1, 1).is(Blocks.GOLD_BLOCK),
                    "Expected SectionStore.load to restore the gold block");
            helper.assertTrue(store.get(posA) == diskData, "Expected SectionStore.load to cache the result");

            diskData.markDirty();
            helper.assertTrue(
                    store.saveDirty() == 1,
                    "Expected saveDirty to write exactly one dirty section");
            helper.assertTrue(store.dirtyCount() == 0, "Expected saveDirty to clear dirty flags");
            helper.assertTrue(store.flush(), "Expected SectionStore.flush to succeed");

            helper.assertTrue(store.delete(posA), "Expected SectionStore.delete to remove section A");
            helper.assertTrue(store.load(posA) == null, "Expected deleted section A to be absent");
            storage.flush();
            helper.assertFalse(storage.isOnDisk(posA), "Expected section A to be cleared from its region file");
            helper.assertTrue(store.delete(posA), "Deleting a missing section should succeed");
        } finally {
            deleteRecursively(temp);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void emptySectionLoadAndDelete(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        Path temp = createTempDirectory(helper);
        if (temp == null) {
            return;
        }

        try {
            SectionStorage storage = new SectionStorage(
                    temp,
                    EMPTY_DIMENSION,
                    biomes,
                    level.registryAccess());
            long pos = SectionPos.asLong(0, -1, 0);

            helper.assertTrue(storage.load(pos).isEmpty(), "Expected a missing section to load as empty");
            helper.assertTrue(storage.delete(pos), "Deleting a missing section file should succeed");

            SectionData empty = new SectionData(pos, SectionStatus.EMPTY);
            helper.assertTrue(empty.isEmpty(), "Expected a fresh section to be empty");
            helper.assertTrue(storage.save(pos, empty), "Expected an empty section to save");
            storage.flush();
            helper.assertTrue(storage.isOnDisk(pos), "Expected the empty section file to exist");

            SectionData loaded = storage.load(pos).orElse(null);
            if (loaded == null) {
                helper.fail("Expected the empty section to load");
                return;
            }

            helper.assertTrue(
                    loaded.getStatus() == SectionStatus.EMPTY,
                    "Expected EMPTY status, got " + loaded.getStatus());
            helper.assertTrue(loaded.getSection() == null, "Expected no section payload for an empty section");
            helper.assertFalse(loaded.hasBlockEntities(), "Expected no block entities");
            helper.assertFalse(loaded.hasEntities(), "Expected no entities");
            helper.assertFalse(loaded.hasBlockTicks(), "Expected no block ticks");
            helper.assertFalse(loaded.hasFluidTicks(), "Expected no fluid ticks");
            helper.assertFalse(loaded.hasBlockLight(), "Expected no block light");
            helper.assertFalse(loaded.hasPostProcessing(), "Expected no postprocessing");
            helper.assertFalse(loaded.hasAttachments(), "Expected no attachments");
            helper.assertTrue(loaded.isEmpty(), "Expected the loaded section to stay empty");

            helper.assertTrue(storage.delete(pos), "Expected the empty section to delete");
            storage.flush();
            helper.assertFalse(storage.isOnDisk(pos), "Expected the empty section file to be removed");
            helper.assertTrue(storage.load(pos).isEmpty(), "Expected the deleted section to load as empty");

            SectionStore store = new SectionStore(storage);
            helper.assertTrue(store.load(pos) == null, "Expected SectionStore.load to miss a deleted section");
            helper.assertTrue(store.delete(pos), "SectionStore.delete of a missing section should succeed");

            SectionData dirtyEmpty = new SectionData(pos, SectionStatus.EMPTY);
            dirtyEmpty.markDirty();
            store.put(dirtyEmpty);
            helper.assertTrue(store.save(pos), "Expected SectionStore.save to persist a dirty empty section");
            storage.flush();
            helper.assertTrue(storage.isOnDisk(pos), "Expected SectionStore.save to create the file");
            helper.assertTrue(store.delete(pos), "Expected SectionStore.delete to remove the empty section");
            helper.assertTrue(storage.load(pos).isEmpty(), "Expected the section to stay deleted");
        } finally {
            deleteRecursively(temp);
        }

        helper.succeed();
    }

    /**
     * Writes go through an async IO worker: loads must see the newest queued write (or delete)
     * before it reaches disk, and after flush the file must hold exactly that newest version.
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void pendingWritesAreReadBeforeTheyReachDisk(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        Path temp = createTempDirectory(helper);
        if (temp == null) {
            return;
        }

        try {
            SectionStorage storage = new SectionStorage(temp, EMPTY_DIMENSION, biomes, level.registryAccess());
            long pos = SectionPos.asLong(2, 3, 4);
            storage.save(pos, createData(pos, Blocks.STONE, biomes));
            storage.save(pos, createData(pos, Blocks.GRAVEL, biomes));
            SectionData newest = storage.load(pos).orElse(null);
            helper.assertTrue(newest != null && newest.getSection().getBlockState(1, 1, 1).is(Blocks.GRAVEL),
                    "A load must see the newest queued write");

            storage.delete(pos);
            helper.assertTrue(storage.load(pos).isEmpty(), "A load must see a queued delete");

            storage.save(pos, createData(pos, Blocks.DIRT, biomes));
            helper.assertTrue(storage.flush(), "Expected flush to write every queued section");
            helper.assertTrue(storage.pendingWriteCount() == 0, "Expected nothing pending after flush");

            SectionStorage reopened = new SectionStorage(temp, EMPTY_DIMENSION, biomes, level.registryAccess());
            SectionData onDisk = reopened.load(pos).orElse(null);
            helper.assertTrue(onDisk != null && onDisk.getSection().getBlockState(1, 1, 1).is(Blocks.DIRT),
                    "After flush the file must hold the newest write");
        } finally {
            deleteRecursively(temp);
        }

        helper.succeed();
    }

    private static SectionData createData(long sectionPos, Block block, Registry<Biome> biomes) {
        LevelChunkSection section = new LevelChunkSection(biomes);
        section.setBlockState(1, 1, 1, block.defaultBlockState());
        SectionData data = new SectionData(sectionPos, SectionStatus.FULL);
        data.setSection(section);
        return data;
    }

    private static boolean writeBytes(GameTestHelper helper, Path path, byte[] data) {
        try {
            Files.write(path, data);
            return true;
        } catch (IOException exception) {
            helper.fail("Failed to write " + path + ": " + exception.getMessage());
            return false;
        }
    }

    private static boolean deleteFile(GameTestHelper helper, Path path) {
        try {
            Files.delete(path);
            return true;
        } catch (IOException exception) {
            helper.fail("Failed to delete " + path + ": " + exception.getMessage());
            return false;
        }
    }

    private static Path createTempDirectory(GameTestHelper helper) {
        try {
            return Files.createTempDirectory("maxy-section-storage");
        } catch (IOException exception) {
            helper.fail("Failed to create a temporary storage directory: " + exception.getMessage());
            return null;
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null) {
            return;
        }

        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}
