package com.maxy.mixin;

import java.util.Set;
import java.util.UUID;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(PersistentEntitySectionManager.class)
public interface PersistentEntitySectionManagerAccess {
    @Accessor("sectionStorage")
    EntitySectionStorage<Entity> maxy$getSectionStorage();

    @Accessor("knownUuids")
    Set<UUID> maxy$getKnownUuids();

    @Invoker("ensureChunkQueuedForLoad")
    void maxy$ensureChunkQueuedForLoad(long chunkPosValue);

    @Invoker("startTracking")
    void maxy$startTracking(EntityAccess entity);

    @Invoker("stopTracking")
    void maxy$stopTracking(EntityAccess entity);

    @Invoker("startTicking")
    void maxy$startTicking(EntityAccess entity);

    @Invoker("stopTicking")
    void maxy$stopTicking(EntityAccess entity);
}
