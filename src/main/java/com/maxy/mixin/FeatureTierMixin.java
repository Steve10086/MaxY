package com.maxy.mixin;

import java.util.stream.Stream;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.world.DeepBands;
import com.maxy.world.TierContext;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;

/**
 * Tiered world types: a placed feature of one tier (by the biomes that list it) places as if its
 * tier were its native dimension, like structures (TierContext):
 * <ul>
 *   <li>heightmaps are its tier's only (HeightBand), so an overworld tree is planted on the
 *   overworld ground, not on the End island above it;</li>
 *   <li>height anchors resolve against the tier's native bottom and depth, and height ranges are
 *   moved into the tier (an overworld ore at "80 above the bottom" stays in the overworld);</li>
 *   <li>the decoration origin is the tier's bottom instead of the world's.</li>
 * </ul>
 * Nested placements keep the outer feature's context.
 */
public final class FeatureTierMixin {
    private FeatureTierMixin() {
    }

    @Mixin(PlacedFeature.class)
    public abstract static class Placed {
        @WrapMethod(method = "placeWithContext")
        private boolean maxy$placeInTier(PlacementContext context, RandomSource random, BlockPos pos, Operation<Boolean> original) {
            return com.maxy.world.FeatureContexts.run((PlacedFeature) (Object) this, context.generator(),
                    context.getLevel().getMinBuildHeight(), pos, true, origin -> original.call(context, random, origin));
        }
    }

    @Mixin(WorldGenerationContext.class)
    public abstract static class GenerationContext {
        @Inject(method = "getMinGenY", at = @At("HEAD"), cancellable = true)
        private void maxy$nativeMin(CallbackInfoReturnable<Integer> cir) {
            TierContext.Native tier = TierContext.current();
            if (tier != null) {
                cir.setReturnValue(tier.nativeMin());
            }
        }

        @Inject(method = "getGenDepth", at = @At("HEAD"), cancellable = true)
        private void maxy$nativeDepth(CallbackInfoReturnable<Integer> cir) {
            TierContext.Native tier = TierContext.current();
            if (tier != null) {
                cir.setReturnValue(tier.height());
            }
        }
    }

    @Mixin(HeightRangePlacement.class)
    public abstract static class HeightRange {
        @WrapMethod(method = "getPositions")
        private Stream<BlockPos> maxy$intoTier(PlacementContext context, RandomSource random, BlockPos pos,
                Operation<Stream<BlockPos>> original) {
            Stream<BlockPos> positions = original.call(context, random, pos);
            if (DeepBands.active() && !DeepBands.lazy()) {
                int minY = context.getLevel().getMinBuildHeight();
                double density = DeepBands.bottomDensity((HeightRangePlacement) (Object) this, context);
                return density <= 0D
                        ? positions
                        : positions.toList().stream().flatMap(position -> DeepBands.withCopies(position, density, random, minY));
            }
            TierContext.Native tier = TierContext.current();
            return tier == null || tier.shift() == 0 ? positions : positions.map(position -> position.above(tier.shift()));
        }
    }
}
