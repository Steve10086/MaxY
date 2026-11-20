package com.maxy.mixin.client;

import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.world.TierRules;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.CompassItemPropertyFunction;
import net.minecraft.core.GlobalPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.CompassItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;

/** Tiered world types on the client: compasses and clocks spin where the tier is not natural. */
public final class TierRulesClientMixin {
    private TierRulesClientMixin() {
    }

    @Mixin(targets = "net.minecraft.client.renderer.item.ItemProperties$1")
    public abstract static class Clock {
        @WrapOperation(method = "unclampedCall", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/ClientLevel;dimensionType()Lnet/minecraft/world/level/dimension/DimensionType;"))
        private DimensionType maxy$tier(ClientLevel level, Operation<DimensionType> original, @Local Entity entity) {
            return TierRules.at(level, entity.blockPosition());
        }
    }

    @Mixin(CompassItemPropertyFunction.class)
    public abstract static class Compass {
        @WrapMethod(method = "unclampedCall")
        private float maxy$holder(ItemStack stack, @Nullable ClientLevel level, @Nullable LivingEntity entity, int seed,
                Operation<Float> original) {
            Entity holder = entity != null ? entity : stack.getEntityRepresentation();
            TierRules.COMPASS_HOLDER.set(holder);
            try {
                return original.call(stack, level, entity, seed);
            } finally {
                TierRules.COMPASS_HOLDER.remove();
            }
        }
    }

    @Mixin(CompassItem.class)
    public abstract static class CompassTarget {
        @WrapMethod(method = "getSpawnPosition")
        private static GlobalPos maxy$tier(Level level, Operation<GlobalPos> original) {
            Entity holder = TierRules.COMPASS_HOLDER.get();
            if (holder != null && !TierRules.at(level, holder.blockPosition()).natural()) {
                return null;
            }
            return original.call(level);
        }
    }
}
