package com.maxy.mixin.bench;

import java.util.Set;

import com.maxy.debug.SectionBenchmarkRecorder;
import com.maxy.debug.SectionNetworkProbe;
import com.maxy.network.SectionNetwork;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionNetwork.class)
public abstract class SectionNetworkBenchmarkMixin {
    @Unique
    private static long maxy$benchmarkSendChunkStartNanos;

    @Inject(method = "sendChunk", at = @At("HEAD"))
    private static void maxy$benchmarkSendChunkHead(
            ServerLevel level,
            LevelChunk chunk,
            Set<Long> changedSectionPositions,
            CallbackInfo ci) {
        SectionNetworkProbe.record(chunk, changedSectionPositions);
        if (SectionBenchmarkRecorder.ENABLED) {
            maxy$benchmarkSendChunkStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "sendChunk", at = @At("RETURN"))
    private static void maxy$benchmarkSendChunkReturn(
            ServerLevel level,
            LevelChunk chunk,
            Set<Long> changedSectionPositions,
            CallbackInfo ci) {
        if (!SectionBenchmarkRecorder.ENABLED || maxy$benchmarkSendChunkStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - maxy$benchmarkSendChunkStartNanos;
        maxy$benchmarkSendChunkStartNanos = 0L;
        SectionBenchmarkRecorder.record(SectionBenchmarkRecorder.sendChunkPhase(), elapsed);
    }
}
