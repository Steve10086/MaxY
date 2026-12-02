package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.server.MinecraftServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** The largest world radius the server allows (it sets every level's WorldBorder absolute maximum). */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerWorldSizeMixin {
    @ModifyConstant(method = "getAbsoluteMaxWorldSize", constant = @Constant(intValue = 29999984))
    private int maxy$worldSize(int vanilla) {
        return CoordinateLimits.LIMIT;
    }
}
