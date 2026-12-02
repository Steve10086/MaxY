package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.core.BlockPos;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * BlockPos derives its packed layout from one number: PACKED_X_LENGTH = 1 + log2(smallestEncompassingPowerOfTwo(30000000)),
 * Z the same, Y the 64 - X - Z left over (vanilla: 26/12/26). Every pack, unpack and offset reads those fields and no other
 * class inlines them, so telling it the horizontal limit is {@link CoordinateLimits#LIMIT} gives 21/22/21: X and Z
 * +-1,048,575, Y +-2,097,151 (DimensionType.MAX_Y and MIN_Y follow from PACKED_Y_LENGTH).
 */
@Mixin(BlockPos.class)
public abstract class BlockPosPackMixin {
    @ModifyConstant(method = "<clinit>", constant = @Constant(intValue = 30000000))
    private static int maxy$horizontalLimit(int vanilla) {
        return CoordinateLimits.LIMIT;
    }
}
