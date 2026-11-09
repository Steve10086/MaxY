package com.maxy.mixin.bench;

import com.maxy.debug.SectionBenchmarkRecorder;
import com.maxy.debug.SectionBenchmarkRecorder.Phase;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStore;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionStore.class)
public abstract class SectionStoreBenchmarkMixin {
    @Unique
    private long maxy$benchmarkSaveStartNanos;

    @Unique
    private long maxy$benchmarkLoadStartNanos;

    @Unique
    private long maxy$benchmarkFlushStartNanos;

    @Unique
    private long maxy$benchmarkDeleteStartNanos;

    @Inject(method = "load", at = @At("HEAD"))
    private void maxy$benchmarkLoadHead(long pos, CallbackInfoReturnable<SectionData> cir) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkLoadStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "load", at = @At("RETURN"))
    private void maxy$benchmarkLoadReturn(long pos, CallbackInfoReturnable<SectionData> cir) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkLoadStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkLoadStartNanos;
        this.maxy$benchmarkLoadStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.STORE_LOAD, elapsed);
    }

    @Inject(method = "save(JZ)Z", at = @At("HEAD"))
    private void maxy$benchmarkSaveHead(long pos, boolean force, CallbackInfoReturnable<Boolean> cir) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkSaveStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "save(JZ)Z", at = @At("RETURN"))
    private void maxy$benchmarkSaveReturn(long pos, boolean force, CallbackInfoReturnable<Boolean> cir) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkSaveStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkSaveStartNanos;
        this.maxy$benchmarkSaveStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.STORE_SAVE, elapsed);
    }

    @Inject(method = "flush", at = @At("HEAD"))
    private void maxy$benchmarkFlushHead(CallbackInfoReturnable<Boolean> cir) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkFlushStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "flush", at = @At("RETURN"))
    private void maxy$benchmarkFlushReturn(CallbackInfoReturnable<Boolean> cir) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkFlushStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkFlushStartNanos;
        this.maxy$benchmarkFlushStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.STORE_FLUSH, elapsed);
    }

    @Inject(method = "delete", at = @At("HEAD"))
    private void maxy$benchmarkDeleteHead(long pos, CallbackInfoReturnable<Boolean> cir) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkDeleteStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "delete", at = @At("RETURN"))
    private void maxy$benchmarkDeleteReturn(long pos, CallbackInfoReturnable<Boolean> cir) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkDeleteStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkDeleteStartNanos;
        this.maxy$benchmarkDeleteStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.STORE_DELETE, elapsed);
    }
}
