package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseChunk;

/**
 * Narrow accessor used by the column metadata sampler. It exposes the same interpolation
 * sequence vanilla {@code NoiseBasedChunkGenerator.doFill} uses, without changing NoiseChunk's
 * generation semantics.
 */
@Mixin(NoiseChunk.class)
public interface NoiseChunkAccessor {
    @Invoker("initializeForFirstCellX")
    void maxy$initializeForFirstCellX();

    @Invoker("advanceCellX")
    void maxy$advanceCellX(int increment);

    @Invoker("selectCellYZ")
    void maxy$selectCellYZ(int cellY, int cellZ);

    @Invoker("updateForY")
    void maxy$updateForY(int cellEndBlockY, double y);

    @Invoker("updateForX")
    void maxy$updateForX(int cellEndBlockX, double x);

    @Invoker("updateForZ")
    void maxy$updateForZ(int cellEndBlockZ, double z);

    @Invoker("getInterpolatedState")
    BlockState maxy$getInterpolatedState();

    @Invoker("cellWidth")
    int maxy$cellWidth();

    @Invoker("cellHeight")
    int maxy$cellHeight();

    @Invoker("swapSlices")
    void maxy$swapSlices();

    @Invoker("stopInterpolation")
    void maxy$stopInterpolation();
}
