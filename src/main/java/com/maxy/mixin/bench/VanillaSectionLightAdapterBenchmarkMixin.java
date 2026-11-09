package com.maxy.mixin.bench;

import com.maxy.debug.SectionBenchmarkRecorder;
import com.maxy.debug.SectionBenchmarkRecorder.Phase;
import com.maxy.section.VanillaSectionLightAdapter;

import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VanillaSectionLightAdapter.class)
public abstract class VanillaSectionLightAdapterBenchmarkMixin {
    @Unique
    private long maxy$benchmarkLightLoadStartNanos;

    @Unique
    private long maxy$benchmarkLightUnloadStartNanos;

    @Inject(method = "onSectionLoaded", at = @At("HEAD"))
    private void maxy$benchmarkLightLoadHead(
            long pos,
            LevelChunk chunk,
            LevelChunkSection section,
            CallbackInfo ci) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkLightLoadStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "onSectionLoaded", at = @At("RETURN"))
    private void maxy$benchmarkLightLoadReturn(
            long pos,
            LevelChunk chunk,
            LevelChunkSection section,
            CallbackInfo ci) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkLightLoadStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkLightLoadStartNanos;
        this.maxy$benchmarkLightLoadStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.LIGHT_SECTION_LOAD, elapsed);
    }

    @Inject(method = "onSectionUnloaded", at = @At("HEAD"))
    private void maxy$benchmarkLightUnloadHead(long pos, LevelChunk chunk, CallbackInfo ci) {
        if (SectionBenchmarkRecorder.ENABLED) {
            this.maxy$benchmarkLightUnloadStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "onSectionUnloaded", at = @At("RETURN"))
    private void maxy$benchmarkLightUnloadReturn(long pos, LevelChunk chunk, CallbackInfo ci) {
        if (!SectionBenchmarkRecorder.ENABLED || this.maxy$benchmarkLightUnloadStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - this.maxy$benchmarkLightUnloadStartNanos;
        this.maxy$benchmarkLightUnloadStartNanos = 0L;
        SectionBenchmarkRecorder.record(Phase.LIGHT_SECTION_UNLOAD, elapsed);
    }
}
