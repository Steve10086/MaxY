package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.world.TierLight;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.LightLayer;

/**
 * Sodium meshes chunks from its own level slice, which overrides the brightness reads that
 * {@code TierLightMixin} hooks on {@link BlockAndTintGetter}: the same Nether/End biome lighting
 * there. Skipped when Sodium is not installed.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.world.LevelSlice", remap = false)
public abstract class SodiumTierLightMixin {
    @Inject(method = "getBrightness", at = @At("RETURN"), cancellable = true)
    private void maxy$constantLight(LightLayer layer, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
        BlockAndTintGetter getter = (BlockAndTintGetter) (Object) this;
        int floor = TierLight.floor(getter, pos);
        if (floor != TierLight.NONE) {
            cir.setReturnValue(TierLight.brightness(getter, layer, pos, cir.getReturnValueI(), floor));
        }
    }

    @Inject(method = "getRawBrightness", at = @At("HEAD"), cancellable = true)
    private void maxy$constantRawLight(BlockPos pos, int amount, CallbackInfoReturnable<Integer> cir) {
        BlockAndTintGetter getter = (BlockAndTintGetter) (Object) this;
        int floor = TierLight.floor(getter, pos);
        if (floor != TierLight.NONE) {
            cir.setReturnValue(TierLight.rawBrightness(getter, pos, amount, floor));
        }
    }
}
