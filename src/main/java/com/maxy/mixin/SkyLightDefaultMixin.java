package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.SectionSkyLightSources;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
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

    @ModifyConstant(method = "createDataLayer", constant = @Constant(intValue = 15))
    private int maxy$defaultLayer(int full, @Local(argsOnly = true) long sectionPos) {
        return SectionSkyLightSources.defaultSkyLight(SectionPos.y(sectionPos));
    }
}
