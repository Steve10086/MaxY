package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.generation.GenerationTimings;

import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * Times the noise generator methods both vanilla chunk generation and section generation call
 * (see {@link GenerationTimings}). Pure measurement: every call proceeds unchanged.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class GeneratorTimingMixin {
    @WrapMethod(method = "doFill")
    private ChunkAccess maxy$timeFill(
            Blender blender,
            StructureManager structureManager,
            RandomState random,
            ChunkAccess chunk,
            int minCellY,
            int cellCountY,
            Operation<ChunkAccess> original) {
        long start = com.maxy.section.generation.GenerationTimings.start();
        try {
            return original.call(blender, structureManager, random, chunk, minCellY, cellCountY);
        } finally {
            GenerationTimings.record(GenerationTimings.pathOf(chunk), GenerationTimings.Stage.NOISE, start);
        }
    }

    @WrapMethod(method = "buildSurface(Lnet/minecraft/server/level/WorldGenRegion;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/chunk/ChunkAccess;)V")
    private void maxy$timeSurface(
            WorldGenRegion level,
            StructureManager structureManager,
            RandomState random,
            ChunkAccess chunk,
            Operation<Void> original) {
        long start = com.maxy.section.generation.GenerationTimings.start();
        try {
            original.call(level, structureManager, random, chunk);
        } finally {
            GenerationTimings.record(GenerationTimings.pathOf(chunk), GenerationTimings.Stage.SURFACE, start);
        }
    }

    @WrapMethod(method = "applyCarvers")
    private void maxy$timeCarvers(
            WorldGenRegion level,
            long seed,
            RandomState random,
            BiomeManager biomeManager,
            StructureManager structureManager,
            ChunkAccess chunk,
            GenerationStep.Carving step,
            Operation<Void> original) {
        long start = com.maxy.section.generation.GenerationTimings.start();
        try {
            original.call(level, seed, random, biomeManager, structureManager, chunk, step);
        } finally {
            GenerationTimings.record(GenerationTimings.pathOf(chunk), GenerationTimings.Stage.CARVERS, start);
        }
    }
}
