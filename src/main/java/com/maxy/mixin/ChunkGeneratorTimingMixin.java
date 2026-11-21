package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.generation.GenerationTimings;

import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;

/** Times vanilla {@code applyBiomeDecoration} (see {@link GenerationTimings}). Pure measurement. */
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorTimingMixin {

    @WrapMethod(method = "applyBiomeDecoration")
    private void maxy$timeDecoration(
            WorldGenLevel level,
            ChunkAccess chunk,
            StructureManager structureManager,
            Operation<Void> original) {
        long start = com.maxy.section.generation.GenerationTimings.start();
        try {
            original.call(level, chunk, structureManager);
        } finally {
            GenerationTimings.record(GenerationTimings.Path.VANILLA, GenerationTimings.Stage.FEATURES, start);
        }
    }
}
