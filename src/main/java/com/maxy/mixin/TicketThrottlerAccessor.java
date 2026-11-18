package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import net.minecraft.server.level.DistanceManager;

/** Vanilla's player-ticket throttler (at most {@code maxTasks} player chunk loads pending). */
@Mixin(DistanceManager.class)
public interface TicketThrottlerAccessor {
    @Accessor("ticketThrottler")
    ChunkTaskPriorityQueueSorter maxy$ticketThrottler();
}
