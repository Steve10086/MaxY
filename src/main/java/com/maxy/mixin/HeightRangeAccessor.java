package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;

/** The deep layers' density of a height range is read off its provider (DeepBands.bottomDensity). */
@Mixin(HeightRangePlacement.class)
public interface HeightRangeAccessor {
    @Accessor("height")
    HeightProvider maxy$height();
}
