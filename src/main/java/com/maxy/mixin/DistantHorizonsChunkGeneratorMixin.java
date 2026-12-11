package com.maxy.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.section.ColumnSections;
import com.maxy.section.SectionRuntime;
import com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.params.GlobalWorldGenParams;

/**
 * Distant Horizons reads saved chunks from the vanilla region files, which hold no blocks of a MaxY level, so it
 * generates those chunks again. The saved sections are put over each generated chunk before its heightmaps and light
 * are taken: builds appear in the far view without having been visited since Distant Horizons was installed. Skipped
 * when Distant Horizons is not installed.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.worldGeneration.DhChunkGenerator", remap = false)
public abstract class DistantHorizonsChunkGeneratorMixin {
    @Shadow
    @Final
    public GlobalWorldGenParams globalParams;

    @WrapOperation(method = "generateDirect", at = @At(value = "INVOKE",
            target = "Lcom/seibel/distanthorizons/common/wrappers/chunk/ChunkWrapper;createDhHeightMaps()V"))
    private void maxy$savedSections(ChunkWrapper wrapper, Operation<Void> original) {
        SectionRuntime runtime = SectionRuntime.get(this.globalParams.mcServerLevel);
        if (runtime != null && runtime.getStorage() != null) {
            ColumnSections.restoreSaved(wrapper.getChunk(), runtime.getStorage());
        }
        original.call(wrapper);
    }
}
