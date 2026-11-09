package com.maxy.mixin;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import com.maxy.section.SectionLightEngineAccess;
import com.maxy.section.SectionLightStorageAccess;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.util.thread.ProcessorMailbox;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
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
    private final AtomicBoolean maxy$updateScheduled = new AtomicBoolean();

    @Override
    public void maxy$disableSection(SectionPos pos) {
        this.maxy$sectionLightOperations.add(new long[] {pos.asLong(), 0L});
        this.maxy$schedule();
    }

    @Override
    public void maxy$enableSection(SectionPos pos) {
        this.maxy$sectionLightOperations.add(new long[] {pos.asLong(), MAXY_ENABLE});
        this.maxy$schedule();
    }

    @Override
    public void maxy$checkBlock(BlockPos pos) {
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

            LayerLightEventListener listener = ((LevelLightEngine) (Object) this).getLayerListener(LightLayer.BLOCK);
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

    @Redirect(
            method = "lambda$initializeLight$19(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private LevelChunkSection[] maxy$getSections(ChunkAccess chunk) {
        if (chunk instanceof ImposterProtoChunk imposter) {
            return ((ChunkAccessAccessor) imposter.getWrapped()).maxy$getSectionsArray();
        }

        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
    }
}
