package com.maxy.section;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongPredicate;

import com.maxy.Config;
import com.maxy.mixin.PersistentEntitySectionManagerAccess;
import com.maxy.mixin.ServerLevelAccessor;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStore;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;

public final class SectionEntityBridge {
    private SectionEntityBridge() {
    }

    public static void updateVisibility(ServerLevel level, long sectionPos, Visibility visibility) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || level == null) {
            return;
        }

        if (visibility == Visibility.HIDDEN && isEntityMaterializationEnabled()) {
            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime != null) {
                runtime.scheduleEntityExtraction(sectionPos);
            }
        }

        PersistentEntitySectionManagerAccess manager = manager(level);
        EntitySection<Entity> section = manager.maxy$getSectionStorage().getSection(sectionPos);
        if (section == null) {
            return;
        }

        Visibility old = section.updateChunkStatus(visibility);
        boolean wasAccessible = old.isAccessible();
        boolean isAccessible = visibility.isAccessible();
        boolean wasTicking = old.isTicking();
        boolean isTicking = visibility.isTicking();

        if (wasTicking && !isTicking) {
            section.getEntities().filter(entity -> !entity.isAlwaysTicking()).forEach(manager::maxy$stopTicking);
        }

        if (wasAccessible && !isAccessible) {
            section.getEntities().filter(entity -> !entity.isAlwaysTicking()).forEach(manager::maxy$stopTracking);
        } else if (!wasAccessible && isAccessible) {
            section.getEntities().filter(entity -> !entity.isAlwaysTicking()).forEach(manager::maxy$startTracking);
        }

        if (!wasTicking && isTicking) {
            section.getEntities().filter(entity -> !entity.isAlwaysTicking()).forEach(manager::maxy$startTicking);
        }
    }

    public static void refreshChunk(ServerLevel level, long chunkKey, LongPredicate active) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || level == null || active == null) {
            return;
        }

        PersistentEntitySectionManagerAccess manager = manager(level);
        manager.maxy$getSectionStorage().getExistingSectionPositionsInChunk(chunkKey)
                .forEach(sectionPos -> updateVisibility(
                        level, sectionPos, active.test(sectionPos) ? Visibility.TICKING : Visibility.HIDDEN));
    }

    public static void extractInactiveEntities(
            ServerLevel level,
            long chunkKey,
            LongPredicate active,
            SectionStore store) {
        if (!isEntityMaterializationEnabled() || level == null || active == null || store == null) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime != null && runtime.isCompatColumn(chunkKey)) {
            return;
        }

        EntitySectionStorage<Entity> storage = manager(level).maxy$getSectionStorage();
        long[] sectionPositions = storage.getExistingSectionPositionsInChunk(chunkKey).toArray();
        for (long sectionPos : sectionPositions) {
            if (active.test(sectionPos)) {
                continue;
            }

            EntitySection<Entity> section = storage.getSection(sectionPos);
            if (section == null || section.isEmpty() || !section.getEntities().anyMatch(SectionEntityBridge::isExtractable)) {
                continue;
            }

            SectionData data = store.getOrCreate(sectionPos, SectionStatus.FULL);
            extractSectionEntities(level, sectionPos, data);
        }
    }

    public static void extractSectionEntities(ServerLevel level, long sectionPos, SectionData data) {
        if (!isEntityMaterializationEnabled() || level == null || data == null) {
            return;
        }

        PersistentEntitySectionManager<Entity> manager = entityManager(level);
        PersistentEntitySectionManagerAccess access = (PersistentEntitySectionManagerAccess) (Object) manager;
        EntitySection<Entity> section = access.maxy$getSectionStorage().getSection(sectionPos);
        if (section == null || section.isEmpty()) {
            return;
        }

        List<Entity> entities = section.getEntities().toList();
        for (Entity entity : entities) {
            if (!isExtractable(entity)) {
                continue;
            }

            CompoundTag tag = new CompoundTag();
            if (!entity.save(tag)) {
                continue;
            }

            access.maxy$stopTicking(entity);
            access.maxy$stopTracking(entity);
            if (!section.remove(entity)) {
                continue;
            }

            entity.setLevelCallback(EntityInLevelCallback.NULL);
            entity.setRemoved(Entity.RemovalReason.UNLOADED_TO_CHUNK);
            access.maxy$getKnownUuids().remove(entity.getUUID());
            data.putEntity(entity.getUUID(), tag);
        }
    }

    public static void restoreSectionEntities(
            ServerLevel level,
            long sectionPos,
            SectionData data,
            boolean removeRestored) {
        if (!isEntityMaterializationEnabled() || level == null || data == null || !data.hasEntities()) {
            return;
        }

        PersistentEntitySectionManager<Entity> manager = entityManager(level);
        List<Map.Entry<UUID, CompoundTag>> pending = new ArrayList<>(data.getEntities().entrySet());
        for (Map.Entry<UUID, CompoundTag> entry : pending) {
            UUID uuid = entry.getKey();
            if (manager.isLoaded(uuid) || level.getEntity(uuid) != null) {
                if (removeRestored) {
                    data.removeEntity(uuid);
                }
                continue;
            }

            Optional<Entity> created = EntityType.create(entry.getValue().copy(), level);
            if (created.isEmpty()) {
                continue;
            }

            Entity entity = created.get();
            if (!entity.getUUID().equals(uuid) || !level.addFreshEntity(entity)) {
                continue;
            }

            if (removeRestored) {
                data.removeEntity(uuid);
            }
        }
    }

    public static boolean hasExtractableEntities(ServerLevel level, long sectionPos) {
        if (!isEntityMaterializationEnabled() || level == null) {
            return false;
        }

        EntitySection<Entity> section = manager(level).maxy$getSectionStorage().getSection(sectionPos);
        return section != null
                && !section.isEmpty()
                && section.getEntities().anyMatch(SectionEntityBridge::isExtractable);
    }

    public static boolean areEntitiesLoaded(ServerLevel level, long chunkKey) {
        return level != null && entityManager(level).areEntitiesLoaded(chunkKey);
    }

    public static void queueChunkEntityLoad(ServerLevel level, long chunkKey) {
        if (!isEntityMaterializationEnabled() || level == null) {
            return;
        }

        manager(level).maxy$ensureChunkQueuedForLoad(chunkKey);
    }

    private static boolean isExtractable(Entity entity) {
        return !(entity instanceof ServerPlayer) && !entity.isAlwaysTicking() && !entity.isPassenger();
    }

    private static boolean isEntityMaterializationEnabled() {
        return Config.SECTION_LIFECYCLE_ENABLED.get() && Config.SECTION_ENTITY_MATERIALIZATION_ENABLED.get();
    }

    private static PersistentEntitySectionManager<Entity> entityManager(ServerLevel level) {
        return ((ServerLevelAccessor) level).maxy$getEntityManager();
    }

    private static PersistentEntitySectionManagerAccess manager(ServerLevel level) {
        return (PersistentEntitySectionManagerAccess) (Object) entityManager(level);
    }
}
