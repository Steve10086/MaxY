package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Player spawn search reads real blocks: sections it reads are generated first (SectionRuntime.generatingReads). */
@Mixin(ServerPlayer.class)
public abstract class SpawnSearchMixin {
    @WrapMethod(method = "adjustSpawnLocation")
    private BlockPos maxy$generatingSpawnSearch(ServerLevel level, BlockPos pos, Operation<BlockPos> original) {
        com.maxy.world.MaxYWorldTypes.Tiers tiers = com.maxy.world.MaxYWorldTypes.tiersOf(level);
        return com.maxy.section.generation.HeightBand.within(tiers == null ? null : tiers.endBottom(), () ->
                SectionRuntime.generatingReads(Integer.MIN_VALUE, Integer.MAX_VALUE, () -> original.call(level, pos)));
    }
}
