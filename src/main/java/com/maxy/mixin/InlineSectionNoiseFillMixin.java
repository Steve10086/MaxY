package com.maxy.mixin;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.generation.NoiseSectionTargetChunkAccess;

import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;

/**
 * A section's NOISE already runs on a worker: vanilla's {@code fillFromNoise} handing its fill to
 * the background executor and the section task then waiting for it only parked the worker behind
 * the pool's queue (thousands of parks per view). For section targets the fill runs inline.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class InlineSectionNoiseFillMixin {
    @WrapOperation(
            method = "fillFromNoise",
            at = @At(value = "INVOKE",
                    target = "Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
    private <T> CompletableFuture<T> maxy$inlineSectionFill(Supplier<T> fill, Executor executor, Operation<CompletableFuture<T>> original,
            @Local(argsOnly = true) ChunkAccess chunk) {
        if (!(chunk instanceof NoiseSectionTargetChunkAccess)) {
            return original.call(fill, executor);
        }
        try {
            return CompletableFuture.completedFuture(fill.get());
        } catch (RuntimeException | Error failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }
}
