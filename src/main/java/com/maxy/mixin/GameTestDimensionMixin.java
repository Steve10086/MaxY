package com.maxy.mixin;

import java.util.LinkedHashMap;
import java.util.Map;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.generation.SectionWorldgenEntry;

import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.WorldLoader;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * GameTest's world is the flat preset, which has no MaxY dimension: the datapack's maxy:maxy_tall is not among its
 * dimensions. Adding it gives the tests a managed level, run as real worlds run it (see
 * {@link SectionWorldgenEntry#isTestFixture}).
 */
@Mixin(GameTestServer.class)
public class GameTestDimensionMixin {
    @WrapOperation(
            method = "lambda$create$1(Lnet/minecraft/world/level/LevelSettings;Lnet/minecraft/server/WorldLoader$DataLoadContext;)Lnet/minecraft/server/WorldLoader$DataLoadOutput;",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/levelgen/presets/WorldPreset;createWorldDimensions()Lnet/minecraft/world/level/levelgen/WorldDimensions;"))
    private static WorldDimensions maxy$addTallDimension(
            WorldPreset preset,
            Operation<WorldDimensions> original,
            @Local(argsOnly = true) WorldLoader.DataLoadContext context) {
        WorldDimensions dimensions = original.call(preset);
        ResourceKey<LevelStem> key = SectionWorldgenEntry.TALL_STEM;
        LevelStem tall = context.datapackDimensions().registryOrThrow(Registries.LEVEL_STEM).get(key);
        if (tall == null) {
            throw new IllegalStateException("The datapack dimension " + key.location() + " is missing");
        }
        Map<ResourceKey<LevelStem>, LevelStem> stems = new LinkedHashMap<>(dimensions.dimensions());
        stems.put(key, tall);
        return new WorldDimensions(stems);
    }
}
