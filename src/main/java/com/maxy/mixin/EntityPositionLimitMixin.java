package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.world.entity.Entity;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** absMoveTo clamps horizontal positions to the 1.0 limit. */
@Mixin(Entity.class)
public abstract class EntityPositionLimitMixin {
    @ModifyConstant(method = "absMoveTo(DDD)V", constant = @Constant(doubleValue = 3.0E7))
    private double maxy$upper(double vanilla) {
        return CoordinateLimits.LIMIT_D;
    }

    @ModifyConstant(method = "absMoveTo(DDD)V", constant = @Constant(doubleValue = -3.0E7))
    private double maxy$lower(double vanilla) {
        return -CoordinateLimits.LIMIT_D;
    }
}
