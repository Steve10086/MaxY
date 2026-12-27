package com.maxy.mixin;

import java.util.function.BooleanSupplier;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The stop loop (MinecraftServer.stopServer: ServerChunkCache.tick with tickChunks false, until ChunkMap.hasWork is
 * false). The loop never runs the chunk main thread's queue: the continuations that chunk tasks and MaxY post there
 * stayed queued, so the chunks waiting on them kept the loop running forever (the save-and-quit hang). So each
 * call of the loop drains that queue first. Every 500 calls it also logs what the loop still waits for.
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheStopMixin {
    @Shadow
    @Final
    public ChunkMap chunkMap;

    @Shadow
    public abstract boolean pollTask();

    private int maxy$stopCalls;

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;Z)V", at = @At("HEAD"))
    private void maxy$stopLoop(BooleanSupplier hasTimeLeft, boolean tickChunks, CallbackInfo ci) {
        if (tickChunks) {
            return;
        }
        while (this.pollTask()) {
            // Runs each queued task of the chunk main thread (and the distance manager updates before them).
        }
        this.maxy$stopCalls++;
        if (this.maxy$stopCalls % 500 != 1) {
            return;
        }
        ChunkMapStopAccessor map = (ChunkMapStopAccessor) this.chunkMap;
        StringBuilder holders = new StringBuilder();
        int shown = 0;
        for (Long2ObjectMap.Entry<ChunkHolder> entry : map.maxy$updatingChunkMap().long2ObjectEntrySet()) {
            if (shown++ == 3) {
                break;
            }
            ChunkHolder holder = entry.getValue();
            holders.append(String.format(" [%s refs=%d readyToSave=%s saveDone=%s]",
                    holder.getPos(), holder.getGenerationRefCount(), holder.isReadyForSaving(),
                    holder.getSaveSyncFuture().isDone()));
        }
        MaxYMod.LOGGER.info(
                "[MaxYStopDiag] call={} updating={} pendingUnloads={} toDrop={} unloadQueue={} holders:{} maxy:{}",
                this.maxy$stopCalls, map.maxy$updatingChunkMap().size(), map.maxy$pendingUnloads().size(),
                map.maxy$toDrop().size(), map.maxy$unloadQueue().size(), holders, SectionRuntime.shutdownState());
    }

    // TEMP measurement: absolute time of ServerChunkCache.tick (chunk maintenance, unloads and saves). Remove after.
    private long maxy$chunkTickStart;

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;Z)V", at = @At("HEAD"))
    private void maxy$chunkTickStart(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            this.maxy$chunkTickStart = System.nanoTime();
        }
    }

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;Z)V", at = @At("RETURN"))
    private void maxy$chunkTickEnd(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.CHUNK_TICK_NANOS.addAndGet(System.nanoTime() - this.maxy$chunkTickStart);
        }
    }

    // TEMP measurement: tickChunks and runDistanceManagerUpdates inside ServerChunkCache.tick. Remove after.
    private long maxy$tickChunksStart;
    private long maxy$distanceStart;

    @Inject(method = "tickChunks()V", at = @At("HEAD"))
    private void maxy$tickChunksStart(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            this.maxy$tickChunksStart = System.nanoTime();
        }
    }

    @Inject(method = "tickChunks()V", at = @At("RETURN"))
    private void maxy$tickChunksEnd(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.TICK_CHUNKS_NANOS.addAndGet(System.nanoTime() - this.maxy$tickChunksStart);
        }
    }

    @Inject(method = "runDistanceManagerUpdates()Z", at = @At("HEAD"))
    private void maxy$distanceStart(CallbackInfoReturnable<Boolean> callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            this.maxy$distanceStart = System.nanoTime();
        }
    }

    @Inject(method = "runDistanceManagerUpdates()Z", at = @At("RETURN"))
    private void maxy$distanceEnd(CallbackInfoReturnable<Boolean> callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.DISTANCE_UPDATE_NANOS.addAndGet(System.nanoTime() - this.maxy$distanceStart);
        }
    }
}
