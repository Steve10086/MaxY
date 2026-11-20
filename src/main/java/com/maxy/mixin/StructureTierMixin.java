package com.maxy.mixin;

import java.util.Optional;
import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.world.TierContext;

import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * Tiered world types: a structure generates in its tier's native coordinates (TierContext); its
 * biome is checked at the world height, and its pieces are moved into the tier afterwards.
 */
@Mixin(Structure.class)
public abstract class StructureTierMixin {
    @WrapMethod(method = "generate")
    private StructureStart maxy$generateInTier(RegistryAccess registries, ChunkGenerator generator, BiomeSource biomeSource,
            RandomState randomState, StructureTemplateManager templates, long seed, ChunkPos chunkPos, int references,
            LevelHeightAccessor heightAccessor, Predicate<Holder<Biome>> validBiome, Operation<StructureStart> original) {
        TierContext.Native tier = TierContext.current() == null
                ? TierContext.forStructure(generator, biomeSource, (Structure) (Object) this)
                : null;
        if (tier == null) {
            return original.call(registries, generator, biomeSource, randomState, templates, seed, chunkPos, references,
                    heightAccessor, validBiome);
        }
        TierContext.set(tier);
        try {
            StructureStart start = original.call(registries, generator, biomeSource, randomState, templates, seed, chunkPos,
                    references, tier.nativeAccessor(), validBiome);
            if (tier.shift() != 0) {
                for (StructurePiece piece : start.getPieces()) {
                    piece.move(0, tier.shift(), 0);
                }
            }
            return start;
        } finally {
            TierContext.set(null);
        }
    }

    @WrapMethod(method = "findValidGenerationPoint")
    private Optional<Structure.GenerationStub> maxy$findInTier(Structure.GenerationContext context,
            Operation<Optional<Structure.GenerationStub>> original) {
        if (TierContext.current() != null) {
            return original.call(context);
        }
        TierContext.Native tier = TierContext.forStructure(context.chunkGenerator(), context.biomeSource(), (Structure) (Object) this);
        if (tier == null) {
            return original.call(context);
        }
        TierContext.set(tier);
        try {
            return original.call(new Structure.GenerationContext(context.registryAccess(), context.chunkGenerator(),
                    context.biomeSource(), context.randomState(), context.structureTemplateManager(), context.random(),
                    context.seed(), context.chunkPos(), tier.nativeAccessor(), context.validBiome()));
        } finally {
            TierContext.set(null);
        }
    }

    @WrapMethod(method = "isValidBiome")
    private static boolean maxy$biomeAtWorldHeight(Structure.GenerationStub stub, Structure.GenerationContext context,
            Operation<Boolean> original) {
        TierContext.Native tier = TierContext.current();
        if (tier == null || tier.shift() == 0) {
            return original.call(stub, context);
        }
        return original.call(new Structure.GenerationStub(stub.position().above(tier.shift()), stub.generator()), context);
    }
}
