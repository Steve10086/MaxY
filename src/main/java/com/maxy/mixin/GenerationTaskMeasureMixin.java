package com.maxy.mixin;

import com.maxy.section.MaxYMeasure;

import net.minecraft.server.level.ChunkGenerationTask;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TEMP measurement: generation tasks created, released, and the live ones (created and not yet released), with their
 * target and position. Remove after the measurement.
 */
@Mixin(ChunkGenerationTask.class)
public abstract class GenerationTaskMeasureMixin {
    private static final ThreadLocal<String> PENDING = new ThreadLocal<>();

    @Inject(method = "create", at = @At("RETURN"))
    private static void maxy$created(CallbackInfoReturnable<ChunkGenerationTask> callback) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        MaxYMeasure.GEN_TASKS_CREATED.incrementAndGet();
        String description = PENDING.get();
        PENDING.remove();
        if (description != null && callback.getReturnValue() != null) {
            MaxYMeasure.LIVE_TASKS.put(callback.getReturnValue(), System.nanoTime() + "|" + description);
        }
    }

    @Inject(method = "create", at = @At("HEAD"))
    private static void maxy$createdTarget(net.minecraft.server.level.GeneratingChunkMap map,
            net.minecraft.world.level.chunk.status.ChunkStatus status, net.minecraft.world.level.ChunkPos pos,
            CallbackInfoReturnable<ChunkGenerationTask> callback) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        MaxYMeasure.recordTaskTarget(String.valueOf(status));
        PENDING.set(status + " " + pos);
    }

    @Inject(method = "releaseClaim", at = @At("HEAD"))
    private void maxy$released(CallbackInfo callback) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        MaxYMeasure.GEN_TASKS_RELEASED.incrementAndGet();
        MaxYMeasure.LIVE_TASKS.remove(this);
    }
}
