package com.maxy.mixin;

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.section.SectionRuntime;
import com.maxy.section.contract.VanillaCompat;
import com.maxy.section.generation.SectionWorldgenEntry;

import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;

/**
 * P3 worldgen entry: for managed levels, vanilla must not run the column block-generation stages.
 * Sections are produced by the section driver from the active view instead.
 */
@VanillaCompat("P3 worldgen entry replaces the vanilla whole-column block generation stages")
@Mixin(ChunkStatusTasks.class)
public abstract class ChunkStatusTasksMixin {
    @Inject(method = "generateNoise", at = @At("HEAD"), cancellable = true)
    private static void maxy$deferNoise(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (SectionWorldgenEntry.isManaged(context.level())) {
            SectionRuntime.ensureColumnMetadataForGeneration(context.level(), chunk.getPos());
            cir.setReturnValue(CompletableFuture.completedFuture(chunk));
        }
    }

    @Inject(method = "generateSurface", at = @At("HEAD"), cancellable = true)
    private static void maxy$deferSurface(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (SectionWorldgenEntry.isManaged(context.level())) {
            cir.setReturnValue(CompletableFuture.completedFuture(chunk));
        }
    }

    @Inject(method = "generateCarvers", at = @At("HEAD"), cancellable = true)
    private static void maxy$deferCarvers(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (SectionWorldgenEntry.isManaged(context.level())) {
            cir.setReturnValue(CompletableFuture.completedFuture(chunk));
        }
    }

    @Inject(method = "generateFeatures", at = @At("HEAD"), cancellable = true)
    private static void maxy$deferFeatures(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (SectionWorldgenEntry.isManaged(context.level())) {
            cir.setReturnValue(CompletableFuture.completedFuture(chunk));
        }
    }
}
