package com.maxy.mixin;

import java.util.concurrent.CompletableFuture;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.MaxYMeasure;

import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import net.minecraft.util.thread.ProcessorHandle;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * TEMP measurement: how long each batch of the chunk task sorter takes from being handed to its processor until the batch
 * is done (the sorter only pops the next batch when this one is done). Remove after the measurement.
 */
@Mixin(ChunkTaskPriorityQueueSorter.class)
public abstract class SorterMeasureMixin {
    @WrapOperation(
            method = "lambda$pollTask$17",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/concurrent/CompletableFuture;allOf([Ljava/util/concurrent/CompletableFuture;)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<Void> maxy$timeBatch(
            CompletableFuture<?>[] futures,
            Operation<CompletableFuture<Void>> original,
            @Local(argsOnly = true) ProcessorHandle<?> processor) {
        if (!MaxYMeasure.ENABLED) {
            return original.call((Object) futures);
        }
        long start = System.nanoTime();
        // The array is the one argument: passed bare, its elements would become the arguments.
        CompletableFuture<Void> all = original.call((Object) futures);
        String name = MaxYMeasure.processorName(processor);
        all.whenComplete((ignored, error) -> {
            MaxYMeasure.recordBatch(name, System.nanoTime() - start);
            MaxYMeasure.chainBatchDone(name); // TEMP measurement: the batch is done, the chain continues from here
        });
        return all;
    }
}
