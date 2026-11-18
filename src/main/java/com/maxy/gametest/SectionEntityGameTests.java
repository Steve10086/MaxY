package com.maxy.gametest;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.PersistentEntitySectionManagerAccess;
import com.maxy.mixin.ServerLevelAccessor;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionHolder;
import com.maxy.section.SectionRuntime;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStorage;
import com.maxy.section.store.SectionStore;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionEntityGameTests {
    private static final String CROSS_SECTION_NAME = "maxy-cross-section-zombie";
    private static final String PERSISTENCE_NAME = "maxy-entity-persistence-zombie";
    private static final String UNLOAD_NAME = "maxy-entity-unload-zombie";

    private SectionEntityGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void entityTicksAndRestoresAcrossSectionUnload(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!entityLifecycleEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2150);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 10;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos spawnPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);
        UUID viewId = UUID.randomUUID();
        ItemEntity item = null;
        boolean forced = false;

        try {
            forced = level.setChunkForced(chunkPos.x, chunkPos.z, true);
            helper.assertTrue(forced, "Expected the test chunk to be forced");
            runtime.updateView(viewId, sectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isActive(sectionPos), "Expected the entity section to be active");

            item = new ItemEntity(
                    level,
                    spawnPos.getX() + 0.5D,
                    spawnPos.getY() + 0.5D,
                    spawnPos.getZ() + 0.5D,
                    new ItemStack(Items.DIAMOND));
            item.setNoGravity(true);
            item.setPickUpDelay(32767);
            item.setDeltaMovement(0.1D, 0.0D, 0.0D);
            if (!level.addFreshEntity(item)) {
                helper.fail("Expected the test item entity to be added");
                return;
            }

            ItemEntity spawned = item;
            UUID itemId = spawned.getUUID();
            double startX = spawned.getX();
            helper.runAfterDelay(20, () -> {
                helper.assertFalse(spawned.isRemoved(), "Expected the active item entity to stay loaded");
                helper.assertTrue(
                        spawned.tickCount > 0 && Math.abs(spawned.getX() - startX) > 0.05D,
                        "Expected the active item entity to tick and move");

                runtime.removeView(viewId);
                awaitNoTickets(runtime, sectionPos);
                helper.assertTrue(
                        spawned.isRemoved() || level.getEntity(itemId) == null,
                        "Expected the inactive item entity to be extracted");

                runtime.updateView(viewId, sectionPos, 0);
                runtime.tick();
                helper.assertTrue(runtime.isActive(sectionPos), "Expected the section to reactivate");
                Entity restored = level.getEntity(itemId);
                if (!(restored instanceof ItemEntity restoredItem)) {
                    helper.fail("Expected the extracted item entity to be restored");
                    return;
                }

                try {
                    helper.assertTrue(
                            Math.abs(restoredItem.getX() - startX) > 0.05D,
                            "Expected the restored item entity to keep its ticked position");
                } finally {
                    restoredItem.discard();
                    runtime.removeView(viewId);
                    runtime.tick();
                    runtime.getStore().delete(sectionPos);
                    releaseTestChunk(level, chunkPos);
                    level.setChunkForced(chunkPos.x, chunkPos.z, false);
                }

                helper.succeed();
            });
        } catch (RuntimeException exception) {
            if (item != null) {
                item.discard();
            }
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

    private static void awaitNoTickets(SectionRuntime runtime, long sectionPos) {
        for (int attempt = 0; attempt < 110 && runtime.getTicketCount(sectionPos) > 0; attempt++) {
            runtime.tick();
        }
        runtime.tick();
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "entityCrossSection")
    public static void entityCrossSectionMoveDoesNotDuplicate(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!entityLifecycleEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2100);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int activeSectionY = Math.min(
                chunk.getMaxSection() - 2,
                Math.max(chunk.getMinSection() + 1, chunk.getMaxSection() - 12));
        int inactiveSectionY = activeSectionY + 1;
        long activePos = SectionPos.asLong(chunkPos.x, activeSectionY, chunkPos.z);
        long inactivePos = SectionPos.asLong(chunkPos.x, inactiveSectionY, chunkPos.z);
        BlockPos spawnPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(activeSectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);
        UUID activeViewId = UUID.randomUUID();
        UUID inactiveViewId = UUID.randomUUID();

        helper.runAfterDelay(20, () -> {
            try {
                helper.assertTrue(
                        !runtime.isActive(activePos),
                        "Test section should start inactive: " + activePos);
                helper.assertTrue(
                        !runtime.isActive(inactivePos),
                        "Test inactive section should start inactive: " + inactivePos);

                activateSectionOnly(helper, runtime, activeViewId, activePos);
                runtime.tick();
                helper.assertTrue(runtime.isActive(activePos), "Expected the source section to become active");
                helper.assertFalse(runtime.isActive(inactivePos), "Expected the adjacent section to stay inactive");

                Zombie zombie = spawnZombie(level, spawnPos, CROSS_SECTION_NAME, helper);
                if (zombie == null) {
                    return;
                }

                UUID zombieId = zombie.getUUID();
                PersistentEntitySectionManager<Entity> manager =
                        ((ServerLevelAccessor) level).maxy$getEntityManager();
                helper.assertTrue(manager.isLoaded(zombieId), "Expected the zombie to be loaded in the active section");

                zombie.setPos(spawnPos.getX() + 0.5D, spawnPos.getY() + 16.0D, spawnPos.getZ() + 0.5D);
                helper.assertTrue(
                        SectionPos.asLong(zombie.blockPosition()) == inactivePos,
                        "Expected the zombie to move into section " + inactivePos);
                awaitExtracted(runtime, manager, zombieId, 64);

                helper.assertFalse(
                        manager.isLoaded(zombieId),
                        "Expected the zombie to be extracted after moving into the inactive section");
                helper.assertTrue(
                        level.getEntity(zombieId) == null,
                        "Expected the extracted zombie to leave the level");
                helper.assertTrue(zombie.isRemoved(), "Expected the extracted zombie to be marked removed");

                SectionData dormant = runtime.getStore().get(inactivePos);
                if (dormant == null) {
                    helper.fail("Expected the inactive section to keep the extracted zombie NBT");
                    return;
                }

                helper.assertTrue(
                        dormant.getEntities().containsKey(zombieId),
                        "Expected the inactive section data to contain the extracted zombie");
                SectionData sourceData = runtime.getStore().get(activePos);
                helper.assertTrue(
                        sourceData == null || !sourceData.getEntities().containsKey(zombieId),
                        "Expected the active section data to stay free of the moved zombie");

                activateSectionOnly(helper, runtime, inactiveViewId, inactivePos);
                runtime.tick();

                Entity restored = level.getEntity(zombieId);
                if (!(restored instanceof Zombie)) {
                    helper.fail("Expected the zombie to be restored after the section became active, got " + restored);
                    return;
                }

                Component restoredName = restored.getCustomName();
                helper.assertTrue(
                        restoredName != null && CROSS_SECTION_NAME.equals(restoredName.getString()),
                        "Expected the zombie name to survive the cross-section round trip, got " + restoredName);
                helper.assertTrue(
                        manager.isLoaded(zombieId),
                        "Expected the restored zombie to be registered exactly once");
                helper.assertTrue(
                        countNamedZombies(level, CROSS_SECTION_NAME) == 1,
                        "Expected exactly one zombie named " + CROSS_SECTION_NAME + ", got "
                                + countNamedZombies(level, CROSS_SECTION_NAME));

                materializeDataLevelSection(runtime, inactivePos);
                helper.assertTrue(
                        countNamedZombies(level, CROSS_SECTION_NAME) == 1,
                        "Repeated materialization must not duplicate the zombie, got "
                                + countNamedZombies(level, CROSS_SECTION_NAME));
            } finally {
                discardNamedZombies(level, CROSS_SECTION_NAME);
                runtime.removeView(activeViewId);
                runtime.removeView(inactiveViewId);
                runtime.tick();
                runtime.getStore().delete(activePos);
                runtime.getStore().delete(inactivePos);
                releaseTestChunk(level, chunkPos);
            }

            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 300, batch = "entityQueuedVisibility")
    public static void queuedVisibilityDefersTrackingUntilFlush(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!entityLifecycleEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2500);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 20;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos spawnPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);
        String name = "maxy-queued-visibility-zombie";

        helper.runAfterDelay(20, () -> {
            Zombie zombie = null;
            try {
                helper.assertFalse(runtime.isActive(sectionPos), "Test section should start inactive: " + sectionPos);

                zombie = spawnZombie(level, spawnPos, name, helper);
                if (zombie == null) {
                    return;
                }

                UUID zombieId = zombie.getUUID();
                PersistentEntitySectionManager<Entity> manager =
                        ((ServerLevelAccessor) level).maxy$getEntityManager();

                runtime.queueVisibility(sectionPos, Visibility.TICKING);
                runtime.flushPendingVisibilityChanges();
                helper.assertTrue(manager.isLoaded(zombieId), "Expected the zombie to stay loaded");
                helper.assertTrue(
                        containsEntity(level, zombieId),
                        "Expected flushing the ticking change to add the zombie to the level entity lookup");

                runtime.queueVisibility(sectionPos, Visibility.HIDDEN);
                helper.assertTrue(
                        containsEntity(level, zombieId),
                        "queueVisibility must not remove entities from getAllEntities before flush");
                helper.assertTrue(
                        manager.isLoaded(zombieId),
                        "queueVisibility must not extract entities from the section before flush");

                runtime.flushPendingVisibilityChanges();
                helper.assertFalse(
                        containsEntity(level, zombieId),
                        "Expected flushing the hidden change to stop tracking the zombie");
                helper.assertTrue(
                        manager.isLoaded(zombieId),
                        "Expected tracking changes to keep the zombie loaded in its section");

                runtime.queueVisibility(sectionPos, Visibility.TICKING);
                runtime.flushPendingVisibilityChanges();
                helper.assertTrue(
                        containsEntity(level, zombieId),
                        "Expected the zombie to be tracked again after the ticking flush");

                boolean[] visited = {false};
                for (Entity entity : level.getEntities().getAll()) {
                    visited[0] = true;
                    if (entity.getUUID().equals(zombieId)) {
                        runtime.queueVisibility(sectionPos, Visibility.HIDDEN);
                    }
                }

                helper.assertTrue(visited[0], "Expected getAllEntities iteration to visit at least one entity");
                helper.assertTrue(
                        containsEntity(level, zombieId),
                        "queueVisibility during entity iteration must not remove the entity");
                helper.assertTrue(
                        manager.isLoaded(zombieId),
                        "queueVisibility during entity iteration must not extract the entity");

                runtime.flushPendingVisibilityChanges();
                helper.assertFalse(
                        containsEntity(level, zombieId),
                        "Expected the queued hidden change to stop tracking the zombie after the flush");
            } finally {
                if (zombie != null) {
                    zombie.discard();
                }

                runtime.flushPendingVisibilityChanges();
                runtime.tick();
                runtime.getStore().delete(sectionPos);
                releaseTestChunk(level, chunkPos);
            }

            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 300, batch = "entityQueuedVisibilityMove")
    public static void movingBeforeVisibilityFlushDoesNotTrackTwice(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!entityLifecycleEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2600);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 20;
        long trackedSection = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        long targetSection = SectionPos.asLong(chunkPos.x, sectionY + 1, chunkPos.z);
        BlockPos spawnPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);
        String name = "maxy-visibility-move-zombie";
        UUID trackedViewId = UUID.randomUUID();
        UUID targetViewId = UUID.randomUUID();

        helper.runAfterDelay(20, () -> {
            Zombie zombie = null;
            try {
                activateSectionOnly(helper, runtime, trackedViewId, trackedSection);
                activateSectionOnly(helper, runtime, targetViewId, targetSection);
                runtime.tick();
                helper.assertTrue(
                        runtime.isActive(trackedSection),
                        "Expected the tracked section to be active: " + trackedSection);
                helper.assertTrue(
                        runtime.isActive(targetSection),
                        "Expected the target section to be active: " + targetSection);

                zombie = spawnZombie(level, spawnPos, name, helper);
                if (zombie == null) {
                    return;
                }

                UUID zombieId = zombie.getUUID();
                PersistentEntitySectionManager<Entity> manager =
                        ((ServerLevelAccessor) level).maxy$getEntityManager();
                PersistentEntitySectionManagerAccess managerAccess =
                        (PersistentEntitySectionManagerAccess) (Object) manager;
                runtime.flushPendingVisibilityChanges();
                helper.assertTrue(
                        containsEntity(level, zombieId),
                        "Expected the zombie to be tracked in section A before the move");
                helper.assertTrue(
                        countTrackedEntities(level, zombieId) == 1,
                        "Expected the zombie to be tracked exactly once before the move");

                runtime.queueVisibility(trackedSection, Visibility.HIDDEN);
                EntitySection<Entity> sectionA = managerAccess.maxy$getSectionStorage().getSection(trackedSection);
                helper.assertTrue(
                        containsEntity(level, zombieId),
                        "queueVisibility must not change tracking before flush");
                helper.assertTrue(
                        manager.isLoaded(zombieId),
                        "queueVisibility must not unload the entity before flush");

                double targetY = SectionPos.sectionToBlockCoord(sectionY + 1) + 8.0D;
                try {
                    zombie.setPos(spawnPos.getX() + 0.5D, targetY, spawnPos.getZ() + 0.5D);
                } catch (RuntimeException exception) {
                    helper.fail("Moving the entity before the visibility flush threw " + exception);
                    return;
                }

                helper.assertTrue(
                        sectionA != null && sectionA.getStatus() == Visibility.TICKING,
                        "queueVisibility must not change the section status before flush");
                helper.assertTrue(
                        SectionPos.asLong(zombie.blockPosition()) == targetSection,
                        "Expected the zombie to move into section B: " + targetSection);
                helper.assertTrue(
                        containsEntity(level, zombieId),
                        "Expected the zombie to stay tracked after moving into a ticking section");
                helper.assertTrue(
                        countTrackedEntities(level, zombieId) == 1,
                        "Expected the move to track the zombie exactly once");

                runtime.flushPendingVisibilityChanges();
                helper.assertTrue(
                        containsEntity(level, zombieId),
                        "Expected the zombie to remain tracked in ticking section B after the flush");
                helper.assertTrue(
                        countTrackedEntities(level, zombieId) == 1,
                        "Expected the flush to keep exactly one tracked zombie");
                helper.assertTrue(
                        manager.isLoaded(zombieId),
                        "Expected the zombie to stay loaded in the entity manager");
                helper.assertTrue(
                        level.getEntity(zombieId) == zombie,
                        "Expected the level entity lookup to resolve the tracked zombie");
                EntitySection<Entity> sectionB =
                        managerAccess.maxy$getSectionStorage().getSection(targetSection);
                helper.assertTrue(
                        sectionB != null
                                && sectionB.getStatus() == Visibility.TICKING
                                && sectionB.getEntities().anyMatch(entity -> entity.getUUID().equals(zombieId)),
                        "Expected section B to hold the uniquely tracked zombie with a ticking status");
            } finally {
                if (zombie != null) {
                    zombie.discard();
                }

                runtime.flushPendingVisibilityChanges();
                runtime.removeView(trackedViewId);
                runtime.removeView(targetViewId);
                runtime.tick();
                runtime.getStore().delete(trackedSection);
                runtime.getStore().delete(targetSection);
                releaseTestChunk(level, chunkPos);
            }

            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "entityPersistence")
    public static void entityPersistenceSurvivesStoreReload(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!entityLifecycleEnabled()) {
            helper.succeed();
            return;
        }

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2200);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 14;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos spawnPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);
        Path file = storage.fileFor(sectionPos);
        UUID viewId = UUID.randomUUID();

        helper.runAfterDelay(20, () -> {
            try {
                helper.assertFalse(runtime.isActive(sectionPos), "Test section should start inactive: " + sectionPos);

                Zombie zombie = spawnZombie(level, spawnPos, PERSISTENCE_NAME, helper);
                if (zombie == null) {
                    return;
                }

                UUID zombieId = zombie.getUUID();
                PersistentEntitySectionManager<Entity> manager =
                        ((ServerLevelAccessor) level).maxy$getEntityManager();
                awaitExtracted(runtime, manager, zombieId, 64);
                helper.assertFalse(
                        manager.isLoaded(zombieId),
                        "Expected the zombie in the inactive section to be extracted");

                SectionData dormant = runtime.getStore().get(sectionPos);
                if (dormant == null) {
                    helper.fail("Expected the inactive section to keep the extracted zombie NBT");
                    return;
                }

                helper.assertTrue(
                        dormant.getEntities().containsKey(zombieId),
                        "Expected SectionData to contain the extracted zombie");
                helper.assertTrue(
                        runtime.saveSectionsForChunk(chunk) > 0,
                        "Expected saveSectionsForChunk to persist the extracted zombie");
                runtime.getStore().flush();
                helper.assertTrue(Files.isRegularFile(file), "Expected the section file at " + file);

                SectionStore store = runtime.getStore();
                store.remove(sectionPos);
                helper.assertTrue(
                        store.get(sectionPos) == null,
                        "Expected the in-memory section entry to be dropped before loading from disk");

                SectionData fromDisk = store.load(sectionPos);
                if (fromDisk == null) {
                    helper.fail("Expected the section file to load through the runtime store");
                    return;
                }

                helper.assertTrue(
                        fromDisk.getEntities().containsKey(zombieId),
                        "Expected the section file to persist the zombie");
                helper.assertTrue(
                        level.getEntity(zombieId) == null,
                        "Loading the section file must not add the zombie to the level");

                materializeDataLevelSection(runtime, sectionPos);
                helper.assertTrue(
                        manager.isLoaded(zombieId),
                        "Expected materialization from disk to register the zombie");
                helper.assertFalse(
                        fromDisk.getEntities().containsKey(zombieId),
                        "Expected a successful restore to remove the entity NBT from SectionData");

                activateSectionOnly(helper, runtime, viewId, sectionPos);
                runtime.tick();

                Entity restored = level.getEntity(zombieId);
                if (!(restored instanceof Zombie)) {
                    helper.fail("Expected the zombie to be restored from disk, got " + restored);
                    return;
                }

                Component restoredName = restored.getCustomName();
                helper.assertTrue(
                        restoredName != null && PERSISTENCE_NAME.equals(restoredName.getString()),
                        "Expected the zombie name to round trip through disk, got " + restoredName);
                helper.assertTrue(
                        countNamedZombies(level, PERSISTENCE_NAME) == 1,
                        "Expected exactly one restored zombie, got " + countNamedZombies(level, PERSISTENCE_NAME));

                materializeDataLevelSection(runtime, sectionPos);
                helper.assertTrue(
                        countNamedZombies(level, PERSISTENCE_NAME) == 1,
                        "Repeated materialization from disk must not duplicate the zombie, got "
                                + countNamedZombies(level, PERSISTENCE_NAME));

                restored.discard();
                store.delete(sectionPos);
                runtime.getStore().flush();
                helper.assertFalse(Files.exists(file), "Expected cleanup to remove the section file");

                materializeDataLevelSection(runtime, sectionPos);
                helper.assertFalse(
                        manager.isLoaded(zombieId),
                        "Materializing a missing section file must not restore an entity");

                if (!writeCorruptSectionFile(helper, file)) {
                    return;
                }

                store.remove(sectionPos);
                materializeDataLevelSection(runtime, sectionPos);
                helper.assertFalse(
                        manager.isLoaded(zombieId),
                        "Materializing a corrupt section file must not restore an entity");
            } finally {
                discardNamedZombies(level, PERSISTENCE_NAME);
                runtime.removeView(viewId);
                runtime.tick();
                runtime.getStore().delete(sectionPos);
                releaseTestChunk(level, chunkPos);
            }

            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "entityUnload")
    public static void entityUnloadSaveClearsInMemoryWithoutLosingFile(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!entityLifecycleEnabled()) {
            helper.succeed();
            return;
        }

        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            helper.fail("SectionRuntime has no attached SectionStorage");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2300);
        long chunkKey = chunkPos.toLong();
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 16;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos spawnPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);
        Path file = storage.fileFor(sectionPos);
        UUID viewId = UUID.randomUUID();

        helper.runAfterDelay(20, () -> {
            try {
                helper.assertFalse(runtime.isActive(sectionPos), "Test section should start inactive: " + sectionPos);

                Zombie zombie = spawnZombie(level, spawnPos, UNLOAD_NAME, helper);
                if (zombie == null) {
                    return;
                }

                UUID zombieId = zombie.getUUID();
                PersistentEntitySectionManager<Entity> manager =
                        ((ServerLevelAccessor) level).maxy$getEntityManager();
                awaitExtracted(runtime, manager, zombieId, 64);
                helper.assertFalse(
                        manager.isLoaded(zombieId),
                        "Expected the zombie in the inactive section to be extracted before unload");
                helper.assertTrue(
                        runtime.saveSectionsForChunk(chunk) > 0,
                        "Expected saveSectionsForChunk to persist the extracted zombie");
                runtime.getStore().flush();
                helper.assertTrue(Files.isRegularFile(file), "Expected the section file at " + file);

                runtime.onChunkUnload(chunk);

                helper.assertTrue(
                        runtime.getStore().get(sectionPos) == null,
                        "Expected onChunkUnload to drop the in-memory section entry");
                helper.assertTrue(
                        runtime.getColumnStore(chunkKey) == null,
                        "Expected onChunkUnload to drop the loaded column");
                runtime.getStore().flush();
                helper.assertTrue(
                        Files.isRegularFile(file),
                        "Expected onChunkUnload to keep the saved section file at " + file);

                SectionData reloaded = new SectionStore(storage).load(sectionPos);
                if (reloaded == null) {
                    helper.fail("Expected the section file to stay readable after onChunkUnload");
                    return;
                }

                helper.assertTrue(
                        reloaded.getEntities().containsKey(zombieId),
                        "Expected the unloaded section file to keep the zombie");

                runtime.onChunkLoad(chunk);
                helper.assertTrue(
                        runtime.getColumnStore(chunkKey) != null,
                        "Expected onChunkLoad to re-register the loaded column");
                materializeDataLevelSection(runtime, sectionPos);
                helper.assertTrue(
                        manager.isLoaded(zombieId),
                        "Expected materialization after re-loading the chunk to register the zombie");

                activateSectionOnly(helper, runtime, viewId, sectionPos);
                runtime.tick();

                Entity restored = level.getEntity(zombieId);
                if (!(restored instanceof Zombie)) {
                    helper.fail("Expected the zombie to be restored after re-loading the chunk, got " + restored);
                    return;
                }

                Component restoredName = restored.getCustomName();
                helper.assertTrue(
                        restoredName != null && UNLOAD_NAME.equals(restoredName.getString()),
                        "Expected the zombie name to survive the unload/reload cycle, got " + restoredName);
                helper.assertTrue(
                        countNamedZombies(level, UNLOAD_NAME) == 1,
                        "Expected exactly one zombie after the unload/reload cycle, got "
                                + countNamedZombies(level, UNLOAD_NAME));
            } finally {
                discardNamedZombies(level, UNLOAD_NAME);
                runtime.removeView(viewId);
                runtime.tick();
                runtime.getStore().delete(sectionPos);
                releaseTestChunk(level, chunkPos);
            }

            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 300, batch = "entityVehicle")
    public static void vehicleWithPassengerStaysInPlace(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!entityLifecycleEnabled()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 2400);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 18;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos spawnPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);

        helper.runAfterDelay(20, () -> {
            Entity chicken = null;
            Zombie zombie = null;
            try {
                helper.assertFalse(runtime.isActive(sectionPos), "Test section should start inactive: " + sectionPos);

                chicken = EntityType.CHICKEN.create(level);
                zombie = EntityType.ZOMBIE.create(level);
                if (chicken == null || zombie == null) {
                    helper.fail("Expected the test chicken and zombie to be created");
                    return;
                }

                chicken.setPos(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D);
                zombie.setPos(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D);
                zombie.setNoAi(true);
                zombie.setNoGravity(true);
                helper.assertTrue(level.addFreshEntity(chicken), "Expected the test chicken to be added");
                helper.assertTrue(level.addFreshEntity(zombie), "Expected the test zombie to be added");
                helper.assertTrue(
                        zombie.startRiding(chicken, true),
                        "Expected the test zombie to ride the chicken");

                PersistentEntitySectionManager<Entity> manager =
                        ((ServerLevelAccessor) level).maxy$getEntityManager();
                for (int tick = 0; tick < 64; tick++) {
                    runtime.tick();
                }

                helper.assertTrue(
                        manager.isLoaded(chicken.getUUID()),
                        "Expected the vehicle to stay loaded instead of being extracted");
                helper.assertTrue(
                        manager.isLoaded(zombie.getUUID()),
                        "Expected the passenger to stay loaded instead of being extracted");
                helper.assertFalse(chicken.isRemoved(), "Expected the vehicle to stay in place");
                helper.assertFalse(zombie.isRemoved(), "Expected the passenger to stay in place");
                helper.assertTrue(
                        zombie.getVehicle() == chicken,
                        "Expected the passenger to stay mounted on the vehicle");
                SectionData data = runtime.getStore().get(sectionPos);
                helper.assertTrue(
                        data == null || !data.hasEntities(),
                        "A vehicle with a passenger must not be split into section entity storage");
            } finally {
                if (zombie != null) {
                    zombie.stopRiding();
                    zombie.discard();
                }

                if (chicken != null) {
                    chicken.discard();
                }

                runtime.tick();
                runtime.getStore().delete(sectionPos);
                releaseTestChunk(level, chunkPos);
            }

            helper.succeed();
        });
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

    private static boolean entityLifecycleEnabled() {
        return Config.SECTION_LIFECYCLE_ENABLED.get() && Config.SECTION_ENTITY_MATERIALIZATION_ENABLED.get();
    }

    private static Zombie spawnZombie(ServerLevel level, BlockPos pos, String name, GameTestHelper helper) {
        Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) {
            helper.fail("Expected EntityType.ZOMBIE to create a test zombie");
            return null;
        }

        zombie.setPos(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D);
        zombie.setCustomName(Component.literal(name));
        zombie.setPersistenceRequired();
        zombie.setNoAi(true);
        zombie.setNoGravity(true);
        if (!level.addFreshEntity(zombie)) {
            helper.fail("Expected the test zombie to be added to the level");
            return null;
        }

        return zombie;
    }

    private static void awaitExtracted(
            SectionRuntime runtime,
            PersistentEntitySectionManager<Entity> manager,
            UUID entityId,
            int attempts) {
        for (int tick = 0; tick < attempts && manager.isLoaded(entityId); tick++) {
            runtime.tick();
        }
    }

    private static void activateSectionOnly(
            GameTestHelper helper,
            SectionRuntime runtime,
            UUID viewId,
            long sectionPos) {
        try {
            Method updateView = SectionRuntime.class.getDeclaredMethod(
                    "updateView",
                    UUID.class,
                    long.class,
                    int.class);
            updateView.setAccessible(true);
            updateView.invoke(runtime, viewId, sectionPos, 0);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            helper.fail("Unable to activate only section " + SectionPos.of(sectionPos) + ": " + exception);
        }
    }

    private static boolean containsEntity(ServerLevel level, UUID entityId) {
        for (Entity entity : level.getEntities().getAll()) {
            if (entity.getUUID().equals(entityId)) {
                return true;
            }
        }

        return false;
    }

    private static int countTrackedEntities(ServerLevel level, UUID entityId) {
        int count = 0;
        for (Entity entity : level.getEntities().getAll()) {
            if (entity.getUUID().equals(entityId)) {
                count++;
            }
        }

        return count;
    }

    private static int countNamedZombies(ServerLevel level, String name) {
        int count = 0;
        for (Entity entity : level.getEntities().getAll()) {
            if (!(entity instanceof Zombie)) {
                continue;
            }

            Component customName = entity.getCustomName();
            if (customName != null && name.equals(customName.getString())) {
                count++;
            }
        }

        return count;
    }

    private static void discardNamedZombies(ServerLevel level, String name) {
        List<Entity> matches = new ArrayList<>();
        for (Entity entity : level.getEntities().getAll()) {
            if (!(entity instanceof Zombie)) {
                continue;
            }

            Component customName = entity.getCustomName();
            if (customName != null && name.equals(customName.getString())) {
                matches.add(entity);
            }
        }

        for (Entity entity : matches) {
            entity.discard();
        }
    }

    private static boolean writeCorruptSectionFile(GameTestHelper helper, Path file) {
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, new byte[] {1, 2, 3, 4});
            return true;
        } catch (IOException exception) {
            helper.fail("Failed to write a corrupt section file at " + file + ": " + exception.getMessage());
            return false;
        }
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
