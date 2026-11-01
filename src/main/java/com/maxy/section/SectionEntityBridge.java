package com.maxy.section;

import java.util.function.LongPredicate;

import com.maxy.Config;
import com.maxy.mixin.PersistentEntitySectionManagerAccess;
import com.maxy.mixin.ServerLevelAccessor;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;

public final class SectionEntityBridge {
    private SectionEntityBridge() {
    }

    public static void updateVisibility(ServerLevel level, long sectionPos, Visibility visibility) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || level == null) {
            return;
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

    private static PersistentEntitySectionManagerAccess manager(ServerLevel level) {
        PersistentEntitySectionManager<Entity> manager = ((ServerLevelAccessor) level).maxy$getEntityManager();
        return (PersistentEntitySectionManagerAccess) (Object) manager;
    }
}
