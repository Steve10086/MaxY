package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;

/** Vanilla's whole-chunk decoration, per placed feature (FeatureCosts). Section passes time their own. */
@Mixin(net.minecraft.world.level.levelgen.placement.PlacedFeature.class)
public abstract class PlacedFeatureTimingMixin {
    @WrapMethod(method = "placeWithBiomeCheck")
    private boolean maxy$timeFeature(WorldGenLevel level, ChunkGenerator generator, net.minecraft.util.RandomSource random,
            net.minecraft.core.BlockPos pos, Operation<Boolean> original) {
        if (com.maxy.section.generation.SectionDecorationContext.current() != null) {
            return original.call(level, generator, random, pos);
        }
        long start = System.nanoTime();
        try {
            return original.call(level, generator, random, pos);
        } finally {
            com.maxy.section.generation.FeatureCosts.record(com.maxy.section.generation.FeatureCosts.Path.VANILLA,
                    (net.minecraft.world.level.levelgen.placement.PlacedFeature) (Object) this, start);
        }
    }
}
