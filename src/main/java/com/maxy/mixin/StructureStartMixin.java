package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.section.generation.SectionDecorationContext;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;

/**
 * Vanilla calls {@code Structure.afterPlace} once per chunk from {@code placeInChunk}. Section
 * decoration calls {@code placeInChunk} once per section, so during a section pass only the
 * structure's owning section runs it, with the column box vanilla would pass. Pieces themselves
 * are still placed by the unchanged vanilla loop, clipped to the section box.
 */
@Mixin(StructureStart.class)
public abstract class StructureStartMixin {
    @WrapOperation(
            method = "placeInChunk",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/levelgen/structure/Structure;afterPlace(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/levelgen/structure/pieces/PiecesContainer;)V"))
    private void maxy$afterPlaceOncePerColumn(
            Structure structure,
            WorldGenLevel level,
            StructureManager structureManager,
            ChunkGenerator generator,
            RandomSource random,
            BoundingBox box,
            ChunkPos chunkPos,
            PiecesContainer pieces,
            Operation<Void> original) {
        SectionDecorationContext context = SectionDecorationContext.current();
        if (context == null) {
            original.call(structure, level, structureManager, generator, random, box, chunkPos, pieces);
        } else if (context.structureOwner()) {
            original.call(structure, level, structureManager, generator, random, context.columnBox(), chunkPos, pieces);
        }
    }
}
