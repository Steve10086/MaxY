package com.maxy.mixin;

import com.maxy.section.ColumnWindow;

import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * findLowestSourceY walks a column's sections from the top down, reading each one. In a lazy column
 * an unallocated slot is air, and the walk only reads it, so it gets the shared air instead of
 * allocating the slot (ColumnWindow.readOnlySection).
 */
@Mixin(ChunkSkyLightSources.class)
public abstract class ChunkSkyLightSourcesMixin {
    @Redirect(
            method = "findLowestSourceY(Lnet/minecraft/world/level/chunk/ChunkAccess;III)I",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getSection(I)Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private LevelChunkSection maxy$readOnlySection(ChunkAccess chunk, int index) {
        return ColumnWindow.readOnlySection(chunk, index);
    }
}
