package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.world.level.levelgen.NoiseChunk;

/**
 * Section SURFACE passes of one column share a noise chunk (VanillaSectionTargetChunkAccess) and
 * read only its preliminary surface, which is cached per column; a miss scans the chunk's density
 * functions, whose caches are not thread-safe, so the read holds the noise chunk's monitor
 * (uncontended for a chunk that is not shared, and taken once per surface cell).
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$Context")
public abstract class SurfaceContextSharedNoiseMixin {
    @WrapOperation(
            method = "getMinSurfaceLevel",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseChunk;preliminarySurfaceLevel(II)I"))
    private int maxy$sharedPreliminarySurface(NoiseChunk noiseChunk, int blockX, int blockZ, Operation<Integer> original) {
        synchronized (noiseChunk) {
            return original.call(noiseChunk, blockX, blockZ);
        }
    }
}
