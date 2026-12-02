package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.world.level.LevelReader;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** getMaxLocalRawBrightness answers full brightness outside the horizontal bounds: the 1.0 limit, not 30M. */
@Mixin(LevelReader.class)
public interface LevelReaderBoundsMixin {
    @ModifyConstant(method = "getMaxLocalRawBrightness(Lnet/minecraft/core/BlockPos;I)I", constant = @Constant(intValue = 30000000))
    private int maxy$upper(int vanilla) {
        return CoordinateLimits.LIMIT;
    }

    @ModifyConstant(method = "getMaxLocalRawBrightness(Lnet/minecraft/core/BlockPos;I)I", constant = @Constant(intValue = -30000000))
    private int maxy$lower(int vanilla) {
        return -CoordinateLimits.LIMIT;
    }
}
