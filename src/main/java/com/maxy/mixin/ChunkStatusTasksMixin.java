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
            com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 3);
            cir.setReturnValue(SectionRuntime.prepareColumnMetadataForGeneration(context.level(), chunk.getPos())
                    .thenApply(ignored -> chunk));
        }
    }

    /**
     * Vanilla fills biomes for every section of the column: O(height). Sections fill their own at
     * section NOISE; until a section is loaded its biome queries come from the biome source
     * (ChunkAccessMixin).
     */
    @Inject(method = "generateBiomes", at = @At("HEAD"), cancellable = true)
    private static void maxy$deferBiomes(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (SectionWorldgenEntry.ownsBiomes(context.level())) {
            com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 2);
            ((com.maxy.section.generation.NoiseBiomeChunk) chunk).maxy$useNoiseBiomes(context.level());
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
            com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 4);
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
            com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 5);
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
            com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 6);
            cir.setReturnValue(CompletableFuture.completedFuture(chunk));
        }
    }

    @Inject(method = "generateStructureStarts", at = @At("HEAD"))
    private static void maxy$timeline0(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 0);
    }

    @Inject(method = "generateStructureReferences", at = @At("HEAD"))
    private static void maxy$timeline1(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 1);
    }

    @Inject(method = "generateBiomes", at = @At("HEAD"))
    private static void maxy$timeline2(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 2);
    }

    @Inject(method = "generateNoise", at = @At("HEAD"))
    private static void maxy$timeline3(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!SectionWorldgenEntry.isManaged(context.level())) {
            com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 3);
        }
    }

    @Inject(method = "generateSurface", at = @At("HEAD"))
    private static void maxy$timeline4(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!SectionWorldgenEntry.isManaged(context.level())) {
            com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 4);
        }
    }

    @Inject(method = "generateCarvers", at = @At("HEAD"))
    private static void maxy$timeline5(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!SectionWorldgenEntry.isManaged(context.level())) {
            com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 5);
        }
    }

    @Inject(method = "generateFeatures", at = @At("HEAD"))
    private static void maxy$timeline6(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!SectionWorldgenEntry.isManaged(context.level())) {
            com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 6);
        }
    }

    @Inject(method = "initializeLight", at = @At("HEAD"), cancellable = true)
    private static void maxy$timeline7(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 7);
        if (SectionWorldgenEntry.isManaged(context.level()) && chunk.getHighestFilledSectionIndex() == -1) {
            if (chunk instanceof net.minecraft.world.level.chunk.ProtoChunk proto) {
                proto.setLightEngine(context.lightEngine());
            }
            context.lightEngine().setLightEnabled(chunk.getPos(), true);
            cir.setReturnValue(CompletableFuture.completedFuture(chunk));
        }
    }

    @Inject(method = "light", at = @At("HEAD"), cancellable = true)
    private static void maxy$timeline8(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 8);
        if (SectionWorldgenEntry.isManaged(context.level()) && chunk.getHighestFilledSectionIndex() == -1) {
            chunk.setLightCorrect(true);
            cir.setReturnValue(CompletableFuture.completedFuture(chunk));
        }
    }

    @Inject(method = "generateSpawn", at = @At("HEAD"))
    private static void maxy$timeline9(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 9);
    }

    @Inject(method = "full", at = @At("HEAD"))
    private static void maxy$timeline10(
            WorldGenContext context,
            ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        com.maxy.section.generation.ChunkStatusTimeline.mark(context.level(), chunk.getPos(), 10);
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.fullStart(chunk.getPos().toLong()); // TEMP measurement
        }
    }
}
