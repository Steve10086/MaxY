package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.section.generation.NoiseRouterDagMemo;

import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Short-circuits repeated traversals of the same input {@link DensityFunction} node identity during
 * {@code NoiseChunk}'s {@code NoiseRouter.mapAll(this::wrap)} via {@link NoiseRouterDagMemo.MemoVisitor}.
 * Plain callers passing any other {@link DensityFunction.Visitor} incur only a single {@code instanceof}
 * check and run unchanged.
 */
@Mixin(targets = {
        "net.minecraft.world.level.levelgen.DensityFunctions$HolderHolder",
        "net.minecraft.world.level.levelgen.DensityFunctions$Spline",
        "net.minecraft.world.level.levelgen.DensityFunctions$Ap2",
        "net.minecraft.world.level.levelgen.DensityFunctions$MulOrAdd",
        "net.minecraft.world.level.levelgen.DensityFunctions$ShiftedNoise",
        "net.minecraft.world.level.levelgen.DensityFunctions$Clamp",
        "net.minecraft.world.level.levelgen.DensityFunctions$RangeChoice",
        "net.minecraft.world.level.levelgen.DensityFunctions$WeirdScaledSampler"
})
public abstract class DensityFunctionMemoMixin {
    @Inject(
            method = "mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/DensityFunction;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$memoGet(DensityFunction.Visitor visitor, CallbackInfoReturnable<DensityFunction> cir) {
        if (visitor instanceof NoiseRouterDagMemo.MemoVisitor memo) {
            DensityFunction cached = memo.get((DensityFunction) (Object) this);
            if (cached != null) {
                cir.setReturnValue(cached);
            }
        }
    }

    @Inject(
            method = "mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/DensityFunction;",
            at = @At("RETURN"))
    private void maxy$memoPut(DensityFunction.Visitor visitor, CallbackInfoReturnable<DensityFunction> cir) {
        if (visitor instanceof NoiseRouterDagMemo.MemoVisitor memo) {
            memo.put((DensityFunction) (Object) this, cir.getReturnValue());
        }
    }
}
