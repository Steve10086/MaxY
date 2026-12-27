package com.maxy.mixin;

import java.util.List;

import com.maxy.section.MaxYMeasure;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.server.level.ChunkTaskPriorityQueue;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TEMP measurement: the moment the sorter pops the first chunk of the highest-priority level (the chunk it hands out next).
 * Remove after the measurement.
 */
@Mixin(ChunkTaskPriorityQueue.class)
public abstract class ChunkTaskPriorityQueueTraceMixin {
    @Shadow
    private List taskQueue;

    @Shadow
    private volatile int firstQueue;

    @Inject(method = "pop", at = @At("HEAD"))
    private void maxy$popHead(CallbackInfoReturnable<java.util.stream.Stream<?>> callbackInfo) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        int level = this.firstQueue;
        if (level < 0 || level >= this.taskQueue.size()) {
            return;
        }
        Object queue = this.taskQueue.get(level);
        if (queue instanceof Long2ObjectLinkedOpenHashMap<?> chunks && !chunks.isEmpty()) {
            MaxYMeasure.sorterPopAt(this, level, chunks.firstLongKey());
        }
    }
}
