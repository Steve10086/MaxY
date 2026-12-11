package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.placement.HeightmapPlacement;

/** The column plan notes which heightmap a candidate's height came from (ColumnFeaturePlan). */
@Mixin(HeightmapPlacement.class)
public interface HeightmapPlacementAccessor {
    @Accessor("heightmap")
    Heightmap.Types maxy$heightmap();
}
