package com.maxy.mixin.bench;

import com.maxy.debug.SectionBenchmarkRecorder;
import com.maxy.debug.SectionBenchmarkRecorder.Phase;
import com.maxy.section.SectionEntityBridge;
import com.maxy.section.store.SectionData;

import net.minecraft.server.level.ServerLevel;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionEntityBridge.class)
public abstract class SectionEntityBridgeBenchmarkMixin {
    @Unique
    private static long maxy$benchmarkRestoreStartNanos;

    @Unique
    private static long maxy$benchmarkExtractStartNanos;

    @Inject(method = "restoreSectionEntities", at = @At("HEAD"))
    private static void maxy$benchmarkRestoreHead(
            ServerLevel level,
            long sectionPos,
            SectionData data,
            boolean removeRestored,
            CallbackInfo ci) {
        if (SectionBenchmarkRecorder.ENABLED) {
            maxy$benchmarkRestoreStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "restoreSectionEntities", at = @At("RETURN"))
    private static void maxy$benchmarkRestoreReturn(
            ServerLevel level,
            long sectionPos,
            SectionData data,
            boolean removeRestored,
            CallbackInfo ci) {
        if (!SectionBenchmarkRecorder.ENABLED || maxy$benchmarkRestoreStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - maxy$benchmarkRestoreStartNanos;
        maxy$benchmarkRestoreStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.ENTITY_RESTORE, elapsed);
    }

    @Inject(method = "extractSectionEntities", at = @At("HEAD"))
    private static void maxy$benchmarkExtractHead(
            ServerLevel level,
            long sectionPos,
            SectionData data,
            CallbackInfo ci) {
        if (SectionBenchmarkRecorder.ENABLED) {
            maxy$benchmarkExtractStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "extractSectionEntities", at = @At("RETURN"))
    private static void maxy$benchmarkExtractReturn(
            ServerLevel level,
            long sectionPos,
            SectionData data,
            CallbackInfo ci) {
        if (!SectionBenchmarkRecorder.ENABLED || maxy$benchmarkExtractStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - maxy$benchmarkExtractStartNanos;
        maxy$benchmarkExtractStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.ENTITY_EXTRACT, elapsed);
    }
}
