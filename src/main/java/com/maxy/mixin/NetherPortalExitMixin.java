package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.portal.DimensionTransition;

/**
 * Portal exit search (existing portal, then a place for a new one) within the vertical view
 * distance around the exit Y instead of the whole build height; sections in that band are
 * generated before they are read. PortalForcerMixin clamps vanilla's loops to the band.
 */
@Mixin(NetherPortalBlock.class)
public abstract class NetherPortalExitMixin {
    @WrapMethod(method = "getExitPortal")
    private DimensionTransition maxy$searchWithinVerticalView(
            ServerLevel level, Entity entity, BlockPos pos, BlockPos exitPos, boolean isNether, WorldBorder border,
            Operation<DimensionTransition> original) {
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null || !com.maxy.section.generation.SectionWorldgenEntry.isManaged(level)) {
            return original.call(level, entity, pos, exitPos, isNether, border);
        }
        int radius = runtime.verticalViewRadiusBlocks();
        int min = exitPos.getY() - radius;
        int max = exitPos.getY() + radius + 15;
        com.maxy.world.MaxYWorldTypes.Tiers tiers = com.maxy.world.MaxYWorldTypes.tiers(level);
        if (tiers == null) {
            return SectionRuntime.generatingReads(min, max, () -> original.call(level, entity, pos, exitPos, isNether, border));
        }
        // Tiered world types: the search stays in the target tier, which it sees natively (the
        // new-portal floor is relative to the tier, as vanilla's is to its dimension).
        com.maxy.world.MaxYWorldTypes.Tier tier = tiers.tierAt(exitPos.getY());
        int tierMin = Math.max(min, tiers.tierMin(tier));
        int tierMax = Math.min(max, tiers.tierMax(tier) - 1);
        com.maxy.world.TierContext.set(com.maxy.world.TierContext.forTier(tiers, tier));
        try {
            return SectionRuntime.generatingReads(tierMin, tierMax, () -> original.call(level, entity, pos, exitPos, isNether, border));
        } finally {
            com.maxy.world.TierContext.set(null);
        }
    }
}
