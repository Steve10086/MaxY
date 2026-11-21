package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.SectionSkyLightSources;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;

/**
 * Sky light of sections without light data (not loaded): vanilla answers full sky light for every
 * position above a column's highest section with data, and starts a newly enabled top section at
 * full light. MaxY loads sections, not columns, so "no data above" means "not loaded", not "open
 * sky": both answers become the section's default sky light
 * ({@link SectionSkyLightSources#defaultSkyLight}, 0 below y 64), matching the column sources.
 */
@Mixin(SkyLightSectionStorage.class)
public abstract class SkyLightDefaultMixin {
    @ModifyConstant(method = "getLightValue(JZ)I", constant = @Constant(intValue = 15))
    private int maxy$defaultAbove(int full, @Local(argsOnly = true) long packedPos) {
        return SectionSkyLightSources.defaultSkyLight(SectionPos.blockToSectionCoord(BlockPos.getY(packedPos)));
    }

    /**
     * A MaxY column's new section starts at its sources (15 from each block column's lowest source
     * up, 0 below), not at a per-height default or a copy of the layer above: a section loaded
     * later (above the others, as a view moves) in an open column would otherwise stay dark, its
     * column's sources not having moved. Restored light data (queued) still comes first.
     */
    @Inject(method = "createDataLayer", at = @At("HEAD"), cancellable = true)
    private void maxy$fromSources(long sectionPos, CallbackInfoReturnable<DataLayer> cir) {
        if (((com.maxy.section.SectionLightStorageAccess) this).maxy$hasQueuedData(sectionPos)) {
            return;
        }
        LightChunk chunk = ((SkyLightColumnMixin.Stored) this).maxy$getChunkSource()
                .getChunkForLighting(SectionPos.x(sectionPos), SectionPos.z(sectionPos));
        if (chunk == null || !(chunk.getSkyLightSources() instanceof SectionSkyLightSources sources)) {
            return;
        }
        DataLayer layer = new DataLayer();
        int minY = SectionPos.sectionToBlockCoord(SectionPos.y(sectionPos));
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int from = Math.max(0, sources.getLowestSourceY(x, z) - minY);
                for (int y = from; y < 16; y++) {
                    layer.set(x, y, z, 15);
                }
            }
        }
        cir.setReturnValue(layer);
    }

    @ModifyConstant(method = "createDataLayer", constant = @Constant(intValue = 15))
    private int maxy$defaultLayer(int full, @Local(argsOnly = true) long sectionPos) {
        return SectionSkyLightSources.defaultSkyLight(SectionPos.y(sectionPos));
    }
}
