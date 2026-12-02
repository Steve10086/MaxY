package com.maxy.world;

import com.maxy.MaxYMod;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;

/**
 * The deep worlds: the overworld with its bottom moved down to one of a fixed set of depths (data/maxy/dimension_type/deep_*.json and
 * worldgen/noise_settings/deep_*.json, made by scripts/make-deep-data.py). The create-world screen's depth slider picks the step.
 */
public final class DeepWorlds {
    /** Depths below y 0 in blocks, the slider's steps after "vanilla" (step 0): the heights measured in the height curve, halved. */
    public static final int[] DEPTHS = {2048, 8192, 32768, 131072, 524288, 1000000};

    private DeepWorlds() {
    }

    public static ResourceKey<DimensionType> dimensionType(int depth) {
        return ResourceKey.create(Registries.DIMENSION_TYPE, id(depth));
    }

    public static ResourceKey<NoiseGeneratorSettings> noiseSettings(int depth) {
        return ResourceKey.create(Registries.NOISE_SETTINGS, id(depth));
    }

    private static ResourceLocation id(int depth) {
        return ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, MaxYWorldTypes.DEEP_PREFIX + depth);
    }
}
