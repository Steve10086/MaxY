package com.maxy.mixin.client;

import java.util.HashMap;
import java.util.Map;

import com.maxy.client.DepthSlider;
import com.maxy.world.DeepWorlds;

import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The create-world World tab's depth slider (below the seed): picks one of the fixed depths of {@link DeepWorlds}; the overworld
 * of a world type built on vanilla's overworld settings then becomes the deep world of that depth. Other world types (flat, large
 * biomes, amplified, debug, custom) keep their own overworld and the slider is inactive for them.
 */
@Mixin(targets = "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen$WorldTab")
public abstract class WorldTabDepthMixin {
    @Inject(method = "<init>(Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;)V", at = @At("RETURN"))
    private void maxy$addDepthSlider(CreateWorldScreen screen, CallbackInfo callbackInfo) {
        WorldCreationUiState state = ((CreateWorldScreenAccessor) screen).maxy$uiState();
        int[] step = {0};
        boolean[] applying = {false};
        Runnable apply = () -> {
            if (applying[0]) {
                return;
            }
            applying[0] = true;
            try {
                state.updateDimensions((registries, dimensions) -> withDepth(registries, dimensions, step[0]));
            } finally {
                applying[0] = false;
            }
        };
        DepthSlider slider = new DepthSlider(308, 0, value -> {
            step[0] = value;
            apply.run();
        });
        DepthSlider.current = slider;
        slider.setTooltip(Tooltip.create(Component.translatable("maxy.createWorld.depth.info")));
        ((GridLayoutTabAccessor) this).maxy$layout().addChild(slider, 3, 0, 1, 2);
        // The world type resets the dimensions: the chosen depth is put back on the new overworld when it supports one.
        state.addListener(changed -> {
            slider.active = supports(changed.getSettings().selectedDimensions());
            if (step[0] != 0 && !applying[0] && slider.active
                    && !isDeep(changed.getSettings().selectedDimensions(), step[0])) {
                apply.run();
            }
        });
        slider.active = supports(state.getSettings().selectedDimensions());
    }

    /** Whether the overworld is a noise generator on vanilla's overworld settings (or already a deep world). */
    private static boolean supports(WorldDimensions dimensions) {
        LevelStem stem = dimensions.dimensions().get(LevelStem.OVERWORLD);
        if (stem == null || !(stem.generator() instanceof NoiseBasedChunkGenerator noise)) {
            return false;
        }
        ResourceKey<NoiseGeneratorSettings> key = noise.generatorSettings().unwrapKey().orElse(null);
        if (key == null) {
            return false;
        }
        if (key.equals(NoiseGeneratorSettings.OVERWORLD)) {
            return true;
        }
        for (int depth : DeepWorlds.DEPTHS) {
            if (key.equals(DeepWorlds.noiseSettings(depth))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDeep(WorldDimensions dimensions, int step) {
        LevelStem stem = dimensions.dimensions().get(LevelStem.OVERWORLD);
        return stem != null && stem.generator() instanceof NoiseBasedChunkGenerator noise
                && noise.generatorSettings().is(DeepWorlds.noiseSettings(DeepWorlds.DEPTHS[step - 1]));
    }

    private static WorldDimensions withDepth(net.minecraft.core.RegistryAccess.Frozen registries, WorldDimensions dimensions, int step) {
        LevelStem stem = dimensions.dimensions().get(LevelStem.OVERWORLD);
        if (stem == null || !(stem.generator() instanceof NoiseBasedChunkGenerator noise) || !supports(dimensions)) {
            return dimensions;
        }
        var types = registries.registryOrThrow(Registries.DIMENSION_TYPE);
        var settings = registries.registryOrThrow(Registries.NOISE_SETTINGS);
        LevelStem replaced;
        if (step == 0) {
            replaced = new LevelStem(types.getHolderOrThrow(net.minecraft.world.level.dimension.BuiltinDimensionTypes.OVERWORLD),
                    new NoiseBasedChunkGenerator(noise.getBiomeSource(), settings.getHolderOrThrow(NoiseGeneratorSettings.OVERWORLD)));
        } else {
            int depth = DeepWorlds.DEPTHS[step - 1];
            replaced = new LevelStem(types.getHolderOrThrow(DeepWorlds.dimensionType(depth)),
                    new NoiseBasedChunkGenerator(noise.getBiomeSource(), settings.getHolderOrThrow(DeepWorlds.noiseSettings(depth))));
        }
        Map<ResourceKey<LevelStem>, LevelStem> all = new HashMap<>(dimensions.dimensions());
        all.put(LevelStem.OVERWORLD, replaced);
        return new WorldDimensions(all);
    }
}
