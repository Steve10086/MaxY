package com.maxy.mixin;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import com.maxy.section.SectionLightEngineAccess;
import com.maxy.section.SectionLightStorageAccess;
import com.maxy.section.SectionRuntime;
import com.maxy.section.contract.VanillaCompat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.util.thread.ProcessorMailbox;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.LevelLightEngine;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@VanillaCompat
@Mixin(ThreadedLevelLightEngine.class)
public abstract class ThreadedLevelLightEngineMixin implements SectionLightEngineAccess {
    @Unique
    private static final long MAXY_ENABLE = 1L;

    @Unique
    private static final long MAXY_CHECK = 2L;

    @Shadow
    @Final
    private ProcessorMailbox<Runnable> taskMailbox;

    @Shadow
    private void runUpdate() {
    }

    @Unique
    private final ConcurrentLinkedQueue<long[]> maxy$sectionLightOperations = new ConcurrentLinkedQueue<>();

    @Unique
    private static final ThreadLocal<int[]> MAXY_LIGHT_SECTION_YS = new ThreadLocal<>();

    @Unique
    private final AtomicBoolean maxy$updateScheduled = new AtomicBoolean();

    @Override
    public void maxy$disableSection(SectionPos pos) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.LIGHT_OPS_DISABLE.incrementAndGet(); // TEMP measurement
        }
        this.maxy$sectionLightOperations.add(new long[] {pos.asLong(), 0L});
        this.maxy$schedule();
    }

    @Override
    public void maxy$enableSection(SectionPos pos) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.LIGHT_OPS_ENABLE.incrementAndGet(); // TEMP measurement
        }
        this.maxy$sectionLightOperations.add(new long[] {pos.asLong(), MAXY_ENABLE});
        this.maxy$schedule();
    }

    @Override
    public void maxy$checkBlock(BlockPos pos) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.LIGHT_OPS_CHECK.incrementAndGet(); // TEMP measurement
        }
        this.maxy$sectionLightOperations.add(new long[] {pos.asLong(), MAXY_CHECK});
        this.maxy$schedule();
    }

    @Override
    public boolean maxy$hasPendingWork() {
        return !this.maxy$sectionLightOperations.isEmpty()
                || this.maxy$updateScheduled.get()
                || ((LevelLightEngine) (Object) this).hasLightWork();
    }

    @Unique
    private void maxy$schedule() {
        if (!this.maxy$updateScheduled.compareAndSet(false, true)) {
            return;
        }

        this.taskMailbox.tell(() -> {
            try {
                this.runUpdate();
            } finally {
                this.maxy$updateScheduled.set(false);
            }

            if (!this.maxy$sectionLightOperations.isEmpty()
                    || ((LevelLightEngine) (Object) this).hasLightWork()) {
                this.maxy$schedule();
            }
        });
    }

    @Inject(method = "runUpdate", at = @At("HEAD"))
    private void maxy$drainSectionLightOperations(CallbackInfo ci) {
        long[] operation;
        while ((operation = this.maxy$sectionLightOperations.poll()) != null) {
            if (operation[1] == MAXY_CHECK) {
                LayerLightEventListener listener = ((LevelLightEngine) (Object) this).getLayerListener(LightLayer.BLOCK);
                if (listener instanceof LightEngine<?, ?> lightEngine) {
                    lightEngine.checkBlock(BlockPos.of(operation[0]));
                }
                continue;
            }

            for (LightLayer layer : LightLayer.values()) {
                LayerLightEventListener listener =
                        ((LevelLightEngine) (Object) this).getLayerListener(layer);
                if (listener instanceof LightEngineAccessor accessor
                        && accessor.maxy$getStorage() instanceof SectionLightStorageAccess storage) {
                    if (operation[1] == MAXY_ENABLE) {
                        storage.maxy$enableSection(operation[0]);
                    } else {
                        storage.maxy$disableSection(operation[0]);
                    }
                }
            }
        }
    }

    @Redirect(
            method = "lambda$initializeLight$19(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private LevelChunkSection[] maxy$getSections(ChunkAccess chunk) {
        LevelChunk managed = maxy$managedChunk(chunk);
        SectionRuntime runtime = maxy$runtimeFor(chunk);
        if (runtime != null && managed != null) {
            MAXY_LIGHT_SECTION_YS.set(runtime.getLoadedSectionYsForLight(managed));
            return runtime.getLoadedSectionsForLight(managed);
        }

        MAXY_LIGHT_SECTION_YS.remove();
        return com.maxy.section.ColumnSections.denseSnapshot(chunk);
    }

    @Redirect(
            method = "lambda$initializeLight$19(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getSectionsCount()I"))
    private int maxy$getSectionsCount(ChunkAccess chunk) {
        LevelChunk managed = maxy$managedChunk(chunk);
        SectionRuntime runtime = maxy$runtimeFor(chunk);
        if (runtime != null && managed != null) {
            return runtime.getLoadedSectionCountForLight(managed);
        }

        return chunk.getSectionsCount();
    }

    @Redirect(
            method = "lambda$initializeLight$19(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/LevelHeightAccessor;getSectionYFromSectionIndex(I)I"))
    private int maxy$getSectionY(LevelHeightAccessor heightAccessor, int index) {
        int[] sectionYs = MAXY_LIGHT_SECTION_YS.get();
        if (sectionYs != null && index >= 0 && index < sectionYs.length) {
            return sectionYs[index];
        }

        return heightAccessor.getSectionYFromSectionIndex(index);
    }

    @Unique
    private static LevelChunk maxy$managedChunk(ChunkAccess chunk) {
        if (chunk instanceof LevelChunk levelChunk) {
            return levelChunk;
        }

        if (chunk instanceof ImposterProtoChunk imposter
                && imposter.getWrapped() instanceof LevelChunk levelChunk) {
            return levelChunk;
        }

        return null;
    }

    @Unique
    private static SectionRuntime maxy$runtimeFor(ChunkAccess chunk) {
        LevelChunk managed = maxy$managedChunk(chunk);
        if (managed == null || !(managed.getLevel() instanceof ServerLevel serverLevel)) {
            return null;
        }

        return SectionRuntime.get(serverLevel);
    }
}
