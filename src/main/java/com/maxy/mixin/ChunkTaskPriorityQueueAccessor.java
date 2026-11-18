package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.server.level.ChunkTaskPriorityQueue;

@Mixin(ChunkTaskPriorityQueue.class)
public interface ChunkTaskPriorityQueueAccessor {
    @Accessor("maxTasks")
    int maxy$maxTasks();

    @Mutable
    @Accessor("maxTasks")
    void maxy$setMaxTasks(int maxTasks);
}
