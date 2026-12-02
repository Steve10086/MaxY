package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.server.network.ServerGamePacketListenerImpl;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** The positions a client may report are clamped to the 1.0 limit on every axis (vanilla: 30M horizontal, 20M vertical). */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketLimitMixin {
    @ModifyConstant(method = "clampHorizontal", constant = @Constant(doubleValue = 3.0E7))
    private static double maxy$horizontalUpper(double vanilla) {
        return CoordinateLimits.LIMIT_D;
    }

    @ModifyConstant(method = "clampHorizontal", constant = @Constant(doubleValue = -3.0E7))
    private static double maxy$horizontalLower(double vanilla) {
        return -CoordinateLimits.LIMIT_D;
    }

    @ModifyConstant(method = "clampVertical", constant = @Constant(doubleValue = 2.0E7))
    private static double maxy$verticalUpper(double vanilla) {
        return CoordinateLimits.LIMIT_D;
    }

    @ModifyConstant(method = "clampVertical", constant = @Constant(doubleValue = -2.0E7))
    private static double maxy$verticalLower(double vanilla) {
        return -CoordinateLimits.LIMIT_D;
    }
}
