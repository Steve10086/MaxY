package com.maxy.mixin;

import net.minecraft.world.level.levelgen.Heightmap;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Lets section generation keep a managed column's heightmaps in step with installed sections. */
@Mixin(Heightmap.class)
public interface HeightmapAccessor {
    @Invoker("setHeight")
    void maxy$setHeight(int x, int z, int value);
}
