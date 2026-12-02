package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.server.dedicated.DedicatedServerProperties;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** max-world-size: its default and its clamp are the 1.0 limit. */
@Mixin(DedicatedServerProperties.class)
public abstract class DedicatedServerPropertiesWorldSizeMixin {
    @ModifyConstant(method = "<init>", constant = @Constant(intValue = 29999984))
    private int maxy$worldSize(int vanilla) {
        return CoordinateLimits.LIMIT;
    }
}
