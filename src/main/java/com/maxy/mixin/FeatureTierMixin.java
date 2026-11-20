package com.maxy.mixin;

import java.util.stream.Stream;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.generation.HeightBand;
import com.maxy.world.DeepBands;
import com.maxy.world.MaxYWorldTypes;
import com.maxy.world.TierContext;
import com.maxy.world.TieredBiomeSource;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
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
            if (HeightBand.current() != null || TierContext.current() != null
                    || !(context.generator() instanceof NoiseBasedChunkGenerator noise)) {
                return original.call(context, random, pos);
            }
            if (MaxYWorldTypes.isAbyss(noise.generatorSettings().value())) {
                // World 2: vanilla's height bounds, the deepslate band repeated below (DeepBands).
                BlockPos origin = pos.getY() == context.getLevel().getMinBuildHeight() ? pos.atY(DeepBands.VANILLA_BOTTOM) : pos;
                TierContext.set(DeepBands.CONTEXT);
                try {
                    return original.call(context, random, origin);
                } finally {
                    TierContext.set(null);
                }
            }
            if (!(noise.getBiomeSource() instanceof TieredBiomeSource tiered)) {
                return original.call(context, random, pos);
            }
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiers(noise.generatorSettings().value());
            MaxYWorldTypes.Tier tier = tiers == null ? null : tiered.tierOf((PlacedFeature) (Object) this);
            if (tier == null) {
                return original.call(context, random, pos);
            }
            TierContext.Native nativeTier = TierContext.forTier(tiers, tier);
            BlockPos origin = pos.getY() == context.getLevel().getMinBuildHeight() ? pos.atY(nativeTier.worldMin()) : pos;
            TierContext.set(nativeTier);
            try {
                return HeightBand.within(MaxYWorldTypes.bandTop(tiers, tier), () -> original.call(context, random, origin));
            } finally {
                TierContext.set(null);
            }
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
            if (DeepBands.active()) {
                int minY = context.getLevel().getMinBuildHeight();
                return positions.toList().stream().flatMap(position -> DeepBands.repeat(position, random, minY));
            }
            TierContext.Native tier = TierContext.current();
            return tier == null || tier.shift() == 0 ? positions : positions.map(position -> position.above(tier.shift()));
        }
    }
}
