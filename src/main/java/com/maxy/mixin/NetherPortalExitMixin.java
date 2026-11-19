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
        return SectionRuntime.generatingReads(exitPos.getY() - radius, exitPos.getY() + radius + 15,
                () -> original.call(level, entity, pos, exitPos, isNether, border));
    }
}
