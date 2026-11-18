package com.maxy.mixin.bench;

import java.util.Set;

import com.maxy.debug.SectionBenchmarkRecorder;
import com.maxy.debug.SectionBenchmarkRecorder.Phase;
import com.maxy.section.SectionDistanceManager;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionDistanceManager.class)
public abstract class SectionDistanceManagerBenchmarkMixin {
    @Shadow
    @org.spongepowered.asm.mixin.Final
    private it.unimi.dsi.fastutil.longs.LongOpenHashSet touched;

    @Unique
    private long maxy$benchmarkStartNanos;

    @Inject(method = "runAllUpdates", at = @At("HEAD"))
    private void maxy$benchmarkRunAllUpdatesHead(CallbackInfoReturnable<Set<Long>> cir) {
        if (!SectionBenchmarkRecorder.ENABLED) {
            return;
        }

        SectionBenchmarkRecorder.recordCall(Phase.RUN_ALL_UPDATES_INVOKED);
        this.maxy$benchmarkStartNanos = 0L;
        if (!this.touched.isEmpty()) {
            this.maxy$benchmarkStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "runAllUpdates", at = @At("RETURN"))
    private void maxy$benchmarkRunAllUpdatesReturn(CallbackInfoReturnable<Set<Long>> cir) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkStartNanos;
        this.maxy$benchmarkStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.RUN_ALL_UPDATES_REBUILD, elapsed);
    }
}
