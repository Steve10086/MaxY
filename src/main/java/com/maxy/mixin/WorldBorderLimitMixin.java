package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.world.level.border.WorldBorder;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * The border's absolute maximum radius (every extent clamps its bounds to it) is the 1.0 limit by default, so the default
 * border of 59,999,970 blocks is cut to +-LIMIT.
 */
@Mixin(WorldBorder.class)
public abstract class WorldBorderLimitMixin {
    @ModifyConstant(method = "<init>", constant = @Constant(intValue = 29999984))
    private int maxy$absoluteMaxSize(int vanilla) {
        return CoordinateLimits.LIMIT;
    }
}
