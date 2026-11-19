package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.section.generation.SectionDecorationContext;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * Section-band filter for feature placement (see {@link SectionDecorationContext}). Wraps only the
 * {@code ConfiguredFeature.place} call in the {@code forEach} lambda of
 * {@code PlacedFeature.placeWithContext}: the method, its placement modifiers and other mods'
 * injections run as in vanilla. Without an active section decoration pass this is a pass-through.
 */
@Mixin(PlacedFeature.class)
public abstract class PlacedFeatureMixin {
    @WrapOperation(
            method = "lambda$placeWithContext$4",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/levelgen/feature/ConfiguredFeature;place(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
    private static boolean maxy$placeInSectionBand(
            ConfiguredFeature<?, ?> feature,
            WorldGenLevel level,
            ChunkGenerator generator,
            RandomSource random,
            BlockPos pos,
            Operation<Boolean> original) {
        SectionDecorationContext context = SectionDecorationContext.current();
        if (context == null || context.nested()) {
            return original.call(feature, level, generator, random, pos);
        }

        int positionIndex = context.nextPosition();
        // Snow and ice are placed per section on the section's own surface (SnowAndFreezeFeatureMixin),
        // not by the section holding the placement origin (the level bottom).
        if (!context.inBand(pos.getY())
                && !(feature.feature() instanceof net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature)) {
            return false;
        }
        context.enterPlacement();
        try {
            return original.call(feature, level, generator, context.positionRandom(positionIndex), pos);
        } finally {
            context.exitPlacement();
        }
    }
}
