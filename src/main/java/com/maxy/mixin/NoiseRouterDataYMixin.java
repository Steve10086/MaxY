package com.maxy.mixin;

import net.minecraft.world.level.levelgen.NoiseRouterData;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Vanilla's {@code y} density function is {@code y_clamped_gradient(MIN_Y * 2, MAX_Y * 2, ...)}, built from
 * DimensionType.MIN_Y and MAX_Y. Those follow BlockPos's packing (CoordinateLimits), so they are ten times larger
 * than the 1.21 data files that define the same function (from_y -4064, to_y 4062). The function is the identity
 * inside its range and clamps outside it, which the overworld's column windows and the noise settings that use it
 * were written against: it keeps vanilla's range, so the code-built settings equal the data files again
 * (VanillaColumnWindows.matchesVanilla) and no density function changes.
 */
@Mixin(NoiseRouterData.class)
public abstract class NoiseRouterDataYMixin {
    private static final int VANILLA_MIN_Y_TWICE = -4064;
    private static final int VANILLA_MAX_Y_TWICE = 4062;

    @ModifyVariable(method = "bootstrap", at = @At("STORE"), ordinal = 0)
    private static int maxy$yFrom(int derived) {
        return VANILLA_MIN_Y_TWICE;
    }

    @ModifyVariable(method = "bootstrap", at = @At("STORE"), ordinal = 1)
    private static int maxy$yTo(int derived) {
        return VANILLA_MAX_Y_TWICE;
    }
}
