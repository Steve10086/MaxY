package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.section.ColumnSections;
import com.maxy.section.SectionTable;

import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Vanilla decoration places only the features of the biomes it finds in {@code getSections()} of the 3x3 chunks, an
 * empty array for a sparse chunk: no trees, plants or ores (Distant Horizons decorates its chunks this way). The
 * biomes of a sparse chunk are in the sections it holds.
 */
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorSparseMixin {
    @WrapOperation(method = "lambda$applyBiomeDecoration$6", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$heldSections(ChunkAccess chunk, Operation<LevelChunkSection[]> original) {
        SectionTable table = ColumnSections.table(chunk);
        return table == null ? original.call(chunk) : table.sections();
    }
}
