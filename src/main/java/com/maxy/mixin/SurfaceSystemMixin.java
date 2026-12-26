package com.maxy.mixin;

import java.lang.reflect.RecordComponent;
import java.util.IdentityHashMap;
import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.generation.VanillaSectionTargetChunkAccess;

import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;

/**
 * Section SURFACE passes start vanilla's per-column loop at the target section's top instead of
 * the surface, and seed the loop's stone-depth / water-height state with the values the skipped
 * blocks would have produced (see {@link VanillaSectionTargetChunkAccess#surfaceLoopHeight}).
 * Vanilla's loop body and rule evaluation run unchanged; whole-chunk generation is untouched.
 *
 * <p>Slots 24 and 25 are the loop's {@code stoneDepthAbove} and {@code waterHeight} locals in
 * 1.21.1's {@code buildSurface}; ordinal 0 is their initialisation right before the loop.</p>
 */
@Mixin(SurfaceSystem.class)
public abstract class SurfaceSystemMixin {
    /**
     * The column's first {@code WORLD_SURFACE_WG} read, {@code k1}: the height the biome, the badlands pillars and the frozen
     * ocean's icebergs are taken at. The column data holds {@code Heightmap}'s first free Y, one more than
     * {@code ChunkAccess.getHeight} answers, so the biome of an ocean column was read one block too high (a quart border at
     * sea level gave a snowy beach where vanilla has a frozen ocean, and the iceberg was never carved).
     */
    @WrapOperation(
            method = "buildSurface",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I",
                    ordinal = 0))
    private int maxy$topAsChunkHeight(
            ChunkAccess chunk,
            Heightmap.Types type,
            int localX,
            int localZ,
            Operation<Integer> original) {
        int height = original.call(chunk, type, localX, localZ);
        return chunk instanceof VanillaSectionTargetChunkAccess ? height - 1 : height;
    }

    @WrapOperation(
            method = "buildSurface",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I",
                    ordinal = 1))
    private int maxy$sectionLoopStart(
            ChunkAccess chunk,
            Heightmap.Types type,
            int localX,
            int localZ,
            Operation<Integer> original) {
        int height = original.call(chunk, type, localX, localZ);
        return chunk instanceof VanillaSectionTargetChunkAccess target
                ? target.surfaceLoopHeight(localX, localZ, height)
                : height;
    }

    @ModifyVariable(method = "buildSurface", at = @At(value = "STORE", ordinal = 0), index = 24)
    private int maxy$seedStoneDepthAbove(int value, @Local(argsOnly = true) ChunkAccess chunk) {
        return chunk instanceof VanillaSectionTargetChunkAccess target ? target.seededStoneAbove(value) : value;
    }

    /** Slot 26 is {@code k2}, the stone-run bottom; ordinal 1 is {@code k2 = WAY_BELOW_MIN_Y} before its scan. */
    @ModifyVariable(method = "buildSurface", at = @At(value = "STORE", ordinal = 1), index = 26)
    private int maxy$exactCeilingStoneBottom(int value, @Local(argsOnly = true) ChunkAccess chunk) {
        return chunk instanceof VanillaSectionTargetChunkAccess target ? target.ceilingStoneBottom(value) : value;
    }

    /** Surface depth and secondary noise per column, shared by the column's section passes (SurfaceColumnCache). */
    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "getSurfaceDepth")
    private int maxy$cachedSurfaceDepth(int x, int z, Operation<Integer> original) {
        com.maxy.section.generation.SurfaceColumnCache cache = com.maxy.section.generation.SurfaceColumnCache.current(x, z);
        return cache == null ? original.call(x, z) : cache.depth(x, z, () -> original.call(x, z));
    }

    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "getSurfaceSecondary")
    private double maxy$cachedSurfaceSecondary(int x, int z, Operation<Double> original) {
        com.maxy.section.generation.SurfaceColumnCache cache = com.maxy.section.generation.SurfaceColumnCache.current(x, z);
        return cache == null ? original.call(x, z) : cache.secondary(x, z, () -> original.call(x, z));
    }

    @ModifyVariable(method = "buildSurface", at = @At(value = "STORE", ordinal = 0), index = 25)
    private int maxy$seedWaterHeight(int value, @Local(argsOnly = true) ChunkAccess chunk) {
        return chunk instanceof VanillaSectionTargetChunkAccess target ? target.seededWaterHeight(value) : value;
    }

    @Unique
    private static final String MAXY$VANILLA_RULES_PREFIX = "net.minecraft.world.level.levelgen.SurfaceRules$";
    @Unique
    private static final IdentityHashMap<SurfaceRules.RuleSource, Boolean> MAXY$PURE_VANILLA_RULES =
            new IdentityHashMap<>();
    @Unique
    private static volatile SurfaceRules.RuleSource maxy$lastPureVanillaRule;

    /**
     * Checks once per {@link SurfaceRules.RuleSource} instance (by identity, never calling
     * structural {@code hashCode()}) whether the entire rule/condition tree consists strictly of
     * vanilla {@code SurfaceRules} types. Pure-vanilla surface rules touch {@code noiseChunk} only
     * through {@code preliminarySurfaceLevel}, which {@link SurfaceContextSharedNoiseMixin} already
     * synchronizes, so sections of the same column can run {@code buildSurface} in parallel.
     * Any modded rule or condition (e.g. Lithostitched's {@code SampleDensityCondition}) falls back
     * to the column-wide {@code synchronized (noiseChunk)} monitor.
     */
    @Unique
    private static boolean maxy$isPureVanillaRules(SurfaceRules.RuleSource ruleSource) {
        if (ruleSource == maxy$lastPureVanillaRule) {
            return true;
        }
        synchronized (MAXY$PURE_VANILLA_RULES) {
            Boolean cached = MAXY$PURE_VANILLA_RULES.get(ruleSource);
            if (cached != null) {
                if (cached) {
                    maxy$lastPureVanillaRule = ruleSource;
                }
                return cached;
            }
            boolean pure = maxy$checkPureVanillaNode(ruleSource);
            MAXY$PURE_VANILLA_RULES.put(ruleSource, pure);
            if (pure) {
                maxy$lastPureVanillaRule = ruleSource;
            }
            return pure;
        }
    }

    @Unique
    private static boolean maxy$checkPureVanillaNode(Object node) {
        if (node == null) {
            return true;
        }
        if (node instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                if (!maxy$checkPureVanillaNode(list.get(i))) {
                    return false;
                }
            }
            return true;
        }
        if (!(node instanceof SurfaceRules.RuleSource) && !(node instanceof SurfaceRules.ConditionSource)) {
            return true;
        }
        Class<?> cls = node.getClass();
        if (!cls.getName().startsWith(MAXY$VANILLA_RULES_PREFIX)) {
            return false;
        }
        if (cls.isRecord()) {
            for (RecordComponent component : cls.getRecordComponents()) {
                try {
                    java.lang.reflect.Method accessor = component.getAccessor();
                    accessor.setAccessible(true);
                    Object child = accessor.invoke(node);
                    if (!maxy$checkPureVanillaNode(child)) {
                        return false;
                    }
                } catch (ReflectiveOperationException exception) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * The section SURFACE passes of one column share its NoiseChunk and run on different worker
     * threads. Vanilla surface rules only touch the shared NoiseChunk in
     * {@code preliminarySurfaceLevel} (synchronized by {@link SurfaceContextSharedNoiseMixin}), so
     * they run concurrently across sections of the same column. Modded surface rule conditions can
     * sample density functions on the shared NoiseChunk (e.g. Lithostitched's
     * {@code SampleDensityCondition}) and therefore take the column-wide monitor.
     */
    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "buildSurface")
    private void maxy$serialiseSharedNoise(
            RandomState randomState,
            BiomeManager biomeManager,
            Registry<Biome> biomes,
            boolean useLegacyRandomSource,
            WorldGenerationContext context,
            ChunkAccess chunk,
            NoiseChunk noiseChunk,
            SurfaceRules.RuleSource ruleSource,
            Operation<Void> original) {
        if (maxy$isPureVanillaRules(ruleSource)) {
            original.call(randomState, biomeManager, biomes, useLegacyRandomSource, context, chunk, noiseChunk, ruleSource);
            return;
        }
        synchronized (noiseChunk) {
            original.call(randomState, biomeManager, biomes, useLegacyRandomSource, context, chunk, noiseChunk, ruleSource);
        }
    }
}
