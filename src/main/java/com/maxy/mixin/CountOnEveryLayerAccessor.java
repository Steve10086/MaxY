package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement;

/** Section decoration runs {@code count_on_every_layer} on its own band (VanillaSectionFeatureDecoration). */
@Mixin(CountOnEveryLayerPlacement.class)
public interface CountOnEveryLayerAccessor {
    @Accessor("count")
    IntProvider maxy$count();
}
