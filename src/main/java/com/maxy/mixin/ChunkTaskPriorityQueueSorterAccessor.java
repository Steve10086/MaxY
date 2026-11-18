package com.maxy.mixin;

import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.server.level.ChunkTaskPriorityQueue;
import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import net.minecraft.util.thread.ProcessorHandle;

@Mixin(ChunkTaskPriorityQueueSorter.class)
public interface ChunkTaskPriorityQueueSorterAccessor {
    @Accessor("queues")
    Map<ProcessorHandle<?>, ChunkTaskPriorityQueue<?>> maxy$queues();
}
