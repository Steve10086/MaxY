package com.maxy.mixin;

import com.maxy.section.MaxYMeasure;

import net.minecraft.server.level.ServerChunkCache;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TEMP measurement: polls of the chunk main-thread queue that ran a task, and polls that found none. The queue is drained
 * only while the server has time (MinecraftServer.pollTaskInternal). Remove after the measurement.
 */
@Mixin(ServerChunkCache.class)
public abstract class ChunkPollMeasureMixin {
    // TEMP measurement: light-change notifications posted to the chunk main-thread executor (onLightUpdate).
    @Inject(method = "onLightUpdate", at = @At("HEAD"))
    private void maxy$lightUpdate(net.minecraft.world.level.LightLayer layer, net.minecraft.core.SectionPos pos, CallbackInfo callback) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        MaxYMeasure.LIGHT_UPDATES.incrementAndGet();
        MaxYMeasure.recordLight(pos.chunk().toLong());
    }

    @Inject(method = "pollTask", at = @At("RETURN"))
    private void maxy$polled(CallbackInfoReturnable<Boolean> callback) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        if (Boolean.TRUE.equals(callback.getReturnValue())) {
            MaxYMeasure.CHUNK_POLL_WORK.incrementAndGet();
        } else {
            MaxYMeasure.CHUNK_POLL_IDLE.incrementAndGet();
        }
    }
}
