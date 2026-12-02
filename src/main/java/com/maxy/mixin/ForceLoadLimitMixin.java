package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.server.commands.ForceLoadCommand;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** /forceload accepts columns inside the 1.0 limit. */
@Mixin(ForceLoadCommand.class)
public abstract class ForceLoadLimitMixin {
    @ModifyConstant(method = "changeForceLoad", constant = @Constant(intValue = 30000000))
    private static int maxy$upper(int vanilla) {
        return CoordinateLimits.LIMIT;
    }

    @ModifyConstant(method = "changeForceLoad", constant = @Constant(intValue = -30000000))
    private static int maxy$lower(int vanilla) {
        return -CoordinateLimits.LIMIT;
    }
}
