package com.maxy.mixin;

import net.minecraft.gametest.framework.GameTestServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * The GameTest server starts its tests at a random column inside +-15M, which is outside the 1.0 coordinate limit
 * (CoordinateLimits). Half the limit keeps the whole test grid inside it.
 */
@Mixin(GameTestServer.class)
public abstract class GameTestSpawnRangeMixin {
    private static final int RANGE = com.maxy.world.CoordinateLimits.LIMIT / 2;

    @ModifyConstant(method = "startTests", constant = @Constant(intValue = 14999992))
    private int maxy$upper(int vanilla) {
        return RANGE;
    }

    @ModifyConstant(method = "startTests", constant = @Constant(intValue = -14999992))
    private int maxy$lower(int vanilla) {
        return -RANGE;
    }
}
