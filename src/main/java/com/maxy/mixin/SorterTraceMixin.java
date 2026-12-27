package com.maxy.mixin;

import java.util.function.Function;
import java.util.function.IntSupplier;

import com.maxy.section.MaxYMeasure;

import net.minecraft.server.level.ChunkTaskPriorityQueue;
import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import net.minecraft.util.thread.ProcessorHandle;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TEMP measurement: the moment a chunk task reaches the sorter. Remove after the measurement. */
@Mixin(ChunkTaskPriorityQueueSorter.class)
public abstract class SorterTraceMixin {
    @org.spongepowered.asm.mixin.Shadow
    private java.util.Map queues;

    @Inject(method = "submit", at = @At("HEAD"))
    private void maxy$sorterArrive(ProcessorHandle<?> processor, Function<?, ?> task, long pos, IntSupplier level,
            boolean clearQueue, CallbackInfo callbackInfo) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        int chunkLevel = level.getAsInt();
        MaxYMeasure.sorterArrive(pos, chunkLevel, this.queues.get(processor));
        MaxYMeasure.recordMainSubmit(MaxYMeasure.processorName(processor), chunkLevel); // TEMP measurement
    }

    // TEMP measurement: the chain continues in the pollTask continuation (lambda 16), then the next pollTask step
    // (lambda 17) runs on the sorter's mailbox.
    @Inject(method = "lambda$pollTask$16", at = @At("HEAD"))
    private void maxy$chainContinues(ChunkTaskPriorityQueue<?> queue, ProcessorHandle<?> processor, Void ignored,
            CallbackInfo callbackInfo) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        MaxYMeasure.chainStep16(MaxYMeasure.processorName(processor));
    }

    @Inject(method = "lambda$pollTask$17", at = @At("HEAD"))
    private void maxy$chainPolls(ChunkTaskPriorityQueue<?> queue, ProcessorHandle<?> processor, CallbackInfo callbackInfo) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        MaxYMeasure.chainStep17(MaxYMeasure.processorName(processor));
    }

    // TEMP measurement: the run time of every message the sorter mailbox runs, by kind.
    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "lambda$onLevelChange$10")
    private void maxy$timeLevelChange(IntSupplier level, net.minecraft.world.level.ChunkPos pos, int newLevel,
            java.util.function.IntConsumer setter, com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        if (!MaxYMeasure.ENABLED) {
            original.call(level, pos, newLevel, setter);
            return;
        }
        long start = System.nanoTime();
        try {
            original.call(level, pos, newLevel, setter);
        } finally {
            MaxYMeasure.sorterMessage(0, System.nanoTime() - start);
        }
    }

    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "lambda$release$11")
    private void maxy$timeRelease(ProcessorHandle<?> processor, long pos, boolean clearQueue, Runnable task,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        if (!MaxYMeasure.ENABLED) {
            original.call(processor, pos, clearQueue, task);
            return;
        }
        long start = System.nanoTime();
        try {
            original.call(processor, pos, clearQueue, task);
        } finally {
            MaxYMeasure.sorterMessage(1, System.nanoTime() - start);
        }
    }

    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "lambda$submit$12")
    private void maxy$timeSubmit(ProcessorHandle<?> processor, IntSupplier level, Function<?, ?> task, long pos,
            boolean clearQueue, com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        if (!MaxYMeasure.ENABLED) {
            original.call(processor, level, task, pos, clearQueue);
            return;
        }
        long start = System.nanoTime();
        try {
            original.call(processor, level, task, pos, clearQueue);
        } finally {
            MaxYMeasure.sorterMessage(2, System.nanoTime() - start);
        }
    }

    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "lambda$pollTask$17")
    private void maxy$timePoll(ChunkTaskPriorityQueue<?> queue, ProcessorHandle<?> processor,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        if (!MaxYMeasure.ENABLED) {
            original.call(queue, processor);
            return;
        }
        long start = System.nanoTime();
        try {
            original.call(queue, processor);
        } finally {
            MaxYMeasure.sorterMessage(3, System.nanoTime() - start);
        }
    }

    // TEMP measurement: a sorter message's task starting on its processor (the server thread for main).
    @Inject(method = "lambda$message$1", at = @At("HEAD"))
    private static void maxy$messageRuns(Runnable task, ProcessorHandle<?> handle, CallbackInfo callbackInfo) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        MaxYMeasure.mainMessageStart();
    }
}
