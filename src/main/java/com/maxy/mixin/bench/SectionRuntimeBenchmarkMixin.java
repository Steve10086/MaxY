package com.maxy.mixin.bench;

import com.maxy.debug.SectionBenchmarkRecorder;
import com.maxy.debug.SectionBenchmarkRecorder.Phase;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionRuntime.SectionAccessResult;

import net.minecraft.world.level.chunk.LevelChunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionRuntime.class)
public abstract class SectionRuntimeBenchmarkMixin {
    @Unique
    private long maxy$benchmarkMaterializeStartNanos;

    @Unique
    private long maxy$benchmarkDematerializeStartNanos;

    @Unique
    private long maxy$benchmarkChunkLoadStartNanos;

    @Unique
    private long maxy$benchmarkChunkUnloadStartNanos;

    @Inject(method = "touchSectionAccess", at = @At("HEAD"))
    private void maxy$benchmarkTouchSectionAccess(long pos, CallbackInfo ci) {
        SectionBenchmarkRecorder.recordCall(Phase.TOUCH_SECTION_ACCESS);
    }

    @Inject(method = "ensureSectionAccess", at = @At("HEAD"))
    private void maxy$benchmarkEnsureSectionAccess(
            long pos,
            FullSectionStatus status,
            CallbackInfoReturnable<SectionAccessResult> cir) {
        SectionBenchmarkRecorder.recordCall(Phase.ENSURE_SECTION_ACCESS);
    }

    @Inject(method = "materializeSection", at = @At("HEAD"))
    private void maxy$benchmarkMaterializeHead(long pos, CallbackInfo ci) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkMaterializeStartNanos = System.nanoTime();
            SectionBenchmarkRecorder.enterMaterialize();
        }
    }

    @Inject(method = "materializeSection", at = @At("RETURN"))
    private void maxy$benchmarkMaterializeReturn(long pos, CallbackInfo ci) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkMaterializeStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkMaterializeStartNanos;
        this.maxy$benchmarkMaterializeStartNanos = 0L;
        SectionBenchmarkRecorder.exitMaterialize();
        SectionBenchmarkRecorder.record(Phase.MATERIALIZE, elapsed);
    }

    @Inject(method = "dematerializeSection", at = @At("HEAD"))
    private void maxy$benchmarkDematerializeHead(long pos, CallbackInfo ci) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkDematerializeStartNanos = System.nanoTime();
            SectionBenchmarkRecorder.enterDematerialize();
        }
    }

    @Inject(method = "dematerializeSection", at = @At("RETURN"))
    private void maxy$benchmarkDematerializeReturn(long pos, CallbackInfo ci) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkDematerializeStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkDematerializeStartNanos;
        this.maxy$benchmarkDematerializeStartNanos = 0L;
        SectionBenchmarkRecorder.exitDematerialize();
        SectionBenchmarkRecorder.record(Phase.DEMATERIALIZE, elapsed);
    }

    @Inject(method = "onChunkLoad", at = @At("HEAD"))
    private void maxy$benchmarkChunkLoadHead(LevelChunk chunk, CallbackInfo ci) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkChunkLoadStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "onChunkLoad", at = @At("RETURN"))
    private void maxy$benchmarkChunkLoadReturn(LevelChunk chunk, CallbackInfo ci) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkChunkLoadStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkChunkLoadStartNanos;
        this.maxy$benchmarkChunkLoadStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.CHUNK_LOAD, elapsed);
    }

    @Inject(method = "onChunkUnload", at = @At("HEAD"))
    private void maxy$benchmarkChunkUnloadHead(LevelChunk chunk, CallbackInfo ci) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkChunkUnloadStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "onChunkUnload", at = @At("RETURN"))
    private void maxy$benchmarkChunkUnloadReturn(LevelChunk chunk, CallbackInfo ci) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkChunkUnloadStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkChunkUnloadStartNanos;
        this.maxy$benchmarkChunkUnloadStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.CHUNK_UNLOAD, elapsed);
    }
}
