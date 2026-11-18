package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerChunkCache;

/**
 * Reaches the level's distance manager (see {@link TicketThrottlerAccessor}). ServerChunkCache
 * holds it typed as the public {@code DistanceManager}; ChunkMap's own field uses its
 * package-private subclass.
 */
@Mixin(ServerChunkCache.class)
public interface ChunkMapDistanceManagerAccessor {
    @Accessor("distanceManager")
    DistanceManager maxy$distanceManager();
}
