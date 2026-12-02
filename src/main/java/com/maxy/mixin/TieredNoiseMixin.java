package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.world.DeepBands;
import com.maxy.world.MaxYWorldTypes;
import com.maxy.world.TierContext;

import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.ChunkPos;

/** Tiered world types: the generator's global fluid picker and NoiseChunk aquifers per tier (MaxYWorldTypes). */
public final class TieredNoiseMixin {
    private TieredNoiseMixin() {
    }

    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class FluidPicker {
        @WrapMethod(method = "createFluidPicker")
        private static Aquifer.FluidPicker maxy$tieredFluidPicker(NoiseGeneratorSettings settings, Operation<Aquifer.FluidPicker> original) {
            Aquifer.FluidPicker tiered = MaxYWorldTypes.fluidPicker(settings);
            return tiered != null ? tiered : original.call(settings);
        }
    }

    @Mixin(NoiseChunk.class)
    public abstract static class Aquifers {
        @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/levelgen/Aquifer;create(Lnet/minecraft/world/level/levelgen/NoiseChunk;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/levelgen/NoiseRouter;Lnet/minecraft/world/level/levelgen/PositionalRandomFactory;IILnet/minecraft/world/level/levelgen/Aquifer$FluidPicker;)Lnet/minecraft/world/level/levelgen/Aquifer;"))
        private Aquifer maxy$tieredAquifer(NoiseChunk chunk, ChunkPos pos, NoiseRouter router, PositionalRandomFactory random,
                int minY, int height, Aquifer.FluidPicker picker, Operation<Aquifer> original,
                @Local(argsOnly = true) NoiseGeneratorSettings settings) {
            Aquifer aquifer = original.call(chunk, pos, router, random, minY, height, picker);
            if (MaxYWorldTypes.isAbyss(settings)) {
                return MaxYWorldTypes.abyssAquifer(aquifer);
            }
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiers(settings);
            return tiers != null ? MaxYWorldTypes.tiered(aquifer, picker, tiers) : aquifer;
        }

        /** World 2: ore veins repeat in every deep band (DeepBands). */
        @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/levelgen/OreVeinifier;create(Lnet/minecraft/world/level/levelgen/DensityFunction;Lnet/minecraft/world/level/levelgen/DensityFunction;Lnet/minecraft/world/level/levelgen/DensityFunction;Lnet/minecraft/world/level/levelgen/PositionalRandomFactory;)Lnet/minecraft/world/level/levelgen/NoiseChunk$BlockStateFiller;"))
        private NoiseChunk.BlockStateFiller maxy$deepVeins(DensityFunction toggle, DensityFunction ridged, DensityFunction gap,
                PositionalRandomFactory random, Operation<NoiseChunk.BlockStateFiller> original,
                @Local(argsOnly = true) NoiseGeneratorSettings settings) {
            NoiseChunk.BlockStateFiller veins = original.call(toggle, ridged, gap, random);
            return MaxYWorldTypes.isDeep(settings) ? DeepBands.foldVeins(veins) : veins;
        }
    }

    /** World 2: carvers run with vanilla's height bounds (their anchors are vanilla's), like features. */
    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class Carvers {
        @WrapMethod(method = "applyCarvers")
        private void maxy$vanillaBounds(net.minecraft.server.level.WorldGenRegion region, long seed, RandomState random,
                net.minecraft.world.level.biome.BiomeManager biomes, net.minecraft.world.level.StructureManager structures,
                net.minecraft.world.level.chunk.ChunkAccess chunk, net.minecraft.world.level.levelgen.GenerationStep.Carving step,
                Operation<Void> original) {
            if (TierContext.current() != null
                    || !MaxYWorldTypes.isDeep(((NoiseBasedChunkGenerator) (Object) this).generatorSettings().value())) {
                original.call(region, seed, random, biomes, structures, chunk, step);
                return;
            }
            TierContext.set(DeepBands.contextFor(((NoiseBasedChunkGenerator) (Object) this).generatorSettings().value()));
            try {
                original.call(region, seed, random, biomes, structures, chunk, step);
            } finally {
                TierContext.set(null);
            }
        }
    }
}
