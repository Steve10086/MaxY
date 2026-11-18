package com.maxy.mixin;

import java.util.List;
import java.util.function.Function;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.section.generation.CarverReplay;
import com.maxy.section.generation.VanillaSectionTargetChunkAccess;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;

/**
 * Section carve passes trace each vanilla carver's tunnel once per column and replay the recorded
 * ellipsoids that reach the section (see {@link CarverReplay}). Vanilla's loop, start checks and
 * {@code carveEllipsoid} are unchanged; whole-chunk generation and non-vanilla carvers pass through.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class CarverReplayMixin {
    @WrapOperation(
            method = "applyCarvers",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/levelgen/carver/ConfiguredWorldCarver;carve(Lnet/minecraft/world/level/levelgen/carver/CarvingContext;Lnet/minecraft/world/level/chunk/ChunkAccess;Ljava/util/function/Function;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/Aquifer;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/chunk/CarvingMask;)Z"))
    private boolean maxy$replayCarve(
            ConfiguredWorldCarver<?> carver,
            CarvingContext context,
            ChunkAccess chunk,
            Function<BlockPos, Holder<Biome>> biomeAccessor,
            RandomSource random,
            Aquifer aquifer,
            ChunkPos sourceChunk,
            CarvingMask carvingMask,
            Operation<Boolean> original) {
        CarverReplay replay = CarverReplay.current();
        if (replay == null || !(chunk instanceof VanillaSectionTargetChunkAccess)) {
            return original.call(carver, context, chunk, biomeAccessor, random, aquifer, sourceChunk, carvingMask);
        }
        int index = replay.nextCall();
        if (!CarverReplay.traceOnly(carver.worldCarver())) {
            return original.call(carver, context, chunk, biomeAccessor, random, aquifer, sourceChunk, carvingMask);
        }
        List<CarverReplay.Ellipsoid> ellipsoids = replay.ellipsoids(index, () ->
                original.call(carver, context, chunk, biomeAccessor, random, aquifer, sourceChunk, carvingMask));
        for (CarverReplay.Ellipsoid ellipsoid : ellipsoids) {
            if (replay.reaches(ellipsoid)) {
                ((WorldCarverInvoker) ellipsoid.carver()).maxy$carveEllipsoid(
                        context,
                        ellipsoid.config(),
                        chunk,
                        biomeAccessor,
                        aquifer,
                        ellipsoid.x(),
                        ellipsoid.y(),
                        ellipsoid.z(),
                        ellipsoid.horizontalRadius(),
                        ellipsoid.verticalRadius(),
                        carvingMask,
                        ellipsoid.skipChecker());
            }
        }
        return true;
    }
}
