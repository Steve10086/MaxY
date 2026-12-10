package com.maxy.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.section.ColumnSections;

import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * Distant Horizons finds a chunk's lowest and highest non-empty section by walking {@code getSections()}, which a
 * sparse chunk does not have (and which the column guard rejects). For a sparse chunk the two values are filled into
 * DH's own cache from the held sections before it looks, so it never asks for the array. Skipped when Distant Horizons
 * is not installed.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper", remap = false)
public abstract class DistantHorizonsChunkMixin {
    @Shadow
    @Final
    private ChunkAccess chunk;

    @Shadow
    private int minNonEmptyHeight;

    @Shadow
    private int maxNonEmptyHeight;

    /** DH's "not computed yet" is MIN_VALUE for the low end and MAX_VALUE for the high end. */
    @Inject(method = "getMinNonEmptyHeight", at = @At("HEAD"))
    private void maxy$min(CallbackInfoReturnable<Integer> cir) {
        if (this.minNonEmptyHeight == Integer.MIN_VALUE) {
            int[] range = ColumnSections.nonAirRange(this.chunk);
            if (range != null) {
                this.minNonEmptyHeight = range[0];
            }
        }
    }

    @Inject(method = "getMaxNonEmptyHeight", at = @At("HEAD"))
    private void maxy$max(CallbackInfoReturnable<Integer> cir) {
        if (this.maxNonEmptyHeight == Integer.MAX_VALUE) {
            int[] range = ColumnSections.nonAirRange(this.chunk);
            if (range != null) {
                this.maxNonEmptyHeight = range[1];
            }
        }
    }
}
