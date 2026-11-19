package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.world.entity.ai.village.poi.PoiSection;

@Mixin(PoiSection.class)
public interface PoiSectionAccessor {
    @Invoker("isValid")
    boolean maxy$isValid();
}
