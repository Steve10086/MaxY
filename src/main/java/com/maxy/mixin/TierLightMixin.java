package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.world.TierLight;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.LightLayer;

/** Nether/End biome lighting in tiered world types (TierLight): every brightness read goes through here. */
@Mixin(BlockAndTintGetter.class)
public interface TierLightMixin {
    @Inject(method = "getBrightness", at = @At("RETURN"), cancellable = true)
    private void maxy$constantLight(LightLayer layer, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
        BlockAndTintGetter getter = (BlockAndTintGetter) this;
        int floor = TierLight.floor(getter, pos);
        if (floor != TierLight.NONE) {
            cir.setReturnValue(TierLight.brightness(getter, layer, pos, cir.getReturnValueI(), floor));
        }
    }

    /** {@code max(sky - amount, block)} with the tier's sky (0) and block light. */
    @Inject(method = "getRawBrightness", at = @At("HEAD"), cancellable = true)
    private void maxy$constantRawLight(BlockPos pos, int amount, CallbackInfoReturnable<Integer> cir) {
        BlockAndTintGetter getter = (BlockAndTintGetter) this;
        int floor = TierLight.floor(getter, pos);
        if (floor != TierLight.NONE) {
            cir.setReturnValue(TierLight.rawBrightness(getter, pos, amount, floor));
        }
    }
}
