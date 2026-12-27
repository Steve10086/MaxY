package com.maxy.mixin;

import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.section.generation.NoiseRouterDagMemo;
import com.maxy.section.generation.PreliminarySurfaceLevels;

import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;

/**
 * Lets a section-bounded NoiseChunk answer {@code preliminarySurfaceLevel} over the level's full
 * noise range (see {@link PreliminarySurfaceLevels}). Vanilla's method body still runs: only the
 * two range bounds it reads are widened, so other mods' injections into it keep working. A shared
 * per-quart-column cache short-circuits repeated scans. NoiseChunks without an installed source,
 * i.e. every vanilla whole-chunk NoiseChunk, are unchanged.
 */
@Mixin(NoiseChunk.class)
public abstract class NoiseChunkMixin implements PreliminarySurfaceLevels.Target {
    @Unique
    @Nullable
    private PreliminarySurfaceLevels maxy$preliminarySurfaceLevels;

    @Unique
    @Nullable
    private NoiseRouterDagMemo.MemoVisitor maxy$memoVisitor;

    @Unique
    private DensityFunction.Visitor maxy$memo(DensityFunction.Visitor visitor) {
        NoiseRouterDagMemo.MemoVisitor memo = this.maxy$memoVisitor;
        if (memo == null) {
            memo = new NoiseRouterDagMemo.MemoVisitor(visitor);
            this.maxy$memoVisitor = memo;
        }
        return memo;
    }

    @WrapOperation(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/levelgen/NoiseRouter;mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/NoiseRouter;"))
    private NoiseRouter maxy$memoRouterMapAll(
            NoiseRouter router, DensityFunction.Visitor visitor, Operation<NoiseRouter> original) {
        return original.call(router, this.maxy$memo(visitor));
    }

    @WrapOperation(
            method = {"<init>", "cachedClimateSampler"},
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/levelgen/DensityFunction;mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/DensityFunction;"))
    private DensityFunction maxy$memoFunctionMapAll(
            DensityFunction function, DensityFunction.Visitor visitor, Operation<DensityFunction> original) {
        return original.call(function, this.maxy$memo(visitor));
    }

    @Override
    public void maxy$setPreliminarySurfaceLevels(@Nullable PreliminarySurfaceLevels levels) {
        this.maxy$preliminarySurfaceLevels = levels;
    }

    @Inject(method = "computePreliminarySurfaceLevel", at = @At("HEAD"), cancellable = true)
    private void maxy$cachedPreliminarySurfaceLevel(long packedColumnPos, CallbackInfoReturnable<Integer> cir) {
        PreliminarySurfaceLevels levels = this.maxy$preliminarySurfaceLevels;
        if (levels != null) {
            int cached = levels.cached(packedColumnPos);
            if (cached != PreliminarySurfaceLevels.MISSING) {
                cir.setReturnValue(cached);
            }
        }
    }

    @Inject(method = "computePreliminarySurfaceLevel", at = @At("RETURN"))
    private void maxy$storePreliminarySurfaceLevel(long packedColumnPos, CallbackInfoReturnable<Integer> cir) {
        PreliminarySurfaceLevels levels = this.maxy$preliminarySurfaceLevels;
        if (levels != null) {
            levels.store(packedColumnPos, cir.getReturnValueI());
        }
    }

    @WrapOperation(
            method = "computePreliminarySurfaceLevel",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseSettings;minY()I"))
    private int maxy$fullRangeMinY(NoiseSettings settings, Operation<Integer> original,
            @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) long packedColumnPos) {
        PreliminarySurfaceLevels levels = this.maxy$preliminarySurfaceLevels;
        return levels != null ? levels.range(packedColumnPos).minY() : original.call(settings);
    }

    @WrapOperation(
            method = "computePreliminarySurfaceLevel",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseSettings;height()I"))
    private int maxy$fullRangeHeight(NoiseSettings settings, Operation<Integer> original,
            @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) long packedColumnPos) {
        PreliminarySurfaceLevels levels = this.maxy$preliminarySurfaceLevels;
        return levels != null ? levels.range(packedColumnPos).height() : original.call(settings);
    }
}
