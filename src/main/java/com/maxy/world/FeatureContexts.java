package com.maxy.world;

import java.util.function.Function;

import com.maxy.section.generation.HeightBand;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * The context a top-level placed feature of a MaxY world type places in (FeatureTierMixin):
 * <ul>
 *   <li>World 1 (tiers): its tier as its native dimension (TierContext) and that tier's heightmaps
 *   (HeightBand);</li>
 *   <li>World 2: vanilla's height bounds (DeepBands.CONTEXT).</li>
 * </ul>
 * A decoration origin at the level's bottom moves to the context's bottom. Nested placements keep
 * the outer feature's context.
 */
public final class FeatureContexts {
    private FeatureContexts() {
    }

    /** Whether a feature context is already active on this thread (a nested placement). */
    public static boolean active() {
        return HeightBand.current() != null || TierContext.current() != null;
    }

    /**
     * Runs {@code action} with {@code feature}'s context set, giving it the origin (moved from the
     * level bottom into the context when {@code moveOrigin}).
     */
    public static <T> T run(PlacedFeature feature, ChunkGenerator generator, int levelMinY, BlockPos origin,
            boolean moveOrigin, Function<BlockPos, T> action) {
        if (active() || !(generator instanceof NoiseBasedChunkGenerator noise)) {
            return action.apply(origin);
        }
        if (MaxYWorldTypes.isDeep(noise.generatorSettings().value())) {
            BlockPos start = moveOrigin && origin.getY() == levelMinY ? origin.atY(DeepBands.VANILLA_BOTTOM) : origin;
            TierContext.set(DeepBands.contextFor(noise.generatorSettings().value()));
            try {
                return action.apply(start);
            } finally {
                TierContext.set(null);
            }
        }
        if (!(noise.getBiomeSource() instanceof TieredBiomeSource tiered)) {
            return action.apply(origin);
        }
        MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiers(noise.generatorSettings().value());
        MaxYWorldTypes.Tier tier = tiers == null ? null : tiered.tierOf(feature);
        if (tier == null) {
            return action.apply(origin);
        }
        TierContext.Native nativeTier = TierContext.forTier(tiers, tier);
        BlockPos start = moveOrigin && origin.getY() == levelMinY ? origin.atY(nativeTier.worldMin()) : origin;
        TierContext.set(nativeTier);
        try {
            return HeightBand.within(MaxYWorldTypes.bandTop(tiers, tier), () -> action.apply(start));
        } finally {
            TierContext.set(null);
        }
    }
}
