package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.generation.ColumnNoiseWindows;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Base height and base column (structure placement, {@code getBaseHeight}) of a generator with a
 * ColumnNoiseWindow: vanilla's top-down scan runs over the column's window instead of the whole
 * noise range, matching the column heightmaps.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseColumnWindowMixin {
    @WrapOperation(method = "iterateNoiseColumn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/NoiseSettings;clampToHeightAccessor(Lnet/minecraft/world/level/LevelHeightAccessor;)Lnet/minecraft/world/level/levelgen/NoiseSettings;"))
    private NoiseSettings maxy$columnWindow(NoiseSettings settings, LevelHeightAccessor level, Operation<NoiseSettings> original,
            @Local(argsOnly = true) RandomState random, @Local(argsOnly = true, ordinal = 0) int x,
            @Local(argsOnly = true, ordinal = 1) int z) {
        NoiseSettings full = original.call(settings, level);
        NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) (Object) this;
        return ColumnNoiseWindows.windowed(generator)
                ? ColumnNoiseWindows.forColumn(generator, full, SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z), random)
                : full;
    }
}
