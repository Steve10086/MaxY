package com.maxy.mixin;

import java.util.Queue;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The chunk map's unload queues, read by the stop diagnostic (ServerChunkCacheStopDiagnosticMixin). */
@Mixin(ChunkMap.class)
public interface ChunkMapStopAccessor {
    @Accessor("updatingChunkMap")
    Long2ObjectLinkedOpenHashMap<ChunkHolder> maxy$updatingChunkMap();

    @Accessor("pendingUnloads")
    Long2ObjectLinkedOpenHashMap<ChunkHolder> maxy$pendingUnloads();

    @Accessor("toDrop")
    LongSet maxy$toDrop();

    @Accessor("unloadQueue")
    Queue<Runnable> maxy$unloadQueue();

    // TEMP measurement: the holder lookups the light measurement classifies its targets with. Remove after.
    @org.spongepowered.asm.mixin.gen.Invoker("getVisibleChunkIfPresent")
    ChunkHolder maxy$visibleHolder(long pos);

    @org.spongepowered.asm.mixin.gen.Invoker("getUpdatingChunkIfPresent")
    ChunkHolder maxy$updatingHolder(long pos);
}
