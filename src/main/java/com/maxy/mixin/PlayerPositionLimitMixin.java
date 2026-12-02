package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.world.entity.player.Player;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** Each tick a player is pulled back inside the horizontal limit (vanilla 29,999,999). */
@Mixin(Player.class)
public abstract class PlayerPositionLimitMixin {
    @ModifyConstant(method = "tick", constant = @Constant(doubleValue = 2.9999999E7))
    private double maxy$upper(double vanilla) {
        return CoordinateLimits.LIMIT_D - 1;
    }

    @ModifyConstant(method = "tick", constant = @Constant(doubleValue = -2.9999999E7))
    private double maxy$lower(double vanilla) {
        return -CoordinateLimits.LIMIT_D + 1;
    }
}
